// nexxo-fp: 14971702
package com.walletdemo.auth;

import com.walletdemo.shared.crypto.Hashing;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * {@code wallet.refresh_tokens}. The raw token (256-bit random, base64url) only ever lives in the user's cookie; the
 * table holds its SHA-256. A plain hash is enough (no salt, no slow hash) because the input has 256 bits of entropy:
 * a stolen table cannot be brute-forced back into usable tokens.
 */
@Component
class RefreshTokens {

  record Row(UUID id, UUID userId, UUID familyId, Instant expiresAt, Instant rotatedAt, Instant revokedAt) {}

  private final JdbcClient jdbc;

  RefreshTokens(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Stores a new token of {@code familyId} and returns the raw value for the cookie. */
  String issue(UUID userId, UUID familyId, Instant expiresAt) {
    String raw = Hashing.randomToken(32);
    jdbc.sql("""
            INSERT INTO wallet.refresh_tokens (user_id, family_id, token_hash, expires_at)
            VALUES (:user, :family, :hash, :exp)""")
        .param("user", userId).param("family", familyId).param("hash", Hashing.sha256Hex(raw))
        .param("exp", Timestamp.from(expiresAt))
        .update();
    return raw;
  }

  /** Finds the row of a raw token and locks it (call inside a transaction). */
  Optional<Row> findForUpdate(String raw) {
    return jdbc.sql("""
            SELECT id, user_id, family_id, expires_at, rotated_at, revoked_at FROM wallet.refresh_tokens
            WHERE token_hash = :hash FOR UPDATE""")
        .param("hash", Hashing.sha256Hex(raw))
        .query((rs, n) -> new Row(rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class),
            rs.getObject("family_id", UUID.class), toInstant(rs.getTimestamp("expires_at")),
            toInstant(rs.getTimestamp("rotated_at")), toInstant(rs.getTimestamp("revoked_at"))))
        .optional();
  }

  void markRotated(UUID id, Instant now) {
    jdbc.sql("UPDATE wallet.refresh_tokens SET rotated_at = :now WHERE id = :id")
        .param("id", id).param("now", Timestamp.from(now)).update();
  }

  /** Revokes every token of the family that is not revoked yet. Returns how many were revoked. */
  int revokeFamily(UUID familyId, Instant now) {
    return jdbc.sql("UPDATE wallet.refresh_tokens SET revoked_at = :now WHERE family_id = :family AND revoked_at IS NULL")
        .param("family", familyId).param("now", Timestamp.from(now)).update();
  }

  int deleteExpired(Instant now) {
    return jdbc.sql("DELETE FROM wallet.refresh_tokens WHERE expires_at < :now")
        .param("now", Timestamp.from(now)).update();
  }

  private static Instant toInstant(Timestamp ts) {
    return ts == null ? null : ts.toInstant();
  }
}
