// nexxo-fp: 4a4519cc
package com.walletdemo.reconciliation;

import com.walletdemo.reconciliation.ReconciliationModel.Item;
import com.walletdemo.reconciliation.ReconciliationModel.Kind;
import com.walletdemo.reconciliation.ReconciliationModel.RunDetail;
import com.walletdemo.reconciliation.ReconciliationModel.RunSummary;
import com.walletdemo.reconciliation.ReconciliationModel.Status;
import com.walletdemo.reconciliation.ReconciliationModel.Trigger;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Reads reconciliation runs and items (used by the job and the admin API). */
@Component
public class ReconciliationRuns {

  static final String RUN_COLUMNS = """
      id, business_date, trigger, status, superseded, started_at, finished_at, matched_count, issue_count,
      ledger_ok, balance_ok, bank_closing_minor, wallet_settlement_minor, error""";

  static final String ITEM_COLUMNS = """
      id, run_id, kind, bank_reference, journal_entry_id, bank_amount_minor, wallet_amount_minor, details, status,
      resolution_note, resolved_by, resolved_at""";

  private final JdbcClient jdbc;
  private final ObjectMapper json;

  public ReconciliationRuns(JdbcClient jdbc, ObjectMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  public Optional<RunSummary> run(UUID id) {
    return jdbc.sql("SELECT " + RUN_COLUMNS + " FROM wallet.reconciliation_runs WHERE id = :id")
        .param("id", id).query(this::mapRun).optional().map(this::withCounts);
  }

  /** The run that counts for this date (the one not superseded by a later manual re-run). */
  public Optional<RunSummary> activeRun(LocalDate businessDate) {
    return jdbc.sql("SELECT " + RUN_COLUMNS
            + " FROM wallet.reconciliation_runs WHERE business_date = :d AND NOT superseded")
        .param("d", businessDate).query(this::mapRun).optional().map(this::withCounts);
  }

  /** Most recently started run that is not superseded. */
  public Optional<RunSummary> lastRun() {
    return jdbc.sql("SELECT " + RUN_COLUMNS + " FROM wallet.reconciliation_runs WHERE NOT superseded"
            + " ORDER BY started_at DESC, id DESC LIMIT 1")
        .query(this::mapRun).optional().map(this::withCounts);
  }

  public record Page(List<RunSummary> items, String nextCursor) {}

  /** Newest first, keyset pagination on (started_at, id); superseded runs included and flagged. */
  public Page runs(Instant beforeStartedAt, UUID beforeId, int limit) {
    String where = beforeStartedAt == null ? "" : " WHERE (started_at, id) < (:at, :id)";
    var spec = jdbc.sql("SELECT " + RUN_COLUMNS + " FROM wallet.reconciliation_runs" + where
        + " ORDER BY started_at DESC, id DESC LIMIT :limit").param("limit", limit + 1);
    if (beforeStartedAt != null) {
      spec = spec.param("at", Timestamp.from(beforeStartedAt)).param("id", beforeId);
    }
    List<RunSummary> rows = spec.query(this::mapRun).list();
    String next = null;
    if (rows.size() > limit) {
      rows = rows.subList(0, limit);
      RunSummary last = rows.getLast();
      next = RunCursor.encode(last.startedAt(), last.id());
    }
    return new Page(rows.stream().map(this::withCounts).toList(), next);
  }

  public Optional<RunDetail> detail(UUID id) {
    return run(id).map(r -> new RunDetail(r, items(id)));
  }

  public List<Item> items(UUID runId) {
    return jdbc.sql("SELECT " + ITEM_COLUMNS + " FROM wallet.reconciliation_items WHERE run_id = :id ORDER BY id")
        .param("id", runId).query(this::mapItem).list();
  }

  public Optional<Item> item(long id) {
    return jdbc.sql("SELECT " + ITEM_COLUMNS + " FROM wallet.reconciliation_items WHERE id = :id")
        .param("id", id).query(this::mapItem).optional();
  }

  /** Items that mention this journal entry or this bank reference (admin timeline). */
  public List<Item> itemsReferencing(UUID journalEntryId, String bankReference) {
    return jdbc.sql("SELECT " + ITEM_COLUMNS + " FROM wallet.reconciliation_items"
            + " WHERE journal_entry_id = :id OR (CAST(:ref AS varchar) IS NOT NULL AND bank_reference = :ref)"
            + " ORDER BY id")
        .param("id", journalEntryId).param("ref", bankReference).query(this::mapItem).list();
  }

  /** OPEN items of runs that still count (not superseded). */
  public int openIssueCount() {
    return jdbc.sql("""
            SELECT count(*) FROM wallet.reconciliation_items i
            JOIN wallet.reconciliation_runs r ON r.id = i.run_id
            WHERE i.status = 'OPEN' AND NOT r.superseded""")
        .query(Integer.class).single();
  }

  Map<String, Integer> issuesByKind(UUID runId) {
    Map<String, Integer> counts = new LinkedHashMap<>();
    jdbc.sql("SELECT kind, count(*) AS n FROM wallet.reconciliation_items WHERE run_id = :id GROUP BY kind"
            + " ORDER BY kind")
        .param("id", runId)
        .query((rs, n) -> counts.put(rs.getString("kind"), rs.getInt("n")))
        .list();
    return counts;
  }

  private RunSummary mapRun(ResultSet rs, int n) throws SQLException {
    return new RunSummary(
        rs.getObject("id", UUID.class),
        rs.getObject("business_date", LocalDate.class),
        Trigger.valueOf(rs.getString("trigger")),
        Status.valueOf(rs.getString("status")),
        rs.getBoolean("superseded"),
        instant(rs, "started_at"),
        instant(rs, "finished_at"),
        rs.getInt("matched_count"),
        rs.getInt("issue_count"),
        rs.getObject("ledger_ok", Boolean.class),
        rs.getObject("balance_ok", Boolean.class),
        rs.getObject("bank_closing_minor", Long.class),
        rs.getObject("wallet_settlement_minor", Long.class),
        rs.getString("error"),
        Map.of()); // filled by withCounts, after the result set is closed
  }

  private RunSummary withCounts(RunSummary r) {
    return new RunSummary(r.id(), r.businessDate(), r.trigger(), r.status(), r.superseded(), r.startedAt(),
        r.finishedAt(), r.matchedCount(), r.issueCount(), r.ledgerOk(), r.balanceOk(), r.bankClosingMinor(),
        r.walletSettlementMinor(), r.error(), issuesByKind(r.id()));
  }

  private Item mapItem(ResultSet rs, int n) throws SQLException {
    String details = rs.getString("details");
    JsonNode node = details == null ? null : json.readTree(details);
    return new Item(
        rs.getLong("id"),
        rs.getObject("run_id", UUID.class),
        Kind.valueOf(rs.getString("kind")),
        rs.getString("bank_reference"),
        rs.getObject("journal_entry_id", UUID.class),
        rs.getObject("bank_amount_minor", Long.class),
        rs.getObject("wallet_amount_minor", Long.class),
        node,
        rs.getString("status"),
        rs.getString("resolution_note"),
        rs.getObject("resolved_by", UUID.class),
        instant(rs, "resolved_at"));
  }

  static Instant instant(ResultSet rs, String column) throws SQLException {
    Timestamp ts = rs.getTimestamp(column);
    return ts == null ? null : ts.toInstant();
  }
}
