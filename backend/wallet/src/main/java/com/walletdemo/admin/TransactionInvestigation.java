// nexxo-fp: d7c2eedb
package com.walletdemo.admin;

import com.walletdemo.reconciliation.ReconciliationModel.Item;
import com.walletdemo.reconciliation.ReconciliationRuns;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Read-only investigation for admins: find a money movement by anything a support ticket may mention, then show
 * everything the wallet knows about it in one place. Never writes.
 */
@Component
public class TransactionInvestigation {

  static final int SEARCH_LIMIT = 50;

  private final JdbcClient jdbc;
  private final ReconciliationRuns runs;
  private final ObjectMapper json;

  public TransactionInvestigation(JdbcClient jdbc, ReconciliationRuns runs, ObjectMapper json) {
    this.jdbc = jdbc;
    this.runs = runs;
    this.json = json;
  }

  // ------------------------------------------------------------------ search

  /**
   * One result. {@code kind} = JOURNAL_ENTRY (a posted movement; {@code id} opens the timeline), PAYMENT_INTENT
   * (a checkout that never got paid) or WEBHOOK_EVENT (a bank event that did not post, e.g. bad signature).
   */
  public record SearchResult(String kind, UUID id, String type, Instant createdAt, Long amountMinor, String memo,
      String externalRef, UUID paymentIntentId, String orderRef, String parties, String status, String eventId) {}

  public record SearchResponse(List<SearchResult> items) {}

  public SearchResponse search(String q, LocalDate from, LocalDate to, Long amountMinor) {
    String query = q == null || q.isBlank() ? null : q.strip();
    UUID asUuid = parseUuid(query);
    String like = query == null ? null : "%" + escapeLike(query) + "%";

    List<SearchResult> results = new ArrayList<>(searchEntries(query, asUuid, like, from, to, amountMinor));
    if (results.size() < SEARCH_LIMIT) {
      results.addAll(searchUnpaidIntents(asUuid, like, from, to, amountMinor, SEARCH_LIMIT - results.size()));
    }
    if (results.size() < SEARCH_LIMIT) {
      results.addAll(searchUnpostedWebhooks(like, from, to, amountMinor, SEARCH_LIMIT - results.size()));
    }
    if (results.size() < SEARCH_LIMIT) {
      results.addAll(searchOpenReconciliationItems(like, amountMinor, SEARCH_LIMIT - results.size()));
    }
    return new SearchResponse(List.copyOf(results));
  }

  private List<SearchResult> searchEntries(String query, UUID asUuid, String like, LocalDate from, LocalDate to,
      Long amountMinor) {
    var where = new ArrayList<String>();
    Map<String, Object> params = new LinkedHashMap<>();
    if (query != null) {
      var any = new ArrayList<String>();
      if (asUuid != null) {
        any.add("j.id = :uuid");
        any.add("j.payment_intent_id = :uuid");
        params.put("uuid", asUuid);
      }
      any.add("j.external_ref ILIKE :like");
      any.add("""
          EXISTS (SELECT 1 FROM wallet.postings p JOIN wallet.accounts a ON a.id = p.account_id
                  JOIN wallet.users u ON u.id = a.user_id
                  WHERE p.journal_entry_id = j.id AND (u.email ILIKE :like OR u.display_name ILIKE :like))""");
      any.add("""
          EXISTS (SELECT 1 FROM wallet.bank_webhook_events w
                  WHERE w.journal_entry_id = j.id AND w.bank_reference ILIKE :like)""");
      any.add("""
          EXISTS (SELECT 1 FROM wallet.payment_intents pi
                  WHERE pi.id = j.payment_intent_id AND pi.order_ref ILIKE :like)""");
      where.add("(" + String.join(" OR ", any) + ")");
      params.put("like", like);
    }
    addRange(where, params, "j.created_at", from, to);
    if (amountMinor != null) {
      where.add("EXISTS (SELECT 1 FROM wallet.postings p WHERE p.journal_entry_id = j.id AND p.amount_minor = :amt)");
      params.put("amt", Math.abs(amountMinor));
    }
    String sql = """
        SELECT j.id, j.type, j.created_at, j.memo, j.external_ref, j.payment_intent_id, pi.order_ref,
          (SELECT max(p.amount_minor) FROM wallet.postings p WHERE p.journal_entry_id = j.id) AS amount_minor,
          (SELECT string_agg(coalesce(u.display_name || ' <' || u.email || '>', 'Bank settlement'), ' → '
                             ORDER BY p.amount_minor)
             FROM wallet.postings p JOIN wallet.accounts a ON a.id = p.account_id
             LEFT JOIN wallet.users u ON u.id = a.user_id
             WHERE p.journal_entry_id = j.id) AS parties
        FROM wallet.journal_entries j
        LEFT JOIN wallet.payment_intents pi ON pi.id = j.payment_intent_id
        """ + (where.isEmpty() ? "" : "WHERE " + String.join(" AND ", where) + "\n")
        + "ORDER BY j.created_at DESC, j.id LIMIT " + SEARCH_LIMIT;
    var spec = jdbc.sql(sql);
    for (var p : params.entrySet()) {
      spec = spec.param(p.getKey(), p.getValue());
    }
    return spec.query((rs, n) -> new SearchResult("JOURNAL_ENTRY", rs.getObject("id", UUID.class),
            rs.getString("type"), instant(rs, "created_at"), rs.getObject("amount_minor", Long.class),
            rs.getString("memo"), rs.getString("external_ref"), rs.getObject("payment_intent_id", UUID.class),
            rs.getString("order_ref"), rs.getString("parties"), "POSTED", null))
        .list();
  }

