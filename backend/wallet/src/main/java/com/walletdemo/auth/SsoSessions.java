// nexxo-fp: 6453f76d
package com.walletdemo.auth;

import com.walletdemo.shared.crypto.Hashing;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.ResponseCookie;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The authorization server's sign-in session (cookie {@code wallet_sso}): once a user typed their password on the
 * wallet's sign-in page, later authorization requests (the web app after its refresh token ends, a shop checkout)
 * skip the password and go straight to the code or the consent page. Random 256-bit value; only its SHA-256 is
 * stored. SameSite=Lax, because it must arrive on the top-level redirect from a shop to {@code /oauth2/authorize};
 * only the {@code /oauth2/**} endpoints read it, and their POSTs are CSRF-checked.
 */
@Repository
public class SsoSessions {

  public static final String COOKIE = "wallet_sso";
  public static final Duration TTL = Duration.ofHours(12);
  /** A payment needs a sign-in at most this old: an older session types the password again before approving. */
  public static final Duration PAYMENT_REAUTH = Duration.ofMinutes(15);

  private final JdbcClient jdbc;
  private final Clock clock;

  SsoSessions(JdbcClient jdbc, Clock clock) {
    this.jdbc = jdbc;
    this.clock = clock;
  }

  /** Starts a session for {@code userId}; returns the raw cookie value. */
  public String start(UUID userId) {
    String raw = Hashing.randomToken(32);
    Instant now = clock.instant();
    jdbc.sql("""
            INSERT INTO wallet.sso_sessions (token_hash, user_id, expires_at, created_at)
            VALUES (:h, :u, :exp, :now)""")
        .param("h", Hashing.sha256Hex(raw)).param("u", userId)
        .param("exp", Timestamp.from(now.plus(TTL))).param("now", Timestamp.from(now))
        .update();
    return raw;
  }

  /** The signed-in user of the request's {@code wallet_sso} cookie, if it is live. */
  public Optional<UUID> currentUser(HttpServletRequest request) {
    String raw = cookieValue(request);
    if (raw == null) {
      return Optional.empty();
    }
    return jdbc.sql("""
            SELECT user_id FROM wallet.sso_sessions
            WHERE token_hash = :h AND revoked_at IS NULL AND expires_at > :now""")
        .param("h", Hashing.sha256Hex(raw)).param("now", Timestamp.from(clock.instant()))
        .query(UUID.class).optional();
  }

  /** Like {@link #currentUser(HttpServletRequest)}, but only when the password was typed within {@code maxAge}. */
  public Optional<UUID> currentUser(HttpServletRequest request, Duration maxAge) {
    String raw = cookieValue(request);
    if (raw == null) {
      return Optional.empty();
    }
    Instant now = clock.instant();
    return jdbc.sql("""
            SELECT user_id FROM wallet.sso_sessions
            WHERE token_hash = :h AND revoked_at IS NULL AND expires_at > :now AND created_at > :since""")
        .param("h", Hashing.sha256Hex(raw)).param("now", Timestamp.from(now))
        .param("since", Timestamp.from(now.minus(maxAge)))
        .query(UUID.class).optional();
  }

  /** Ends the session (logout); unknown or empty values are ignored. */
  public void revoke(String raw) {
    if (raw == null || raw.isBlank()) {
      return;
    }
    jdbc.sql("UPDATE wallet.sso_sessions SET revoked_at = :now WHERE token_hash = :h AND revoked_at IS NULL")
        .param("h", Hashing.sha256Hex(raw)).param("now", Timestamp.from(clock.instant()))
        .update();
  }

  public static String cookieValue(HttpServletRequest request) {
    if (request.getCookies() == null) {
      return null;
    }
    for (Cookie cookie : request.getCookies()) {
      if (COOKIE.equals(cookie.getName()) && !cookie.getValue().isBlank()) {
        return cookie.getValue();
      }
    }
    return null;
  }

  public static ResponseCookie cookie(String raw, boolean secure) {
    return ResponseCookie.from(COOKIE, raw).httpOnly(true).secure(secure).sameSite("Lax").path("/").maxAge(TTL)
        .build();
  }

  public static ResponseCookie clear(boolean secure) {
    return ResponseCookie.from(COOKIE, "").httpOnly(true).secure(secure).sameSite("Lax").path("/")
        .maxAge(Duration.ZERO).build();
  }
}
