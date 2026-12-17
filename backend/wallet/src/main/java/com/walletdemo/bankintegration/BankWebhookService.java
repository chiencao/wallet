// nexxo-fp: f047cf51
package com.walletdemo.bankintegration;

import com.walletdemo.ledger.Account;
import com.walletdemo.ledger.AuditLog;
import com.walletdemo.ledger.JournalCommand;
import com.walletdemo.ledger.LedgerQueries;
import com.walletdemo.ledger.LedgerService;
import com.walletdemo.ledger.PostedEntry;
import com.walletdemo.shared.config.AppProperties;
import com.walletdemo.shared.web.ApiException;
import com.walletdemo.shared.web.RequestInfo;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Receives the bank's {@code deposit.completed} webhooks (docs/design.md §3, §6).
 *
 * <ol>
 *   <li>Every request is stored in the append-only {@code wallet.bank_webhook_events} with {@code signature_valid}.
 *       A request with a bad signature is stored with {@code event_id = NULL} (its content is not trusted, and a
 *       forger must not be able to "use up" a real event id) and refused with 401: nothing is credited.</li>
 *   <li>Signed event already stored (same {@code eventId}) → 200, nothing credited again.</li>
 *   <li>Unknown virtual account → event stored without a journal entry, 202: the money is at the bank but belongs to
 *       no wallet; reconciliation reports it (MISSING_IN_WALLET) and an admin decides.</li>
 *   <li>Otherwise one {@code BANK_DEPOSIT} journal entry (idempotent on the bank reference), then the event row with
 *       its journal entry id and an audit event, in one transaction.</li>
 * </ol>
 * Double-credit protection does not depend on ordering luck: the ledger entry is unique by {@code external_ref}, and
 * the event row is unique by {@code event_id} ({@code ON CONFLICT DO NOTHING}). Two concurrent deliveries of the
 * same event both reach the ledger, one posts and the other gets the replay. The ledger post commits on its own
 * (LedgerService owns its transaction and race handling); if the process died before the event row was written, the
 * bank's retry finds the entry by reference and writes the row then.
 */
@Service
public class BankWebhookService {

  public enum Outcome { CREDITED, DUPLICATE, UNKNOWN_ACCOUNT, IGNORED }

  /** Invalid-signature requests allowed per IP per minute, and how much of their body is kept. */
  static final int INVALID_SIGNATURES_PER_MINUTE = 20;
  static final int MAX_STORED_INVALID_BODY = 4096;
  private final com.walletdemo.shared.web.IpRateLimiter invalidSignatureLimiter =
      new com.walletdemo.shared.web.IpRateLimiter(INVALID_SIGNATURES_PER_MINUTE);

  static final String DEPOSIT_COMPLETED = "deposit.completed";

  private static final Logger log = LoggerFactory.getLogger(BankWebhookService.class);

  private final JdbcClient jdbc;
  private final TransactionTemplate tx;
  private final LedgerService ledger;
  private final LedgerQueries ledgerQueries;
  private final AuditLog audit;
  private final ObjectMapper json;
  private final Clock clock;
  private final String secret;

  public BankWebhookService(JdbcClient jdbc, PlatformTransactionManager transactionManager, LedgerService ledger,
      LedgerQueries ledgerQueries, AuditLog audit, ObjectMapper json, Clock clock, AppProperties props) {
    this.jdbc = jdbc;
    this.tx = new TransactionTemplate(transactionManager);
    this.ledger = ledger;
    this.ledgerQueries = ledgerQueries;
    this.audit = audit;
    this.json = json;
    this.clock = clock;
    this.secret = props.bank().webhookSecret();
  }

  record Event(String eventId, String type, String reference, String vaNumber, long amountMinor, String currency) {}

  public Outcome handle(String rawBody, String signatureHeader, RequestInfo request) {
    var check = WebhookSignature.verify(signatureHeader, rawBody, secret, clock.instant());
    if (check != WebhookSignature.Result.VALID) {
      // Refused requests are kept for the audit trail, but a forger must not be able to flood the table:
      // per-IP budget for INVALID requests only (the real bank, signing correctly, is never throttled).
      long retryAfter = invalidSignatureLimiter.tryAcquire(request == null ? null : request.ip());
      if (retryAfter > 0) {
        throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "rate-limited", "Too many requests",
            "Too many invalid webhook requests; retry in " + retryAfter + " s");
      }
      String stored = rawBody == null ? "" : rawBody;
      insertEvent(null, stored.length() > MAX_STORED_INVALID_BODY ? stored.substring(0, MAX_STORED_INVALID_BODY) : stored,
          false, null);
      log.warn("Bank webhook refused: signature {}", check);
      throw new ApiException(HttpStatus.UNAUTHORIZED, "invalid-signature", "Unauthorized",
          "Bank-Signature is missing, stale or invalid");
    }

