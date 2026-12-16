// nexxo-fp: bc28301c
package com.walletdemo.ledger;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Internal ledger checks, used by reconciliation and tests: every entry balances, every cached balance equals the sum
 * of its postings, and all balances sum to 0.
 */
@Component
public class LedgerIntegrity {

  public record Report(List<UUID> unbalancedEntries, List<BalanceMismatch> balanceMismatches, long totalOfAllBalances) {
    public boolean ok() {
      return unbalancedEntries.isEmpty() && balanceMismatches.isEmpty() && totalOfAllBalances == 0;
    }
  }

  public record BalanceMismatch(UUID accountId, long storedMinor, long postingsSumMinor) {}

  private final JdbcClient jdbc;

  public LedgerIntegrity(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ) // one consistent snapshot
  public Report check() {
    List<UUID> unbalanced = jdbc.sql("""
            SELECT j.id FROM wallet.journal_entries j
            LEFT JOIN wallet.postings p ON p.journal_entry_id = j.id
            GROUP BY j.id HAVING coalesce(sum(p.amount_minor), 0) <> 0 OR count(p.id) < 2""")
        .query(UUID.class).list();
    List<BalanceMismatch> mismatches = jdbc.sql("""
            SELECT a.id, a.balance_minor, coalesce(sum(p.amount_minor), 0) AS computed
            FROM wallet.accounts a LEFT JOIN wallet.postings p ON p.account_id = a.id
            GROUP BY a.id, a.balance_minor HAVING a.balance_minor <> coalesce(sum(p.amount_minor), 0)""")
        .query((rs, n) -> new BalanceMismatch(rs.getObject("id", UUID.class), rs.getLong("balance_minor"),
            rs.getLong("computed")))
        .list();
    long total = jdbc.sql("SELECT coalesce(sum(balance_minor), 0) FROM wallet.accounts").query(Long.class).single();
    return new Report(unbalanced, mismatches, total);
  }
}
