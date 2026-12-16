// nexxo-fp: e1035073
package com.walletdemo.reconciliation;

import com.walletdemo.bankintegration.BankStatementClient;
import com.walletdemo.bankintegration.BankStatementClient.BankStatement;
import com.walletdemo.ledger.AuditLog;
import com.walletdemo.ledger.LedgerIntegrity;
import com.walletdemo.ledger.LedgerQueries;
import com.walletdemo.reconciliation.ReconciliationModel.Kind;
import com.walletdemo.reconciliation.ReconciliationModel.RunSummary;
import com.walletdemo.reconciliation.ReconciliationModel.Status;
import com.walletdemo.reconciliation.ReconciliationModel.Trigger;
import com.walletdemo.shared.web.RequestInfo;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/**
 * Daily reconciliation for one UTC business day D (docs/design.md §7). Checks:
 * <ol>
 *   <li>ledger integrity (every entry sums to 0, balances = sum of postings, total = 0) → LEDGER_IMBALANCE;</li>
 *   <li>bank statement of D vs the wallet's BANK_DEPOSIT entries, matched by bank reference → MISSING_IN_WALLET,
 *       MISSING_IN_BANK, AMOUNT_MISMATCH;</li>
 *   <li>bank closing balance of D vs the wallet's view of it (−BANK_SETTLEMENT at end of D) → BALANCE_MISMATCH.</li>
 * </ol>
 * Callers serialize runs with ShedLock ({@link ReconciliationJob}); the partial unique index on
 * {@code reconciliation_runs (business_date) WHERE NOT superseded} is the second line of defence.
 */
@Service
public class ReconciliationService {

  private static final Logger log = LoggerFactory.getLogger(ReconciliationService.class);
  /** A RUNNING row older than the lock's maximum hold time belongs to a crashed instance. */
  private static final String STALE_RUNNING = "10 minutes";

  private final JdbcClient jdbc;
  private final TransactionTemplate tx;
  private final LedgerIntegrity integrity;
  private final LedgerQueries ledger;
  private final ObjectProvider<BankStatementClient> bankClient;
  private final ReconciliationRuns runs;
  private final ReconciliationAlerts alerts;
  private final AuditLog audit;
  private final ObjectMapper json;

  public ReconciliationService(JdbcClient jdbc, PlatformTransactionManager txManager, LedgerIntegrity integrity,
      LedgerQueries ledger, ObjectProvider<BankStatementClient> bankClient, ReconciliationRuns runs,
      ReconciliationAlerts alerts, AuditLog audit, ObjectMapper json) {
    this.jdbc = jdbc;
    this.tx = new TransactionTemplate(txManager);
    this.integrity = integrity;
    this.ledger = ledger;
    this.bankClient = bankClient;
    this.runs = runs;
    this.alerts = alerts;
    this.audit = audit;
    this.json = json;
  }

  /**
   * Runs reconciliation for {@code businessDate}. A MANUAL run always makes a new attempt (the previous run of that
   * date is kept and marked superseded). SCHEDULED / EXTERNAL runs make a new attempt only if the date has no run
   * yet, or its run FAILED or is stuck RUNNING; otherwise they return the existing run, so the in-app cron and the
   * external cron together still reconcile a day once.
   */
  public RunSummary run(LocalDate businessDate, Trigger trigger, UUID actorOrNull) {
    UUID runId;
    try {
      Optional<UUID> started = tx.execute(s -> start(businessDate, trigger));
      if (started.isEmpty()) {
        return runs.activeRun(businessDate).orElseThrow();
      }
      runId = started.get();
    } catch (DuplicateKeyException concurrent) {
      // Another instance inserted the active run for this date between our check and insert.
      log.info("Reconciliation for {} already started elsewhere", businessDate);
      return runs.activeRun(businessDate).orElseThrow(() -> concurrent);
    }

    Outcome outcome = check(businessDate);
    RunSummary summary = tx.execute(s -> finish(runId, outcome, trigger, actorOrNull));
    alerts.sendIfNeeded(summary);
    return summary;
  }