    Event event = parse(rawBody);
    if (event == null) {
      insertEvent(null, rawBody, true, null);
      throw ApiException.badRequest("invalid-webhook", "Webhook body is not a valid deposit event");
    }
    if (eventExists(event.eventId())) {
      return Outcome.DUPLICATE;
    }
    if (!DEPOSIT_COMPLETED.equals(event.type())) {
      return insertEvent(event, rawBody, true, null) ? Outcome.IGNORED : Outcome.DUPLICATE;
    }

    Optional<Account> wallet = ledgerQueries.walletByVaNumber(event.vaNumber()).filter(Account::isUserWallet);
    if (wallet.isEmpty()) {
      log.warn("Bank webhook {} for unknown virtual account; stored, not credited", event.reference());
      return insertEvent(event, rawBody, true, null) ? Outcome.UNKNOWN_ACCOUNT : Outcome.DUPLICATE;
    }

    // One transaction for the credit, the event row and the audit row (LedgerService joins it): a crash can no longer
    // leave a credited deposit without its TOPUP audit (found by the independent review).
    return tx.execute(status -> creditAndRecord(event, rawBody, wallet.get(), request));
  }

  private Outcome creditAndRecord(Event event, String rawBody, Account wallet, RequestInfo request) {
    PostedEntry entry = ledger.post(JournalCommand.bankDeposit(event.reference(), ledgerQueries.bankSettlement().id(),
        wallet.id(), event.amountMinor(), null, "Bank top-up"));
    long credited = entry.lineFor(wallet.id()).amountMinor();
    if (credited != event.amountMinor()) {
      // Same reference already posted with another amount: never post twice; reconciliation shows the mismatch.
      log.error("Bank reference {} already posted with amount {}, webhook says {}", event.reference(), credited,
          event.amountMinor());
    }

    boolean fresh = insertEvent(event, rawBody, true, entry.id()); // ON CONFLICT DO NOTHING: never aborts the tx
    if (!entry.replayed()) {
      // Audit every credit exactly once: it commits (or rolls back) together with the credit itself.
      Map<String, Object> details = new LinkedHashMap<>();
      details.put("eventId", event.eventId());
      details.put("bankReference", event.reference());
      details.put("amountMinor", event.amountMinor());
      details.put("walletAccountId", wallet.id().toString());
      details.put("userId", String.valueOf(wallet.userId()));
      details.put("journalEntryId", entry.id().toString());
      audit.record(null, AuditLog.ActorType.BANK, "TOPUP", request, details);
    }
    return fresh && !entry.replayed() ? Outcome.CREDITED : Outcome.DUPLICATE;
  }

  private boolean eventExists(String eventId) {
    return jdbc.sql("SELECT count(*) FROM wallet.bank_webhook_events WHERE event_id = :id")
        .param("id", eventId).query(Long.class).single() > 0;
  }

  /** Appends the event; returns false when an event with the same id is already stored. */
  private boolean insertEvent(Event e, String rawBody, boolean signatureValid, UUID journalEntryId) {
    return jdbc.sql("""
            INSERT INTO wallet.bank_webhook_events
              (event_id, type, bank_reference, va_number, amount_minor, raw_body, signature_valid, journal_entry_id)
            VALUES (:eventId, :type, :ref, :va, :amount, :raw, :valid, :entry)
            ON CONFLICT (event_id) DO NOTHING""")
        .param("eventId", e == null ? null : e.eventId())
        .param("type", e == null ? null : e.type())
        .param("ref", e == null ? null : e.reference())
        .param("va", e == null ? null : e.vaNumber())
        .param("amount", e == null ? null : e.amountMinor())
        .param("raw", rawBody)
        .param("valid", signatureValid)
        .param("entry", journalEntryId)
        .update() == 1;
  }

  /** Strict parse: required strings within column sizes, integer cents > 0 (no floats), USD only. */
  Event parse(String rawBody) {
    try {
      JsonNode root = json.readTree(rawBody);
      if (root == null || !root.isObject()) {
        return null;
      }
      String eventId = text(root, "eventId", 64);
      String type = text(root, "type", 40);
      String reference = text(root, "reference", 64);
      String va = text(root, "vaNumber", 20);
      String currency = text(root, "currency", 3);
      JsonNode amount = root.get("amountMinor");
      if (eventId == null || type == null || reference == null || va == null || !"USD".equals(currency)
          || amount == null || !amount.isIntegralNumber() || !amount.canConvertToLong() || amount.longValue() <= 0) {
        return null;
      }
      return new Event(eventId, type, reference, va, amount.longValue(), currency);
    } catch (JacksonException e) {
      return null;
    }
  }

  private static String text(JsonNode root, String field, int maxLength) {
    JsonNode node = root.get(field);
    if (node == null || !node.isString()) {
      return null;
    }
    String value = node.stringValue();
    return value.isBlank() || value.length() > maxLength ? null : value;
  }
}
