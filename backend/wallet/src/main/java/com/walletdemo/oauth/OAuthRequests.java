// nexxo-fp: afeeb537
package com.walletdemo.oauth;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL for {@code wallet.oauth_requests} and {@code wallet.oauth_access_tokens}. */
@Repository
class OAuthRequests {

  private static final String SELECT = """
      SELECT id, client_id, redirect_uri, scope, state, code_challenge, payment_intent_id, status, user_id,
             code_expires_at, code_used_at, expires_at
      FROM wallet.oauth_requests""";

  private static final RowMapper<OAuthRequest> MAPPER = (rs, n) -> new OAuthRequest(
      rs.getObject("id", UUID.class),
      rs.getString("client_id"),
      rs.getString("redirect_uri"),
      rs.getString("scope"),
      rs.getString("state"),
      rs.getString("code_challenge"),
      rs.getObject("payment_intent_id", UUID.class),
      rs.getString("status"),
      rs.getObject("user_id", UUID.class),
      instant(rs.getTimestamp("code_expires_at")),
      instant(rs.getTimestamp("code_used_at")),
      rs.getTimestamp("expires_at").toInstant());

  private final JdbcClient jdbc;

  OAuthRequests(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Inserts a request; false when one already exists for {@code paymentIntentId} (an idempotent PAR replay). */
  boolean insert(UUID id, String clientId, String redirectUri, String scope, String state, String codeChallenge,
      UUID paymentIntentId, Instant expiresAt, Instant now) {
    return jdbc.sql("""
            INSERT INTO wallet.oauth_requests
              (id, client_id, redirect_uri, scope, state, code_challenge, payment_intent_id, expires_at, created_at)
            VALUES (:id, :c, :r, :s, :st, :cc, :pi, :exp, :now)
            ON CONFLICT (payment_intent_id) DO NOTHING""")
        .param("id", id).param("c", clientId).param("r", redirectUri).param("s", scope).param("st", state)
        .param("cc", codeChallenge).param("pi", paymentIntentId)
        .param("exp", Timestamp.from(expiresAt)).param("now", Timestamp.from(now))
        .update() == 1;
  }

  Optional<OAuthRequest> find(UUID id) {
    return jdbc.sql(SELECT + " WHERE id = :id").param("id", id).query(MAPPER).optional();
  }

  Optional<OAuthRequest> findByPaymentIntent(UUID paymentIntentId) {
    return jdbc.sql(SELECT + " WHERE payment_intent_id = :pi").param("pi", paymentIntentId).query(MAPPER)
        .optional();
  }

  Optional<OAuthRequest> findByCodeHashForUpdate(String codeHash) {
    return jdbc.sql(SELECT + " WHERE code_hash = :h FOR UPDATE").param("h", codeHash).query(MAPPER).optional();
  }

  /** PENDING → APPROVED with a fresh code; false when the request was already answered or has expired. */
  boolean approve(UUID id, UUID userId, String codeHash, Instant codeExpiresAt, Instant now) {
    return jdbc.sql("""
            UPDATE wallet.oauth_requests
            SET status = 'APPROVED', user_id = :u, code_hash = :h, code_expires_at = :cexp
            WHERE id = :id AND status = 'PENDING' AND expires_at > :now""")
        .param("id", id).param("u", userId).param("h", codeHash).param("cexp", Timestamp.from(codeExpiresAt))
        .param("now", Timestamp.from(now))
        .update() == 1;
  }

  /** Stores the client's login hint once (a PAR replay does not change it). */
  void setLoginHint(UUID id, String loginHint) {
    jdbc.sql("UPDATE wallet.oauth_requests SET login_hint = :h WHERE id = :id AND login_hint IS NULL")
        .param("id", id).param("h", loginHint).update();
  }

  Optional<String> loginHint(UUID id) {
    return jdbc.sql("SELECT login_hint FROM wallet.oauth_requests WHERE id = :id AND login_hint IS NOT NULL")
        .param("id", id).query(String.class).optional();
  }

  boolean deny(UUID id, UUID userId, Instant now) {
    return jdbc.sql("""
            UPDATE wallet.oauth_requests SET status = 'DENIED', user_id = :u
            WHERE id = :id AND status = 'PENDING' AND expires_at > :now""")
        .param("id", id).param("u", userId).param("now", Timestamp.from(now))
        .update() == 1;
  }

  void markCodeUsed(UUID id, Instant now) {
    jdbc.sql("UPDATE wallet.oauth_requests SET code_used_at = :now WHERE id = :id")
        .param("id", id).param("now", Timestamp.from(now)).update();
  }

  void insertAccessToken(String tokenHash, UUID requestId, Instant expiresAt, Instant now) {
    jdbc.sql("""
            INSERT INTO wallet.oauth_access_tokens (token_hash, request_id, expires_at, created_at)
            VALUES (:h, :r, :exp, :now)""")
        .param("h", tokenHash).param("r", requestId).param("exp", Timestamp.from(expiresAt))
        .param("now", Timestamp.from(now))
        .update();
  }

  int revokeAccessTokens(UUID requestId, Instant now) {
    return jdbc.sql("""
            UPDATE wallet.oauth_access_tokens SET revoked_at = :now
            WHERE request_id = :r AND revoked_at IS NULL""")
        .param("r", requestId).param("now", Timestamp.from(now)).update();
  }

  private static Instant instant(Timestamp timestamp) {
    return timestamp == null ? null : timestamp.toInstant();
  }
}
