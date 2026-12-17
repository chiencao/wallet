// nexxo-fp: 94891b07
package com.walletdemo.shared.security;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Access-token denylist ({@code wallet.revoked_tokens}). Logout adds the token's jti; every authenticated request
 * checks it. A 30-second local cache keeps the lookup cheap; this instance sees a revocation immediately, other
 * instances within 30 seconds (documented trade-off).
 */
@Component
public class RevokedTokens {

  private final JdbcClient jdbc;
  private final Cache<String, Boolean> cache = Caffeine.newBuilder()
      .expireAfterWrite(Duration.ofSeconds(30))
      .maximumSize(100_000)
      .build();

  public RevokedTokens(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public boolean isRevoked(String jti) {
    if (jti == null) {
      return true; // our tokens always carry a jti
    }
    return cache.get(jti, id -> jdbc.sql("SELECT EXISTS (SELECT 1 FROM wallet.revoked_tokens WHERE jti = :jti)")
        .param("jti", id).query(Boolean.class).single());
  }

  public void revoke(String jti, UUID userId, Instant expiresAt) {
    jdbc.sql("""
            INSERT INTO wallet.revoked_tokens (jti, user_id, expires_at) VALUES (:jti, :user, :exp)
            ON CONFLICT (jti) DO NOTHING""")
        .param("jti", jti).param("user", userId).param("exp", Timestamp.from(expiresAt))
        .update();
    cache.put(jti, true);
  }
}