  /** Inserts the RUNNING row, or returns empty when an existing run of this date must be kept. */
  private Optional<UUID> start(LocalDate d, Trigger trigger) {
    var existing = jdbc.sql("""
            SELECT id, status, started_at < now() - CAST(:stale AS interval) AS stale,
                   started_at < (CAST(:d AS date) + 1)::timestamp AT TIME ZONE 'UTC' AS partial_day
            FROM wallet.reconciliation_runs WHERE business_date = :d AND NOT superseded FOR UPDATE""")
        .param("d", d).param("stale", STALE_RUNNING)
        .query((rs, n) -> new Object[] {rs.getObject("id", UUID.class), rs.getString("status"),
            rs.getBoolean("stale"), rs.getBoolean("partial_day")})
        .optional();
    if (existing.isPresent()) {
      String status = (String) existing.get()[1];
      // A finished run that started before the business day was over (e.g. an admin "Run now" for today) only saw
      // part of the day: the scheduled run must redo it (found by the independent review).
      boolean partialDay = !Status.RUNNING.name().equals(status) && (Boolean) existing.get()[3];
      boolean retryable = Status.FAILED.name().equals(status) || partialDay
          || (Status.RUNNING.name().equals(status) && (Boolean) existing.get()[2]);
      if (trigger != Trigger.MANUAL && !retryable) {
        return Optional.empty();
      }
      jdbc.sql("UPDATE wallet.reconciliation_runs SET superseded = true WHERE id = :id")
          .param("id", existing.get()[0]).update();
    }
    UUID id = UUID.randomUUID();
    jdbc.sql("""
            INSERT INTO wallet.reconciliation_runs (id, business_date, trigger, status)
            VALUES (:id, :d, :trigger, 'RUNNING')""")
        .param("id", id).param("d", d).param("trigger", trigger.name())
        .update();
    return Optional.of(id);
  }

  // ------------------------------------------------------------------ checks

  record Finding(Kind kind, String bankReference, UUID journalEntryId, Long bankAmountMinor, Long walletAmountMinor,
      Map<String, Object> details) {}

  record Outcome(List<Finding> findings, int matched, boolean ledgerOk, Boolean balanceOk, Long bankClosingMinor,
      Long walletSettlementMinor, String error) {}

  private record WalletDeposit(UUID entryId, String reference, long amountMinor) {}

  Outcome check(LocalDate d) {
    List<Finding> findings = new ArrayList<>();

    // (1) ledger integrity
    var report = integrity.check();
    report.unbalancedEntries().forEach(id -> findings.add(new Finding(Kind.LEDGER_IMBALANCE, null, id, null, null,
        Map.of("message", "journal entry postings do not sum to 0 or have fewer than 2 lines"))));
    report.balanceMismatches().forEach(m -> findings.add(new Finding(Kind.LEDGER_IMBALANCE, null, null, null,
        m.storedMinor(), Map.of("message", "stored balance differs from the sum of postings",
            "accountId", m.accountId().toString(), "storedMinor", m.storedMinor(),
            "postingsSumMinor", m.postingsSumMinor()))));
    if (report.totalOfAllBalances() != 0) {
      findings.add(new Finding(Kind.LEDGER_IMBALANCE, null, null, null, report.totalOfAllBalances(),
          Map.of("message", "sum of all account balances is not 0", "totalMinor", report.totalOfAllBalances())));
    }

    // (2) bank statement vs wallet deposits
    BankStatement statement;
    try {
      statement = fetch(d);
    } catch (RuntimeException e) {
      log.warn("Reconciliation for {}: bank statement unavailable: {}", d, e.toString());
      String error = "Bank statement unavailable: " + (e.getMessage() == null ? e.getClass().getSimpleName()
          : e.getMessage());
      return new Outcome(findings, 0, report.ok(), null, null, null, error);
    }

    Map<String, BankStatementClient.Entry> bankByRef = new LinkedHashMap<>();
    statement.entries().forEach(e -> bankByRef.put(e.reference(), e));
    Map<String, WalletDeposit> walletByRef = depositsByReference(bankByRef.keySet());

    int matched = 0;
    for (var bank : bankByRef.values()) {
      WalletDeposit wallet = walletByRef.get(bank.reference());
      Map<String, Object> bankDetails = new LinkedHashMap<>();
      bankDetails.put("vaNumber", bank.vaNumber());
      bankDetails.put("amountMinor", bank.amountMinor());
      bankDetails.put("bankCreatedAt", String.valueOf(bank.createdAt()));
      if (wallet == null) {
        findings.add(new Finding(Kind.MISSING_IN_WALLET, bank.reference(), null, bank.amountMinor(), null,
            bankDetails));
      } else if (wallet.amountMinor() != bank.amountMinor()) {
        findings.add(new Finding(Kind.AMOUNT_MISMATCH, bank.reference(), wallet.entryId(), bank.amountMinor(),
            wallet.amountMinor(), bankDetails));
      } else {
        matched++;
      }
    }

    BankStatement previousDay = null;
    boolean previousDayFetched = false;
    for (WalletDeposit wallet : depositsCreatedOn(d)) {
      if (bankByRef.containsKey(wallet.reference())) {
        continue;
      }
      if (bankReportedEarlier(wallet.reference(), d)) {
        continue; // bank booked it before D (posted late by webhook retry or by an admin repair)
      }
      if (!previousDayFetched) {
        previousDayFetched = true;
        try {
          previousDay = fetch(d.minusDays(1)); // a deposit booked by the bank just before midnight
        } catch (RuntimeException e) {
          log.info("Reconciliation for {}: previous day statement unavailable: {}", d, e.toString());
        }
      }
      if (previousDay != null
          && previousDay.entries().stream().anyMatch(e -> e.reference().equals(wallet.reference()))) {
        continue;
      }
      findings.add(new Finding(Kind.MISSING_IN_BANK, wallet.reference(), wallet.entryId(), null,
          wallet.amountMinor(), Map.of("message", "wallet credited a deposit the bank statement does not show")));
    }

    // (3) bank closing balance vs the wallet's view of the pooled account at the end of D
    long walletView = walletViewOfBankBalance(d, bankByRef.keySet());
    boolean balanceOk = walletView == statement.closingMinor();
    if (!balanceOk) {
      findings.add(new Finding(Kind.BALANCE_MISMATCH, null, null, statement.closingMinor(), walletView,
          Map.of("message", "bank closing balance differs from -BANK_SETTLEMENT at end of day",
              "differenceMinor", statement.closingMinor() - walletView)));
    }
    return new Outcome(findings, matched, report.ok(), balanceOk, statement.closingMinor(), walletView, null);
  }

