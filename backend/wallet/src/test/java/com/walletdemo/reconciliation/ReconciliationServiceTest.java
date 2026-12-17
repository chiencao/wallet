// nexxo-fp: 0b03b93e
package com.walletdemo.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.walletdemo.bankintegration.BankStatementClient.BankUnavailableException;
import com.walletdemo.ledger.LedgerIntegrity;
import com.walletdemo.reconciliation.ReconciliationModel.Item;
import com.walletdemo.reconciliation.ReconciliationModel.Kind;
import com.walletdemo.reconciliation.ReconciliationModel.RunSummary;
import com.walletdemo.reconciliation.ReconciliationModel.Status;
import com.walletdemo.reconciliation.ReconciliationModel.Trigger;
import com.walletdemo.shared.web.ApiException;
import com.walletdemo.support.TestData.TestUser;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Use cases 11 and 13 (design §9): checks, alert email, supersede, single instance. */
class ReconciliationServiceTest extends ReconciliationTestBase {

  @Autowired ReconciliationService service;
  @Autowired ReconciliationJob job;
  @Autowired ReconciliationRuns runs;
  @Autowired LedgerIntegrity integrity;

  @Test
  void seededDepositsOfYesterdayReconcileClean() {
    LocalDate yesterday = LocalDate.now(ZoneOffset.UTC).minusDays(1);
    TestUser alice = new TestUser(null, null, null, "USER", ledger.walletByVaNumber("9704000000000001").orElseThrow());
    TestUser bob = new TestUser(null, null, null, "USER", ledger.walletByVaNumber("9704000000000002").orElseThrow());
    when(bank.fetchStatement(yesterday)).thenReturn(statement(yesterday, correctClosing(yesterday),
        bankEntry("BNK-SEED-000001", alice, 10000, yesterday), bankEntry("BNK-SEED-000002", bob, 10000, yesterday)));

    RunSummary run = service.run(yesterday, Trigger.MANUAL, null);

    assertThat(run.status()).isEqualTo(Status.CLEAN);
    assertThat(run.matchedCount()).isEqualTo(2);
    assertThat(run.issueCount()).isZero();
    assertThat(run.ledgerOk()).isTrue();
    assertThat(run.balanceOk()).isTrue();
    assertThat(run.finishedAt()).isNotNull();
    verifyNoMail();
    assertThat(auditCount("RECONCILIATION_RUN", run.id())).isEqualTo(1);
  }

  @Test
  void bankEntryMissingInWalletIsReportedAndEmailed() {
    LocalDate day = LocalDate.of(2001, 1, 10);
    TestUser user = data.user();
    String matched = ref("BNK-MW-OK");
    String missing = ref("BNK-MW-MISSING");
    pastDeposit(user, matched, 1500, day);
    when(bank.fetchStatement(day)).thenReturn(statement(day, correctClosing(day) + 700,
        bankEntry(matched, user, 1500, day), bankEntry(missing, user, 700, day)));

    RunSummary run = service.run(day, Trigger.SCHEDULED, null);

    assertThat(run.status()).isEqualTo(Status.ISSUES);
    assertThat(run.matchedCount()).isEqualTo(1);
    Item item = only(runs.items(run.id()), Kind.MISSING_IN_WALLET);
    assertThat(item.bankReference()).isEqualTo(missing);
    assertThat(item.bankAmountMinor()).isEqualTo(700);
    assertThat(item.details().get("vaNumber").asString()).isEqualTo(user.wallet().vaNumber());
    assertThat(item.status()).isEqualTo("OPEN");
    // the bank holds 7.00 more than the wallet books say
    assertThat(run.balanceOk()).isFalse();
    assertThat(run.issuesByKind()).containsEntry("MISSING_IN_WALLET", 1).containsEntry("BALANCE_MISMATCH", 1);

    var mails = sentMails();
    assertThat(mails).hasSize(1);
    assertThat(mails.getFirst().getSubject()).isEqualTo("[Wallet] Reconciliation 2001-01-10: 2 issue(s)");
    assertThat(mails.getFirst().getTo()).containsExactly("admin@demo.local");
    assertThat(mails.getFirst().getText()).contains("MISSING_IN_WALLET: 1")
        .contains("/wallet/admin/reconciliation/runs/" + run.id());
    assertThat(auditCount("RECONCILIATION_ALERT_SENT", run.id())).isEqualTo(1);
  }

