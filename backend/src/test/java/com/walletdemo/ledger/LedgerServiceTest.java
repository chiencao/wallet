// nexxo-fp: 04d94562
package com.walletdemo.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.walletdemo.shared.web.ApiException;
import com.walletdemo.support.IntegrationTest;
import com.walletdemo.support.TestData;
import com.walletdemo.support.TestData.TestUser;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;

@IntegrationTest
class LedgerServiceTest {

  @Autowired LedgerService ledger;
  @Autowired LedgerIntegrity integrity;
  @Autowired TestData data;
  @Autowired JdbcClient jdbc;

  @Test
  void transferMovesMoneyAndRecordsBalancedPostings() {
    TestUser alice = data.user();
    TestUser bob = data.user();
    data.fund(alice, 10_000);

    PostedEntry entry = ledger.post(JournalCommand.transfer(alice.id(), UUID.randomUUID(), "h1", "lunch",
        alice.wallet().id(), bob.wallet().id(), 2_550));

    assertThat(entry.replayed()).isFalse();
    assertThat(entry.lines()).extracting(PostedEntry.Line::amountMinor).containsExactly(-2_550L, 2_550L);
    assertThat(entry.lineFor(alice.wallet().id()).balanceAfterMinor()).isEqualTo(7_450);
    assertThat(data.balance(alice)).isEqualTo(7_450);
    assertThat(data.balance(bob)).isEqualTo(2_550);
    assertThat(integrity.check().ok()).isTrue();
  }