  private BankStatement fetch(LocalDate d) {
    BankStatementClient client = bankClient.getIfAvailable();
    if (client == null) {
      throw new IllegalStateException("bank statement client is not configured");
    }
    BankStatement statement = client.fetchStatement(d);
    if (statement == null || statement.entries() == null) {
      throw new IllegalStateException("bank returned no statement");
    }
    return statement;
  }

  /** Wallet BANK_DEPOSIT entries with these references, whatever day they were posted. */
  private Map<String, WalletDeposit> depositsByReference(Set<String> references) {
    Map<String, WalletDeposit> byRef = new HashMap<>();
    if (references.isEmpty()) {
      return byRef;
    }
    jdbc.sql("""
            SELECT j.id, j.external_ref, p.amount_minor FROM wallet.journal_entries j
            JOIN wallet.postings p ON p.journal_entry_id = j.id AND p.amount_minor > 0
            WHERE j.type = 'BANK_DEPOSIT' AND j.external_ref IN (:refs)""")
        .param("refs", List.copyOf(references))
        .query((rs, n) -> new WalletDeposit(rs.getObject("id", UUID.class), rs.getString("external_ref"),
            rs.getLong("amount_minor")))
        .list()
        .forEach(w -> byRef.put(w.reference(), w));
    return byRef;
  }

  /** Wallet BANK_DEPOSIT entries posted during UTC day D. Amount = the credit to the user wallet. */
  private List<WalletDeposit> depositsCreatedOn(LocalDate d) {
    return jdbc.sql("""
            SELECT j.id, j.external_ref, p.amount_minor FROM wallet.journal_entries j
            JOIN wallet.postings p ON p.journal_entry_id = j.id AND p.amount_minor > 0
            WHERE j.type = 'BANK_DEPOSIT' AND j.created_at >= :from AND j.created_at < :to
            ORDER BY j.created_at""")
        .param("from", startOf(d)).param("to", startOf(d.plusDays(1)))
        .query((rs, n) -> new WalletDeposit(rs.getObject("id", UUID.class), rs.getString("external_ref"),
            rs.getLong("amount_minor")))
        .list();
  }

  /** True if an earlier day's statement reported this reference (it was found MISSING_IN_WALLET before). */
  private boolean bankReportedEarlier(String reference, LocalDate d) {
    return jdbc.sql("""
            SELECT EXISTS (SELECT 1 FROM wallet.reconciliation_items i
              JOIN wallet.reconciliation_runs r ON r.id = i.run_id
              WHERE i.kind = 'MISSING_IN_WALLET' AND i.bank_reference = :ref AND r.business_date < :d)""")
        .param("ref", reference).param("d", d).query(Boolean.class).single();
  }

