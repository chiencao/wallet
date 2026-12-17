// nexxo-fp: abf35b89
package com.walletdemo.reconciliation;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;

import com.walletdemo.bankintegration.BankStatementClient;
import com.walletdemo.bankintegration.BankStatementClient.BankStatement;
import com.walletdemo.bankintegration.BankStatementClient.Entry;
import com.walletdemo.ledger.LedgerQueries;
import com.walletdemo.support.IntegrationTest;
import com.walletdemo.support.TestData;
import com.walletdemo.support.TestData.TestUser;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Shared setup for reconciliation and admin tests: the bank statement client and the mail sender are Mockito fakes
 * controlled per test (one Spring context for all subclasses). The database is shared with other tests, so each test
 * uses its own business date (far in the past) and its own references; past-dated deposits are inserted with
 * balanced postings so ledger integrity stays intact.
 */
@IntegrationTest
public abstract class ReconciliationTestBase {

  @MockitoBean protected BankStatementClient bank;
  @MockitoBean protected JavaMailSender mail;

  @Autowired protected JdbcClient jdbc;
  @Autowired protected TransactionTemplate tx;
  @Autowired protected LedgerQueries ledger;
  @Autowired protected TestData data;

  /** Inserts a BANK_DEPOSIT dated at noon of {@code day} (as if the webhook had posted it that day). */
  protected UUID pastDeposit(TestUser user, String reference, long amountMinor, LocalDate day) {
    return tx.execute(s -> {
      UUID settlement = ledger.bankSettlement().id();
      UUID wallet = user.wallet().id();
      var balances = new java.util.HashMap<UUID, Long>();
      jdbc.sql("SELECT id, balance_minor FROM wallet.accounts WHERE id IN (:ids) ORDER BY id FOR UPDATE")
          .param("ids", List.of(settlement, wallet))
          .query((rs, n) -> balances.put(rs.getObject("id", UUID.class), rs.getLong("balance_minor")))
          .list();
      long settlementAfter = balances.get(settlement) - amountMinor;
      long walletAfter = balances.get(wallet) + amountMinor;
      UUID id = UUID.randomUUID();
      OffsetDateTime at = day.atTime(12, 0).atOffset(ZoneOffset.UTC);
      jdbc.sql("""
              INSERT INTO wallet.journal_entries (id, type, external_ref, memo, created_at)
              VALUES (:id, 'BANK_DEPOSIT', :ref, 'Bank top-up', :at)""")
          .param("id", id).param("ref", reference).param("at", at).update();
      insertPosting(id, settlement, -amountMinor, settlementAfter, at);
      insertPosting(id, wallet, amountMinor, walletAfter, at);
      return id;
    });
  }

  private void insertPosting(UUID entry, UUID account, long amount, long after, OffsetDateTime at) {
    jdbc.sql("""
            INSERT INTO wallet.postings (journal_entry_id, account_id, amount_minor, balance_after_minor, created_at)
            VALUES (:e, :a, :amt, :after, :at)""")
        .param("e", entry).param("a", account).param("amt", amount).param("after", after).param("at", at).update();
    jdbc.sql("UPDATE wallet.accounts SET balance_minor = :b, version = version + 1 WHERE id = :id")
        .param("b", after).param("id", account).update();
  }

  /**
   * What a correct bank would show as closing balance for {@code day}: every deposit it booked up to that day, i.e.
   * −BANK_SETTLEMENT postings before day+1, plus deposits an admin posted later from an earlier day's statement
   * (other tests in this shared database do that for old dates).
   */
  protected long correctClosing(LocalDate day) {
    var endOfDay = day.plusDays(1).atStartOfDay().atOffset(ZoneOffset.UTC);
    long sum = jdbc.sql("""
            SELECT coalesce(sum(p.amount_minor), 0) FROM wallet.postings p
            JOIN wallet.accounts a ON a.id = p.account_id
            WHERE a.code = 'BANK_SETTLEMENT_USD' AND p.created_at < :to""")
        .param("to", endOfDay)
        .query(Long.class).single();
    long postedLaterByAdmin = jdbc.sql("""
            SELECT coalesce(sum(p.amount_minor), 0) FROM wallet.journal_entries j
            JOIN wallet.postings p ON p.journal_entry_id = j.id
            JOIN wallet.accounts a ON a.id = p.account_id AND a.code = 'BANK_SETTLEMENT_USD'
            WHERE j.created_at >= :to AND j.external_ref IN (
              SELECT i.bank_reference FROM wallet.reconciliation_items i
              JOIN wallet.reconciliation_runs r ON r.id = i.run_id
              WHERE i.kind = 'MISSING_IN_WALLET' AND r.business_date <= :d)""")
        .param("to", endOfDay).param("d", day)
        .query(Long.class).single();
    return -(sum + postedLaterByAdmin);
  }

  protected static Entry bankEntry(String reference, TestUser user, long amountMinor, LocalDate day) {
    return new Entry(reference, user.wallet().vaNumber(), amountMinor, day.atTime(11, 0).toInstant(ZoneOffset.UTC));
  }

  protected static BankStatement statement(LocalDate day, long closingMinor, Entry... entries) {
    return new BankStatement(day, 0, closingMinor, List.of(entries));
  }

  protected static String ref(String prefix) {
    return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
  }

  protected int runsFor(LocalDate day) {
    return jdbc.sql("SELECT count(*) FROM wallet.reconciliation_runs WHERE business_date = :d")
        .param("d", day).query(Integer.class).single();
  }

  protected List<SimpleMailMessage> sentMails() {
    ArgumentCaptor<SimpleMailMessage> captor = ArgumentCaptor.forClass(SimpleMailMessage.class);
    verify(mail, atLeastOnce()).send(captor.capture());
    return captor.getAllValues();
  }

  protected void verifyNoMail() {
    org.mockito.Mockito.verify(mail, org.mockito.Mockito.never()).send(any(SimpleMailMessage.class));
  }

  protected static Instant noon(LocalDate day) {
    return day.atTime(12, 0).toInstant(ZoneOffset.UTC);
  }
}
