// nexxo-fp: 29ec538a
package com.walletdemo.ledger;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The posting engine: the only code that writes journal entries, postings and balances.
 *
 * <p>Guarantees (docs/design.md §4): every entry has ≥ 2 legs that sum to 0 (also enforced by a deferred DB trigger);
 * accounts are locked {@code FOR UPDATE} in ascending id order (no deadlocks); user wallets never go below 0 (also a DB
 * CHECK); postings and balance updates commit together; retries are idempotent on idempotency key, bank reference or
 * payment intent. Other modules call only {@link #post}.
 */
@Service
public class LedgerService {

  private final JdbcClient jdbc;
  private final TransactionTemplate tx;

  public LedgerService(JdbcClient jdbc, PlatformTransactionManager transactionManager) {
    this.jdbc = jdbc;
    this.tx = new TransactionTemplate(transactionManager);
  }

  /**
   * Posts the entry, or returns the existing one (with {@code replayed = true}) when the command was already posted.
   *
   * @throws com.walletdemo.shared.web.ApiException insufficient-funds (422) or idempotency-key-reused (422)
   * @throws IllegalArgumentException when the legs are not a valid double entry
   */
  public PostedEntry post(JournalCommand command) {
    validate(command);
    try {
      return tx.execute(status -> findExisting(command).orElseGet(() -> insert(command)));
    } catch (DuplicateKeyException race) {
      // A concurrent request with the same anchor committed first: return its result.
      return tx.execute(status -> findExisting(command)).orElseThrow(() -> race);
    }
  }

  static void validate(JournalCommand c) {
    if (c.type() == null) {
      throw new IllegalArgumentException("journal type is required");
    }
    if (c.legs() == null || c.legs().size() < 2) {
      throw new IllegalArgumentException("a journal entry needs at least 2 legs");
    }
    long sum = 0;
    var accounts = new HashSet<UUID>();
    for (Leg leg : c.legs()) {
      if (leg.amountMinor() == 0) {
        throw new IllegalArgumentException("a leg amount cannot be 0");
      }
      if (!accounts.add(leg.accountId())) {
        throw new IllegalArgumentException("an account can appear only once per entry");
      }
      sum = Math.addExact(sum, leg.amountMinor());
    }
    if (sum != 0) {
      throw new IllegalArgumentException("legs must sum to 0 (got " + sum + ")");
    }
    if ((c.idempotencyKey() == null) != (c.requestHash() == null)) {
      throw new IllegalArgumentException("idempotencyKey and requestHash go together");
    }
    if (c.idempotencyKey() != null && c.initiatedBy() == null) {
      throw new IllegalArgumentException("an idempotency key is scoped to the initiating user");
    }
    if (c.memo() != null && c.memo().length() > 140) {
      throw new IllegalArgumentException("memo is limited to 140 characters");
    }
  }

  private Optional<PostedEntry> findExisting(JournalCommand c) {
    Optional<UUID> id = Optional.empty();
    if (c.idempotencyKey() != null) {
      var row = jdbc.sql("""
              SELECT id, request_hash FROM wallet.journal_entries
              WHERE initiated_by = :by AND idempotency_key = :key""")
          .param("by", c.initiatedBy()).param("key", c.idempotencyKey())
          .query((rs, n) -> new Object[] {rs.getObject("id", UUID.class), rs.getString("request_hash")})
          .optional();
      if (row.isPresent()) {
        if (!row.get()[1].equals(c.requestHash())) {
          throw LedgerErrors.idempotencyKeyReused();
        }
        id = Optional.of((UUID) row.get()[0]);
      }
    } else if (c.externalRef() != null) {
      id = jdbc.sql("SELECT id FROM wallet.journal_entries WHERE external_ref = :ref")
          .param("ref", c.externalRef()).query(UUID.class).optional();
    } else if (c.paymentIntentId() != null) {
      id = jdbc.sql("SELECT id FROM wallet.journal_entries WHERE payment_intent_id = :pi")
          .param("pi", c.paymentIntentId()).query(UUID.class).optional();
    }
    return id.map(this::load).map(PostedEntry::asReplay);
  }

  private PostedEntry insert(JournalCommand c) {
    List<UUID> ids = c.legs().stream().map(Leg::accountId).sorted().toList();
    Map<UUID, Account> locked = new HashMap<>();
    jdbc.sql("""
            SELECT id, user_id, type, va_number, currency, balance_minor FROM wallet.accounts
            WHERE id IN (:ids) ORDER BY id FOR UPDATE""")
        .param("ids", ids)
        .query(LedgerQueries.ACCOUNT_MAPPER)
        .list()
        .forEach(a -> locked.put(a.id(), a));
    if (locked.size() != ids.size()) {
      throw new IllegalArgumentException("unknown account in journal entry");
    }
    // Re-check the idempotency anchor now that we hold the locks: a concurrent request with the same key may have
    // committed while we waited. Without this, the retry would see the reduced balance and wrongly fail with
    // insufficient-funds instead of replaying the first result (found by the independent review).
    Optional<PostedEntry> committedMeanwhile = findExisting(c);
    if (committedMeanwhile.isPresent()) {
      return committedMeanwhile.get();
    }

    Map<UUID, Long> newBalances = new HashMap<>();
    for (Leg leg : c.legs()) {
      Account account = locked.get(leg.accountId());
      long next = Math.addExact(account.balanceMinor(), leg.amountMinor());
      if (account.isUserWallet() && next < 0) {
        throw LedgerErrors.insufficientFunds();
      }
      newBalances.put(account.id(), next);
    }

    UUID entryId = UUID.randomUUID();
    Instant now = Instant.now();
    jdbc.sql("""
            INSERT INTO wallet.journal_entries
              (id, type, initiated_by, idempotency_key, request_hash, external_ref, payment_intent_id, memo, created_at)
            VALUES (:id, :type, :by, :key, :hash, :ref, :pi, :memo, :at)""")
        .param("id", entryId).param("type", c.type().name()).param("by", c.initiatedBy())
        .param("key", c.idempotencyKey()).param("hash", c.requestHash()).param("ref", c.externalRef())
        .param("pi", c.paymentIntentId()).param("memo", c.memo()).param("at", Timestamp.from(now))
        .update();

    var lines = new ArrayList<PostedEntry.Line>();
    for (Leg leg : c.legs()) {
      long after = newBalances.get(leg.accountId());
      jdbc.sql("""
              INSERT INTO wallet.postings (journal_entry_id, account_id, amount_minor, balance_after_minor, created_at)
              VALUES (:entry, :account, :amount, :after, :at)""")
          .param("entry", entryId).param("account", leg.accountId()).param("amount", leg.amountMinor())
          .param("after", after).param("at", Timestamp.from(now))
          .update();
      jdbc.sql("UPDATE wallet.accounts SET balance_minor = :b, version = version + 1 WHERE id = :id")
          .param("b", after).param("id", leg.accountId())
          .update();
      lines.add(new PostedEntry.Line(leg.accountId(), leg.amountMinor(), after));
    }
    return new PostedEntry(entryId, c.type(), c.memo(), now, List.copyOf(lines), false);
  }

  private PostedEntry load(UUID entryId) {
    return LedgerQueries.loadEntry(jdbc, entryId)
        .orElseThrow(() -> new IllegalStateException("journal entry vanished: " + entryId));
  }
}