  /**
   * What the bank should hold for wallet users at the end of D, from the wallet's books: −(BANK_SETTLEMENT postings
   * before D+1), plus deposits the bank booked on or before D that the wallet posted later (a webhook retried after
   * midnight, or an admin posting a missing deposit). Computed from postings, so re-running an old day stays correct.
   */
  long walletViewOfBankBalance(LocalDate d, Set<String> statementReferences) {
    UUID settlement = ledger.bankSettlement().id();
    long settlementAtEndOfDay = jdbc.sql("""
            SELECT coalesce(sum(amount_minor), 0) FROM wallet.postings
            WHERE account_id = :acc AND created_at < :to""")
        .param("acc", settlement).param("to", startOf(d.plusDays(1)))
        .query(Long.class).single();
    Set<String> bookedByBank = new HashSet<>(statementReferences);
    bookedByBank.addAll(jdbc.sql("""
            SELECT DISTINCT i.bank_reference FROM wallet.reconciliation_items i
            JOIN wallet.reconciliation_runs r ON r.id = i.run_id
            WHERE i.kind = 'MISSING_IN_WALLET' AND r.business_date <= :d AND i.bank_reference IS NOT NULL""")
        .param("d", d).query(String.class).list());
    long postedLater = 0;
    if (!bookedByBank.isEmpty()) {
      postedLater = jdbc.sql("""
              SELECT coalesce(sum(p.amount_minor), 0) FROM wallet.journal_entries j
              JOIN wallet.postings p ON p.journal_entry_id = j.id AND p.account_id = :acc
              WHERE j.type = 'BANK_DEPOSIT' AND j.created_at >= :to AND j.external_ref IN (:refs)""")
          .param("acc", settlement).param("to", startOf(d.plusDays(1))).param("refs", List.copyOf(bookedByBank))
          .query(Long.class).single();
    }
    return -(settlementAtEndOfDay + postedLater);
  }

  static OffsetDateTime startOf(LocalDate d) {
    return d.atStartOfDay().atOffset(ZoneOffset.UTC);
  }

  // ------------------------------------------------------------------ result

  private RunSummary finish(UUID runId, Outcome o, Trigger trigger, UUID actor) {
    for (Finding f : o.findings()) {
      jdbc.sql("""
              INSERT INTO wallet.reconciliation_items
                (run_id, kind, bank_reference, journal_entry_id, bank_amount_minor, wallet_amount_minor, details)
              VALUES (:run, :kind, :ref, :entry, :bank, :wallet, :details)""")
          .param("run", runId).param("kind", f.kind().name()).param("ref", f.bankReference())
          .param("entry", f.journalEntryId()).param("bank", f.bankAmountMinor())
          .param("wallet", f.walletAmountMinor()).param("details", json.writeValueAsString(f.details()))
          .update();
    }
    Status status = o.error() != null ? Status.FAILED : o.findings().isEmpty() ? Status.CLEAN : Status.ISSUES;
    jdbc.sql("""
            UPDATE wallet.reconciliation_runs
            SET status = :status, finished_at = now(), matched_count = :matched, issue_count = :issues,
                ledger_ok = :ledgerOk, balance_ok = :balanceOk, bank_closing_minor = :closing,
                wallet_settlement_minor = :walletView, error = :error
            WHERE id = :id""")
        .param("status", status.name()).param("matched", o.matched()).param("issues", o.findings().size())
        .param("ledgerOk", o.ledgerOk()).param("balanceOk", o.balanceOk())
        .param("closing", o.bankClosingMinor()).param("walletView", o.walletSettlementMinor())
        .param("error", o.error()).param("id", runId)
        .update();
    RunSummary summary = runs.run(runId).orElseThrow();
    Map<String, Object> details = new LinkedHashMap<>();
    details.put("runId", runId.toString());
    details.put("businessDate", summary.businessDate().toString());
    details.put("trigger", trigger.name());
    details.put("status", status.name());
    details.put("issueCount", summary.issueCount());
    details.put("issuesByKind", summary.issuesByKind());
    audit.record(actor, actor == null ? AuditLog.ActorType.SYSTEM : AuditLog.ActorType.ADMIN,
        "RECONCILIATION_RUN", RequestInfo.system(), details);
    log.info("Reconciliation for {} ({}) finished: {} with {} issue(s)", summary.businessDate(), trigger, status,
        summary.issueCount());
    return summary;
  }
}
