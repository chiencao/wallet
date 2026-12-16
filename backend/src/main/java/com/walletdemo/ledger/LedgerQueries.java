// nexxo-fp: 40192497
package com.walletdemo.ledger;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Read side of the ledger: accounts, balances, entries. Safe for any module inside the wallet to use. */
@Component
public class LedgerQueries {

  static final RowMapper<Account> ACCOUNT_MAPPER = (rs, n) -> new Account(
      rs.getObject("id", UUID.class),
      rs.getObject("user_id", UUID.class),
      rs.getString("type"),
      rs.getString("va_number"),
      rs.getString("currency"),
      rs.getLong("balance_minor"));

  private static final String ACCOUNT_COLUMNS = "id, user_id, type, va_number, currency, balance_minor";

  private final JdbcClient jdbc;

  public LedgerQueries(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public Optional<Account> walletOfUser(UUID userId) {
    return jdbc.sql("SELECT " + ACCOUNT_COLUMNS + " FROM wallet.accounts WHERE user_id = :u AND type = 'USER_WALLET'")
        .param("u", userId).query(ACCOUNT_MAPPER).optional();
  }

  public Optional<Account> walletByVaNumber(String vaNumber) {
    return jdbc.sql("SELECT " + ACCOUNT_COLUMNS + " FROM wallet.accounts WHERE va_number = :va")
        .param("va", vaNumber).query(ACCOUNT_MAPPER).optional();
  }

  public Optional<Account> account(UUID accountId) {
    return jdbc.sql("SELECT " + ACCOUNT_COLUMNS + " FROM wallet.accounts WHERE id = :id")
        .param("id", accountId).query(ACCOUNT_MAPPER).optional();
  }

  public Account bankSettlement() {
    return jdbc.sql("SELECT " + ACCOUNT_COLUMNS + " FROM wallet.accounts WHERE code = 'BANK_SETTLEMENT_USD'")
        .query(ACCOUNT_MAPPER).single();
  }

  public Optional<PostedEntry> entry(UUID entryId) {
    return loadEntry(jdbc, entryId);
  }

  static Optional<PostedEntry> loadEntry(JdbcClient jdbc, UUID entryId) {
    record Head(UUID id, JournalType type, String memo, java.time.Instant createdAt) {}
    Optional<Head> head = jdbc.sql("SELECT id, type, memo, created_at FROM wallet.journal_entries WHERE id = :id")
        .param("id", entryId)
        .query((rs, n) -> new Head(rs.getObject("id", UUID.class), JournalType.valueOf(rs.getString("type")),
            rs.getString("memo"), rs.getTimestamp("created_at").toInstant()))
        .optional();
    return head.map(h -> {
      List<PostedEntry.Line> lines = jdbc.sql("""
              SELECT account_id, amount_minor, balance_after_minor FROM wallet.postings
              WHERE journal_entry_id = :id ORDER BY id""")
          .param("id", entryId)
          .query((rs, n) -> new PostedEntry.Line(rs.getObject("account_id", UUID.class), rs.getLong("amount_minor"),
              rs.getLong("balance_after_minor")))
          .list();
      return new PostedEntry(h.id(), h.type(), h.memo(), h.createdAt(), lines, false);
    });
  }
}