  @Test
  void walletDepositMissingInBankIsReported() {
    LocalDate day = LocalDate.of(2001, 1, 20);
    TestUser user = data.user();
    String reference = ref("BNK-MB");
    UUID entry = pastDeposit(user, reference, 900, day);
    when(bank.fetchStatement(day)).thenReturn(statement(day, correctClosing(day)));

    RunSummary run = service.run(day, Trigger.SCHEDULED, null);

    assertThat(run.status()).isEqualTo(Status.ISSUES);
    Item item = only(runs.items(run.id()), Kind.MISSING_IN_BANK);
    assertThat(item.journalEntryId()).isEqualTo(entry);
    assertThat(item.bankReference()).isEqualTo(reference);
    assertThat(item.walletAmountMinor()).isEqualTo(900);
    assertThat(run.issueCount()).isEqualTo(1);
  }

  @Test
  void depositBookedByTheBankTheDayBeforeIsNotMissing() {
    LocalDate day = LocalDate.of(2001, 1, 25);
    TestUser user = data.user();
    String reference = ref("BNK-MIDNIGHT");
    pastDeposit(user, reference, 400, day); // wallet posted it just after midnight
    when(bank.fetchStatement(day)).thenReturn(statement(day, correctClosing(day)));
    when(bank.fetchStatement(day.minusDays(1)))
        .thenReturn(statement(day.minusDays(1), 0, bankEntry(reference, user, 400, day.minusDays(1))));

    RunSummary run = service.run(day, Trigger.SCHEDULED, null);

    assertThat(run.status()).isEqualTo(Status.CLEAN);
  }

  @Test
  void amountMismatchIsReported() {
    LocalDate day = LocalDate.of(2001, 1, 30);
    TestUser user = data.user();
    String reference = ref("BNK-AM");
    UUID entry = pastDeposit(user, reference, 1000, day);
    when(bank.fetchStatement(day)).thenReturn(statement(day, correctClosing(day),
        bankEntry(reference, user, 1200, day)));

    RunSummary run = service.run(day, Trigger.SCHEDULED, null);

    Item item = only(runs.items(run.id()), Kind.AMOUNT_MISMATCH);
    assertThat(item.journalEntryId()).isEqualTo(entry);
    assertThat(item.bankAmountMinor()).isEqualTo(1200);
    assertThat(item.walletAmountMinor()).isEqualTo(1000);
    assertThat(run.matchedCount()).isZero();
  }

  @Test
  void balanceMismatchIsReported() {
    LocalDate day = LocalDate.of(2001, 2, 10);
    TestUser user = data.user();
    String reference = ref("BNK-BM");
    pastDeposit(user, reference, 300, day);
    long closing = correctClosing(day) + 1;
    when(bank.fetchStatement(day)).thenReturn(statement(day, closing, bankEntry(reference, user, 300, day)));

    RunSummary run = service.run(day, Trigger.SCHEDULED, null);

    assertThat(run.status()).isEqualTo(Status.ISSUES);
    assertThat(run.balanceOk()).isFalse();
    assertThat(run.matchedCount()).isEqualTo(1);
    assertThat(run.bankClosingMinor()).isEqualTo(closing);
    assertThat(run.walletSettlementMinor()).isEqualTo(closing - 1);
    Item item = only(runs.items(run.id()), Kind.BALANCE_MISMATCH);
    assertThat(item.bankAmountMinor()).isEqualTo(closing);
    assertThat(item.walletAmountMinor()).isEqualTo(closing - 1);
    assertThat(run.issueCount()).isEqualTo(1);
  }

  @Test
  void bankUnavailableFailsTheRunAlertsAndTheExternalCronRetries() {
    LocalDate day = LocalDate.of(2001, 2, 20);
    when(bank.fetchStatement(day)).thenThrow(new BankUnavailableException("bank timed out", null));

    RunSummary failed = service.run(day, Trigger.SCHEDULED, null);

    assertThat(failed.status()).isEqualTo(Status.FAILED);
    assertThat(failed.error()).contains("bank timed out");
    assertThat(failed.ledgerOk()).isTrue();
    assertThat(sentMails()).singleElement()
        .satisfies(m -> assertThat(m.getSubject()).isEqualTo("[Wallet] Reconciliation 2001-02-20: run FAILED"));

    // A failed day is retried by the next automatic trigger (GitHub cron after the in-app schedule).
    org.mockito.Mockito.reset(bank);
    when(bank.fetchStatement(day)).thenReturn(statement(day, correctClosing(day)));
    RunSummary retried = service.run(day, Trigger.EXTERNAL, null);
    assertThat(retried.id()).isNotEqualTo(failed.id());
    assertThat(retried.status()).isEqualTo(Status.CLEAN);
    assertThat(runs.run(failed.id()).orElseThrow().superseded()).isTrue();
  }

