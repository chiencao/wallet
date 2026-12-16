// nexxo-fp: 4b8e4bc9
package com.walletdemo.payment;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL for {@code wallet.payment_intents} (always schema-qualified). */
@Repository
class PaymentIntents {

  private static final String SELECT = """
      SELECT pi.id, pi.merchant_id, m.name AS merchant_name, m.seller_user_id, pi.order_ref, pi.amount_minor,
             pi.currency, pi.status, pi.return_url, pi.idempotency_key, pi.request_hash, pi.customer_user_id,
             pi.journal_entry_id, pi.expires_at, pi.created_at
      FROM wallet.payment_intents pi JOIN wallet.merchants m ON m.id = pi.merchant_id
      """;

  private static final RowMapper<PaymentIntent> MAPPER = (rs, n) -> new PaymentIntent(
      rs.getObject("id", UUID.class),
      rs.getObject("merchant_id", UUID.class),
      rs.getString("merchant_name"),
      rs.getObject("seller_user_id", UUID.class),
      rs.getString("order_ref"),
      rs.getLong("amount_minor"),
      rs.getString("currency"),
      rs.getString("status"),
      rs.getString("return_url"),
      rs.getObject("idempotency_key", UUID.class),
      rs.getString("request_hash"),
      rs.getObject("customer_user_id", UUID.class),
      rs.getObject("journal_entry_id", UUID.class),
      rs.getTimestamp("expires_at").toInstant(),
      rs.getTimestamp("created_at").toInstant());

  private final JdbcClient jdbc;

  PaymentIntents(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  Optional<PaymentIntent> find(UUID id) {
    return jdbc.sql(SELECT + " WHERE pi.id = :id").param("id", id).query(MAPPER).optional();
  }

  /** Locks the intent row until the end of the current transaction: serializes confirms of one intent. */
  Optional<PaymentIntent> findForUpdate(UUID id) {
    return jdbc.sql(SELECT + " WHERE pi.id = :id FOR UPDATE OF pi").param("id", id).query(MAPPER).optional();
  }

  Optional<PaymentIntent> findByIdempotencyKey(UUID merchantId, UUID key) {
    return jdbc.sql(SELECT + " WHERE pi.merchant_id = :m AND pi.idempotency_key = :k")
        .param("m", merchantId).param("k", key).query(MAPPER).optional();
  }

  Optional<String> allowedReturnUrlPrefix(UUID merchantId) {
    return jdbc.sql("SELECT allowed_return_url_prefix FROM wallet.merchants WHERE id = :id")
        .param("id", merchantId).query(String.class).optional();
  }

  /** Inserts the intent; returns false when the (merchant, idempotency key) pair already exists (concurrent retry). */
  boolean insert(UUID id, UUID merchantId, String orderRef, long amountMinor, String returnUrl, UUID key,
      String requestHash, Instant expiresAt, Instant now) {
    return jdbc.sql("""
            INSERT INTO wallet.payment_intents
              (id, merchant_id, order_ref, amount_minor, currency, status, return_url, idempotency_key, request_hash,
               expires_at, created_at, updated_at)
            VALUES (:id, :m, :ref, :amount, 'USD', 'CREATED', :url, :key, :hash, :exp, :now, :now)
            ON CONFLICT (merchant_id, idempotency_key) DO NOTHING""")
        .param("id", id).param("m", merchantId).param("ref", orderRef).param("amount", amountMinor)
        .param("url", returnUrl).param("key", key).param("hash", requestHash)
        .param("exp", Timestamp.from(expiresAt)).param("now", Timestamp.from(now))
        .update() == 1;
  }

  void markSucceeded(UUID id, UUID customerUserId, UUID journalEntryId, Instant now) {
    jdbc.sql("""
            UPDATE wallet.payment_intents
            SET status = 'SUCCEEDED', customer_user_id = :c, journal_entry_id = :e, updated_at = :now
            WHERE id = :id""")
        .param("id", id).param("c", customerUserId).param("e", journalEntryId).param("now", Timestamp.from(now))
        .update();
  }

  /** Lazy expiry: only a still-CREATED intent past its deadline becomes EXPIRED (never a SUCCEEDED one). */
  void expireIfDue(UUID id, Instant now) {
    jdbc.sql("""
            UPDATE wallet.payment_intents SET status = 'EXPIRED', updated_at = :now
            WHERE id = :id AND status = 'CREATED' AND expires_at <= :now""")
        .param("id", id).param("now", Timestamp.from(now))
        .update();
  }
}