  @Test
  void rejectsInvalidDoubleEntries() {
    TestUser a = data.user();
    TestUser b = data.user();
    assertThatThrownBy(() -> ledger.post(new JournalCommand(JournalType.ADJUSTMENT, null, null, null, null, null,
        null, List.of(Leg.credit(a.wallet().id(), 100), Leg.credit(b.wallet().id(), 100)))))
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("sum to 0");
    assertThatThrownBy(() -> ledger.post(new JournalCommand(JournalType.ADJUSTMENT, null, null, null, null, null,
        null, List.of(Leg.credit(a.wallet().id(), 100)))))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void insufficientFundsMovesNothing() {
    TestUser alice = data.user();
    TestUser bob = data.user();
    data.fund(alice, 1_000);

    assertThatThrownBy(() -> ledger.post(JournalCommand.transfer(alice.id(), UUID.randomUUID(), "h", null,
        alice.wallet().id(), bob.wallet().id(), 1_001)))
        .isInstanceOf(ApiException.class).hasMessageContaining("too low");
    assertThat(data.balance(alice)).isEqualTo(1_000);
    assertThat(data.balance(bob)).isZero();
  }

  @Test
  void sameIdempotencyKeyReplaysAndDifferentBodyIsRejected() {
    TestUser alice = data.user();
    TestUser bob = data.user();
    data.fund(alice, 10_000);
    UUID key = UUID.randomUUID();

    PostedEntry first = ledger.post(JournalCommand.transfer(alice.id(), key, "hash-A", null,
        alice.wallet().id(), bob.wallet().id(), 1_000));
    PostedEntry again = ledger.post(JournalCommand.transfer(alice.id(), key, "hash-A", null,
        alice.wallet().id(), bob.wallet().id(), 1_000));

    assertThat(again.replayed()).isTrue();
    assertThat(again.id()).isEqualTo(first.id());
    assertThat(data.balance(alice)).isEqualTo(9_000);
    assertThatThrownBy(() -> ledger.post(JournalCommand.transfer(alice.id(), key, "hash-B", null,
        alice.wallet().id(), bob.wallet().id(), 5_000)))
        .isInstanceOf(ApiException.class).hasMessageContaining("different request");
  }

  @Test
  void bankReferenceIsCreditedOnlyOnce() {
    TestUser alice = data.user();
    UUID settlement = jdbc.sql("SELECT id FROM wallet.accounts WHERE code='BANK_SETTLEMENT_USD'")
        .query(UUID.class).single();
    String ref = "BNK-T-" + UUID.randomUUID();

    ledger.post(JournalCommand.bankDeposit(ref, settlement, alice.wallet().id(), 5_000, null, "top-up"));
    PostedEntry duplicate = ledger.post(
        JournalCommand.bankDeposit(ref, settlement, alice.wallet().id(), 5_000, null, "top-up"));

    assertThat(duplicate.replayed()).isTrue();
    assertThat(data.balance(alice)).isEqualTo(5_000);
  }

  @Test
  void concurrentRetriesWithOneKeyMoveMoneyOnce() throws Exception {
    TestUser alice = data.user();
    TestUser bob = data.user();
    data.fund(alice, 10_000);
    UUID key = UUID.randomUUID();

    List<PostedEntry> results = runConcurrently(20, () -> ledger.post(JournalCommand.transfer(alice.id(), key,
        "same", null, alice.wallet().id(), bob.wallet().id(), 1_000)));

    assertThat(results).extracting(PostedEntry::id).containsOnly(results.getFirst().id());
    assertThat(results).filteredOn(r -> !r.replayed()).hasSize(1);
    assertThat(data.balance(alice)).isEqualTo(9_000);
    assertThat(data.balance(bob)).isEqualTo(1_000);
  }

  @Test
  void concurrentRetriesOfALargeTransferReplayInsteadOfFailingWithInsufficientFunds() throws Exception {
    TestUser alice = data.user();
    TestUser bob = data.user();
    data.fund(alice, 10_000);
    UUID key = UUID.randomUUID();

    // $80 of $100: once the first commits, the balance ($20) is too low for a SECOND transfer, so a retry that
    // waited on the lock must replay the first result, not fail with insufficient-funds.
    List<PostedEntry> results = runConcurrently(20, () -> ledger.post(JournalCommand.transfer(alice.id(), key,
        "same", null, alice.wallet().id(), bob.wallet().id(), 8_000)));

    assertThat(results).extracting(PostedEntry::id).containsOnly(results.getFirst().id());
    assertThat(data.balance(alice)).isEqualTo(2_000);
  }

  @Test
  void concurrentTransfersNeverOverdrawAndNeverDeadlock() throws Exception {
    TestUser alice = data.user();
    TestUser bob = data.user();
    data.fund(alice, 5_000);
    data.fund(bob, 5_000);
    AtomicInteger rejected = new AtomicInteger();

    // 100 transfers of $1.00 in both directions at once: lock ordering prevents deadlocks.
    runConcurrently(100, new Callable<>() {
      final AtomicInteger n = new AtomicInteger();

      @Override
      public Object call() {
        boolean aliceToBob = n.incrementAndGet() % 2 == 0;
        TestUser from = aliceToBob ? alice : bob;
        TestUser to = aliceToBob ? bob : alice;
        try {
          return ledger.post(JournalCommand.transfer(from.id(), UUID.randomUUID(), "h", null,
              from.wallet().id(), to.wallet().id(), 100));
        } catch (ApiException e) {
          rejected.incrementAndGet();
          return null;
        }
      }
    });

    assertThat(data.balance(alice) + data.balance(bob)).isEqualTo(10_000);
    assertThat(data.balance(alice)).isNotNegative();
    assertThat(integrity.check().ok()).isTrue();

    // Drain: 60 concurrent $1.00 transfers from a $50.00 wallet → exactly 50 succeed.
    TestUser poor = data.user();
    data.fund(poor, 5_000);
    rejected.set(0);
    runConcurrently(60, () -> {
      try {
        return ledger.post(JournalCommand.transfer(poor.id(), UUID.randomUUID(), "h", null,
            poor.wallet().id(), bob.wallet().id(), 100));
      } catch (ApiException e) {
        rejected.incrementAndGet();
        return null;
      }
    });
    assertThat(data.balance(poor)).isZero();
    assertThat(rejected.get()).isEqualTo(10);
  }

  @Test
  void databaseRejectsUnbalancedEntriesAndChangesToHistory() {
    TestUser alice = data.user();
    data.fund(alice, 1_000);
    UUID entry = UUID.randomUUID();

    // Bypassing the service: the deferred trigger still refuses an unbalanced entry at commit.
    assertThatThrownBy(() -> jdbc.sql("""
        WITH j AS (INSERT INTO wallet.journal_entries (id, type) VALUES (:id, 'ADJUSTMENT') RETURNING id)
        INSERT INTO wallet.postings (journal_entry_id, account_id, amount_minor, balance_after_minor)
        SELECT id, :acc, 500, 1500 FROM j""").param("id", entry).param("acc", alice.wallet().id()).update())
        .isInstanceOf(DataAccessException.class).hasMessageContaining("not balanced");

    assertThatThrownBy(() -> jdbc.sql("UPDATE wallet.postings SET amount_minor = 1 WHERE account_id = :acc")
        .param("acc", alice.wallet().id()).update())
        .isInstanceOf(DataAccessException.class).hasMessageContaining("append-only");
    assertThatThrownBy(() -> jdbc.sql("DELETE FROM wallet.journal_entries WHERE memo = 'test funding'").update())
        .isInstanceOf(DataAccessException.class).hasMessageContaining("append-only");
    assertThatThrownBy(() -> jdbc.sql("UPDATE wallet.accounts SET balance_minor = -1 WHERE id = :acc")
        .param("acc", alice.wallet().id()).update())
        .isInstanceOf(DataAccessException.class);
  }

  @Test
  void seededLedgerIsConsistent() {
    assertThat(integrity.check().ok()).isTrue();
  }

  private static <T> List<T> runConcurrently(int count, Callable<T> task) throws Exception {
    try (var pool = Executors.newFixedThreadPool(16)) {
      List<Future<T>> futures = new ArrayList<>();
      for (int i = 0; i < count; i++) {
        futures.add(pool.submit(task));
      }
      List<T> results = new ArrayList<>();
      for (Future<T> f : futures) {
        results.add(f.get());
      }
      return results;
    }
  }
}
