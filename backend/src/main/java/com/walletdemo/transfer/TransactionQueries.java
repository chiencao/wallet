// nexxo-fp: 6814f87d
package com.walletdemo.transfer;

import com.walletdemo.shared.web.ApiException;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Read side of a user's history: one item per posting on the user's wallet, newest first, keyset-paginated on
 * {@code (postings.created_at, postings.id)} (index {@code postings_account_history}). Item id = journal entry id.
 */
@Component
public class TransactionQueries {

  public static final int DEFAULT_LIMIT = 20;
  public static final int MAX_LIMIT = 100;

  /** One line of history from the wallet owner's point of view. {@code amountMinor} is always positive. */
  public record Item(UUID id, String type, String direction, long amountMinor, String counterparty, String memo,
      long balanceAfterMinor, Instant createdAt) {}

  public record Page(List<Item> items, String nextCursor) {}

  /**
   * A ledger line of the entry. {@code balanceAfterMinor} is shown only for the caller's own wallet: other users'
   * balances are private (null → omitted from JSON).
   */
  public record PostingView(String accountLabel, long amountMinor, Long balanceAfterMinor) {}

  public record Detail(UUID id, String type, String direction, long amountMinor, String counterparty, String memo,
      long balanceAfterMinor, Instant createdAt, List<PostingView> postings) {

    static Detail of(Item item, List<PostingView> postings) {
      return new Detail(item.id(), item.type(), item.direction(), item.amountMinor(), item.counterparty(),
          item.memo(), item.balanceAfterMinor(), item.createdAt(), postings);
    }
  }

  private record Row(Item item, long postingId) {}

  /** Counterparty: other user for TRANSFER, merchant for a PAYMENT the user made, payer for a PAYMENT received. */
  private static final String ITEM_SELECT = """
      SELECT p.id AS posting_id, p.amount_minor, p.balance_after_minor, p.created_at,
             j.id AS entry_id, j.type, j.memo,
             CASE j.type
               WHEN 'BANK_DEPOSIT' THEN 'Bank top-up'
               WHEN 'TRANSFER' THEN other.display_name
               WHEN 'PAYMENT' THEN CASE WHEN p.amount_minor < 0 THEN m.name ELSE other.display_name END
               ELSE 'Adjustment'
             END AS counterparty
      FROM wallet.postings p
      JOIN wallet.journal_entries j ON j.id = p.journal_entry_id
      LEFT JOIN LATERAL (
        SELECT u.display_name FROM wallet.postings op
        JOIN wallet.accounts a ON a.id = op.account_id
        LEFT JOIN wallet.users u ON u.id = a.user_id
        WHERE op.journal_entry_id = j.id AND op.account_id <> p.account_id
        ORDER BY op.id LIMIT 1) other ON true
      LEFT JOIN wallet.payment_intents pi ON pi.id = j.payment_intent_id
      LEFT JOIN wallet.merchants m ON m.id = pi.merchant_id
      """;

  private final JdbcClient jdbc;

  public TransactionQueries(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public Page history(UUID walletId, String cursor, int limit) {
    Cursor after = cursor == null || cursor.isBlank() ? null : Cursor.decode(cursor);
    String sql = ITEM_SELECT + "WHERE p.account_id = :account "
        + (after == null ? "" : "AND (p.created_at, p.id) < (:ts, :pid) ")
        + "ORDER BY p.created_at DESC, p.id DESC LIMIT :n";
    var spec = jdbc.sql(sql).param("account", walletId).param("n", limit + 1);
    if (after != null) {
      spec = spec.param("ts", Timestamp.from(after.createdAt())).param("pid", after.postingId());
    }
    List<Row> rows = spec.query(TransactionQueries::row).list();
    String next = null;
    if (rows.size() > limit) {
      rows = rows.subList(0, limit);
      Row last = rows.getLast();
      next = new Cursor(last.item().createdAt(), last.postingId()).encode();
    }
    return new Page(rows.stream().map(Row::item).toList(), next);
  }

  /** The entry as seen by the owner of {@code walletId}, or empty when that wallet is not a party to it. */
  public Optional<Detail> detail(UUID entryId, UUID walletId) {
    Optional<Item> item = jdbc.sql(ITEM_SELECT + "WHERE p.account_id = :account AND p.journal_entry_id = :entry")
        .param("account", walletId).param("entry", entryId)
        .query((rs, n) -> row(rs, n).item())
        .optional();
    return item.map(i -> Detail.of(i, postings(i, walletId)));
  }

  private List<PostingView> postings(Item item, UUID walletId) {
    return jdbc.sql("""
            SELECT p.account_id, p.amount_minor, p.balance_after_minor, a.type, u.display_name
            FROM wallet.postings p
            JOIN wallet.accounts a ON a.id = p.account_id
            LEFT JOIN wallet.users u ON u.id = a.user_id
            WHERE p.journal_entry_id = :entry ORDER BY p.id""")
        .param("entry", item.id())
        .query((rs, n) -> {
          boolean mine = walletId.equals(rs.getObject("account_id", UUID.class));
          String label;
          if (mine) {
            label = "Your wallet";
          } else if ("BANK_SETTLEMENT".equals(rs.getString("type"))) {
            label = "Bank settlement";
          } else if ("PAYMENT".equals(item.type()) && item.direction().equals("OUT")) {
            label = item.counterparty(); // the merchant, not the seller's personal name
          } else {
            label = rs.getString("display_name");
          }
          return new PostingView(label, rs.getLong("amount_minor"), mine ? rs.getLong("balance_after_minor") : null);
        })
        .list();
  }

  private static Row row(ResultSet rs, int n) throws SQLException {
    long amount = rs.getLong("amount_minor");
    Item item = new Item(rs.getObject("entry_id", UUID.class), rs.getString("type"), amount < 0 ? "OUT" : "IN",
        Math.abs(amount), rs.getString("counterparty"), rs.getString("memo"), rs.getLong("balance_after_minor"),
        rs.getTimestamp("created_at").toInstant());
    return new Row(item, rs.getLong("posting_id"));
  }

  /** Opaque to clients: base64url of "epochMicros:postingId". Postgres timestamps have microsecond precision. */
  record Cursor(Instant createdAt, long postingId) {

    String encode() {
      long micros = ChronoUnit.MICROS.between(Instant.EPOCH, createdAt);
      return Base64.getUrlEncoder().withoutPadding()
          .encodeToString((micros + ":" + postingId).getBytes(StandardCharsets.US_ASCII));
    }

    static Cursor decode(String value) {
      try {
        String raw = new String(Base64.getUrlDecoder().decode(value), StandardCharsets.US_ASCII);
        String[] parts = raw.split(":");
        if (parts.length != 2) {
          throw new IllegalArgumentException();
        }
        long micros = Long.parseLong(parts[0]);
        return new Cursor(Instant.EPOCH.plus(micros, ChronoUnit.MICROS), Long.parseLong(parts[1]));
      } catch (IllegalArgumentException | ArithmeticException e) {
        throw ApiException.badRequest("invalid-cursor", "The cursor is not valid.");
      }
    }
  }
}