  private List<SearchResult> searchUnpaidIntents(UUID asUuid, String like, LocalDate from, LocalDate to,
      Long amountMinor, int limit) {
    if (like == null && amountMinor == null) {
      return List.of(); // without a search term, only posted movements are listed
    }
    var where = new ArrayList<String>(List.of("pi.journal_entry_id IS NULL"));
    Map<String, Object> params = new LinkedHashMap<>();
    if (like != null) {
      where.add(asUuid != null ? "(pi.id = :uuid OR pi.order_ref ILIKE :like)" : "pi.order_ref ILIKE :like");
      params.put("like", like);
      if (asUuid != null) {
        params.put("uuid", asUuid);
      }
    }
    addRange(where, params, "pi.created_at", from, to);
    if (amountMinor != null) {
      where.add("pi.amount_minor = :amt");
      params.put("amt", Math.abs(amountMinor));
    }
    var spec = jdbc.sql("""
        SELECT pi.id, pi.created_at, pi.amount_minor, pi.order_ref, pi.status, m.name AS merchant
        FROM wallet.payment_intents pi JOIN wallet.merchants m ON m.id = pi.merchant_id
        WHERE """ + " " + String.join(" AND ", where) + " ORDER BY pi.created_at DESC LIMIT " + limit);
    for (var p : params.entrySet()) {
      spec = spec.param(p.getKey(), p.getValue());
    }
    return spec.query((rs, n) -> new SearchResult("PAYMENT_INTENT", rs.getObject("id", UUID.class), "PAYMENT",
            instant(rs, "created_at"), rs.getLong("amount_minor"), null, null, rs.getObject("id", UUID.class),
            rs.getString("order_ref"), rs.getString("merchant"), rs.getString("status"), null))
        .list();
  }

  private List<SearchResult> searchUnpostedWebhooks(String like, LocalDate from, LocalDate to, Long amountMinor,
      int limit) {
    if (like == null && amountMinor == null) {
      return List.of();
    }
    var where = new ArrayList<String>(List.of("w.journal_entry_id IS NULL"));
    Map<String, Object> params = new LinkedHashMap<>();
    if (like != null) {
      where.add("(w.bank_reference ILIKE :like OR w.event_id ILIKE :like OR w.va_number ILIKE :like)");
      params.put("like", like);
    }
    addRange(where, params, "w.received_at", from, to);
    if (amountMinor != null) {
      where.add("w.amount_minor = :amt");
      params.put("amt", Math.abs(amountMinor));
    }
    var spec = jdbc.sql("""
        SELECT w.id, w.event_id, w.type, w.bank_reference, w.va_number, w.amount_minor, w.signature_valid,
               w.received_at
        FROM wallet.bank_webhook_events w
        WHERE """ + " " + String.join(" AND ", where) + " ORDER BY w.received_at DESC LIMIT " + limit);
    for (var p : params.entrySet()) {
      spec = spec.param(p.getKey(), p.getValue());
    }
    return spec.query((rs, n) -> new SearchResult("WEBHOOK_EVENT", null, rs.getString("type"),
            instant(rs, "received_at"), rs.getObject("amount_minor", Long.class), null,
            rs.getString("bank_reference"), null, null, "VA " + rs.getString("va_number"),
            rs.getBoolean("signature_valid") ? "NOT_POSTED" : "INVALID_SIGNATURE", rs.getString("event_id")))
        .list();
  }