  @Test
  void manualRerunSupersedesAndAutomaticRunsDoNotRepeatADay() {
    LocalDate day = LocalDate.of(2001, 3, 1);
    when(bank.fetchStatement(day)).thenAnswer(i -> statement(day, correctClosing(day)));

    RunSummary first = service.run(day, Trigger.SCHEDULED, null);
    RunSummary again = service.run(day, Trigger.EXTERNAL, null);
    assertThat(again.id()).isEqualTo(first.id());
    assertThat(runsFor(day)).isEqualTo(1);

    RunSummary manual = service.run(day, Trigger.MANUAL, null);
    assertThat(manual.id()).isNotEqualTo(first.id());
    assertThat(manual.superseded()).isFalse();
    assertThat(runs.run(first.id()).orElseThrow().superseded()).isTrue();
    assertThat(runs.activeRun(day).orElseThrow().id()).isEqualTo(manual.id());
    assertThat(runsFor(day)).isEqualTo(2);
  }

  @Test
  void aRunStartedBeforeTheDayEndedIsRedoneByTheScheduledRun() {
    // Admin "Run now" for an unfinished day (today) only sees part of it; the nightly run must not keep that result.
    LocalDate today = LocalDate.now(java.time.ZoneOffset.UTC);
    jdbc.sql("UPDATE wallet.reconciliation_runs SET superseded = true WHERE business_date = :d AND NOT superseded")
        .param("d", today).update(); // other tests may have run today already
    when(bank.fetchStatement(today)).thenAnswer(i -> statement(today, correctClosing(today)));

    RunSummary partial = service.run(today, Trigger.MANUAL, null);
    RunSummary nightly = service.run(today, Trigger.SCHEDULED, null);

    assertThat(nightly.id()).isNotEqualTo(partial.id());
    assertThat(runs.run(partial.id()).orElseThrow().superseded()).isTrue();
  }

  @Test
  void concurrentTriggersThroughTheLockProduceOneRun() throws Exception {
    LocalDate day = LocalDate.of(2001, 3, 10);
    when(bank.fetchStatement(day)).thenAnswer(i -> {
      Thread.sleep(300);
      return statement(day, correctClosing(day));
    });

    List<Object> results = race(() -> job.runNow(day, Trigger.EXTERNAL, null), 2);

    assertThat(runsFor(day)).isEqualTo(1);
    UUID runId = runs.activeRun(day).orElseThrow().id();
    for (Object r : results) {
      if (r instanceof RunSummary s) {
        assertThat(s.id()).isEqualTo(runId);
      } else {
        assertThat(r).isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.slug()).isEqualTo("reconciliation-running"));
      }
    }
  }

  @Test
  void concurrentRunsWithoutTheLockStillProduceOneRun() throws Exception {
    LocalDate day = LocalDate.of(2001, 3, 11);
    when(bank.fetchStatement(any())).thenAnswer(i -> statement(day, correctClosing(day)));

    List<Object> results = race(() -> service.run(day, Trigger.SCHEDULED, null), 4);

    assertThat(runsFor(day)).isEqualTo(1);
    UUID runId = runs.activeRun(day).orElseThrow().id();
    assertThat(results).allSatisfy(r -> assertThat(((RunSummary) r).id()).isEqualTo(runId));
  }

  @Test
  void ledgerStaysBalancedAfterTestDeposits() {
    assertThat(integrity.check().ok()).isTrue();
  }

  // ------------------------------------------------------------------ helpers

  private List<Object> race(Callable<Object> task, int threads) throws Exception {
    var start = new CountDownLatch(1);
    try (var pool = Executors.newFixedThreadPool(threads)) {
      List<Future<Object>> futures = new ArrayList<>();
      for (int i = 0; i < threads; i++) {
        futures.add(pool.submit(() -> {
          start.await();
          try {
            return task.call();
          } catch (ApiException e) {
            return e;
          }
        }));
      }
      start.countDown();
      List<Object> results = Collections.synchronizedList(new ArrayList<>());
      for (var f : futures) {
        results.add(f.get());
      }
      return results;
    }
  }

  private static Item only(List<Item> items, Kind kind) {
    return items.stream().filter(i -> i.kind() == kind).reduce((a, b) -> {
      throw new AssertionError("more than one " + kind);
    }).orElseThrow(() -> new AssertionError("no " + kind + " in " + items));
  }

  private int auditCount(String type, UUID runId) {
    return jdbc.sql("SELECT count(*) FROM wallet.audit_events WHERE type = :t AND details->>'runId' = :id")
        .param("t", type).param("id", runId.toString()).query(Integer.class).single();
  }
}