  /**
   * Reconciliation issues with no wallet record at all (e.g. a bank transfer whose webhook was lost): the only place
   * such a bank reference exists in the wallet. {@code id} is the run id (the UI links to the run).
   */
  private List<SearchResult> searchOpenReconciliationItems(String like, Long amountMinor, int limit) {
    if (like == null && amountMinor == null) {
      return List.of();
    }
    var where = new ArrayList<String>(List.of("i.journal_entry_id IS NULL", "NOT r.superseded"));
    Map<String, Object> params = new LinkedHashMap<>();
    if (like != null) {
      where.add("i.bank_reference ILIKE :like");
      params.put("like", like);
    }
    if (amountMinor != null) {
      where.add("i.bank_amount_minor = :amt");
      params.put("amt", Math.abs(amountMinor));
    }
    var spec = jdbc.sql("""
        SELECT r.id AS run_id, r.started_at, i.kind, i.bank_reference, i.bank_amount_minor, i.status
        FROM wallet.reconciliation_items i JOIN wallet.reconciliation_runs r ON r.id = i.run_id
        WHERE """ + " " + String.join(" AND ", where) + " ORDER BY r.started_at DESC LIMIT " + limit);
    for (var p : params.entrySet()) {
      spec = spec.param(p.getKey(), p.getValue());
    }
    return spec.query((rs, n) -> new SearchResult("RECONCILIATION_ITEM", rs.getObject("run_id", UUID.class),
            rs.getString("kind"), instant(rs, "started_at"), rs.getObject("bank_amount_minor", Long.class), null,
            rs.getString("bank_reference"), null, null, null, rs.getString("status"), null))
        .list();
  }

  private static void addRange(List<String> where, Map<String, Object> params, String column, LocalDate from,
      LocalDate to) {
    if (from != null) {
      where.add(column + " >= :from");
      params.put("from", from.atStartOfDay().atOffset(ZoneOffset.UTC));
    }
    if (to != null) {
      where.add(column + " < :to"); // "to" is inclusive: up to the end of that UTC day
      params.put("to", to.plusDays(1).atStartOfDay().atOffset(ZoneOffset.UTC));
    }
  }

  // ------------------------------------------------------------------ timeline

  public record Entry(UUID id, String type, String memo, Instant createdAt, UUID initiatedBy, UUID idempotencyKey,
      String externalRef, UUID paymentIntentId) {}

  public record Posting(long id, UUID accountId, String accountType, String accountLabel, String vaNumber,
      long amountMinor, long balanceAfterMinor, Instant createdAt) {}

  public record WebhookEvent(long id, String eventId, String type, String bankReference, String vaNumber,
      Long amountMinor, String rawBody, boolean signatureValid, Instant receivedAt, UUID journalEntryId) {}

  public record PaymentIntent(UUID id, UUID merchantId, String merchantName, String orderRef, long amountMinor,
      String status, String customerEmail, Instant createdAt, Instant expiresAt) {}

  public record AuditEvent(long id, String type, String actorType, UUID actorUserId, String ip, Instant createdAt,
      JsonNode details) {}

  public record Timeline(Entry entry, List<Posting> postings, List<WebhookEvent> webhookEvents,
      PaymentIntent paymentIntent, List<AuditEvent> auditEvents, List<Item> reconciliationItems) {}

  public Optional<Timeline> timeline(UUID entryId) {
    Optional<Entry> found = jdbc.sql("""
            SELECT id, type, memo, created_at, initiated_by, idempotency_key, external_ref, payment_intent_id
            FROM wallet.journal_entries WHERE id = :id""")
        .param("id", entryId)
        .query((rs, n) -> new Entry(rs.getObject("id", UUID.class), rs.getString("type"), rs.getString("memo"),
            instant(rs, "created_at"), rs.getObject("initiated_by", UUID.class),
            rs.getObject("idempotency_key", UUID.class), rs.getString("external_ref"),
            rs.getObject("payment_intent_id", UUID.class)))
        .optional();
    return found.map(e -> new Timeline(e, postings(e.id()), webhookEvents(e), paymentIntent(e.paymentIntentId()),
        auditEvents(e), runs.itemsReferencing(e.id(), e.externalRef())));
  }

  private List<Posting> postings(UUID entryId) {
    return jdbc.sql("""
            SELECT p.id, p.account_id, a.type, a.va_number, u.display_name, u.email, p.amount_minor,
                   p.balance_after_minor, p.created_at
            FROM wallet.postings p JOIN wallet.accounts a ON a.id = p.account_id
            LEFT JOIN wallet.users u ON u.id = a.user_id
            WHERE p.journal_entry_id = :id ORDER BY p.id""")
        .param("id", entryId)
        .query((rs, n) -> new Posting(rs.getLong("id"), rs.getObject("account_id", UUID.class), rs.getString("type"),
            rs.getString("email") == null ? "Bank settlement"
                : rs.getString("display_name") + " <" + rs.getString("email") + ">",
            rs.getString("va_number"), rs.getLong("amount_minor"), rs.getLong("balance_after_minor"),
            instant(rs, "created_at")))
        .list();
  }

  private List<WebhookEvent> webhookEvents(Entry e) {
    return jdbc.sql("""
            SELECT id, event_id, type, bank_reference, va_number, amount_minor, raw_body, signature_valid,
                   received_at, journal_entry_id
            FROM wallet.bank_webhook_events
            WHERE journal_entry_id = :id OR (CAST(:ref AS varchar) IS NOT NULL AND bank_reference = :ref)
            ORDER BY received_at, id""")
        .param("id", e.id()).param("ref", e.externalRef())
        .query((rs, n) -> new WebhookEvent(rs.getLong("id"), rs.getString("event_id"), rs.getString("type"),
            rs.getString("bank_reference"), rs.getString("va_number"), rs.getObject("amount_minor", Long.class),
            rs.getString("raw_body"), rs.getBoolean("signature_valid"), instant(rs, "received_at"),
            rs.getObject("journal_entry_id", UUID.class)))
        .list();
  }

  private PaymentIntent paymentIntent(UUID id) {
    if (id == null) {
      return null;
    }
    return jdbc.sql("""
            SELECT pi.id, pi.merchant_id, m.name, pi.order_ref, pi.amount_minor, pi.status, u.email,
                   pi.created_at, pi.expires_at
            FROM wallet.payment_intents pi JOIN wallet.merchants m ON m.id = pi.merchant_id
            LEFT JOIN wallet.users u ON u.id = pi.customer_user_id
            WHERE pi.id = :id""")
        .param("id", id)
        .query((rs, n) -> new PaymentIntent(rs.getObject("id", UUID.class), rs.getObject("merchant_id", UUID.class),
            rs.getString("name"), rs.getString("order_ref"), rs.getLong("amount_minor"), rs.getString("status"),
            rs.getString("email"), instant(rs, "created_at"), instant(rs, "expires_at")))
        .optional().orElse(null);
  }

  /** Audit events whose details name this entry, its bank reference or its payment intent. */
  private List<AuditEvent> auditEvents(Entry e) {
    var conditions = new ArrayList<String>(List.of("details->>'journalEntryId' = :id"));
    Map<String, Object> params = new LinkedHashMap<>(Map.of("id", e.id().toString()));
    if (e.externalRef() != null) {
      conditions.add("details->>'bankReference' = :ref");
      conditions.add("details->>'reference' = :ref");
      params.put("ref", e.externalRef());
    }
    if (e.paymentIntentId() != null) {
      conditions.add("details->>'paymentIntentId' = :pi");
      params.put("pi", e.paymentIntentId().toString());
    }
    var spec = jdbc.sql("SELECT id, type, actor_type, actor_user_id, ip, created_at, CAST(details AS text) AS details"
        + " FROM wallet.audit_events WHERE " + String.join(" OR ", conditions) + " ORDER BY created_at, id");
    for (var p : params.entrySet()) {
      spec = spec.param(p.getKey(), p.getValue());
    }
    return spec.query((rs, n) -> new AuditEvent(rs.getLong("id"), rs.getString("type"), rs.getString("actor_type"),
            rs.getObject("actor_user_id", UUID.class), rs.getString("ip"), instant(rs, "created_at"),
            json.readTree(rs.getString("details"))))
        .list();
  }

  // ------------------------------------------------------------------ helpers

  private static UUID parseUuid(String s) {
    if (s == null || s.length() != 36) {
      return null;
    }
    try {
      return UUID.fromString(s);
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  static String escapeLike(String s) {
    return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
  }

  private static Instant instant(ResultSet rs, String column) throws SQLException {
    Timestamp ts = rs.getTimestamp(column);
    return ts == null ? null : ts.toInstant();
  }
}
