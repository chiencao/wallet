// nexxo-fp: 6f183976
package com.walletdemo.auth;

import com.walletdemo.auth.Users.User;
import com.walletdemo.auth.Users.UserView;
import com.walletdemo.ledger.AuditLog;
import com.walletdemo.ledger.AuditLog.ActorType;
import com.walletdemo.ledger.WalletAccounts;
import com.walletdemo.shared.config.AppProperties;
import com.walletdemo.shared.security.AccessTokens;
import com.walletdemo.shared.security.RevokedTokens;
import com.walletdemo.shared.security.Roles;
import com.walletdemo.shared.web.ApiException;
import com.walletdemo.shared.web.RequestInfo;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Credentials, sessions and logout (docs/design.md §3). The authorization server ({@code oauth} package) checks
 * passwords with {@link #register} / {@link #authenticate}; the wallet web app gets its tokens from
 * {@link #issueSession} after redeeming an authorization code. Controllers turn a {@link Session} into cookies.
 */
@Service
public class AuthService {

  static final int MAX_FAILED_LOGINS = 5;
  static final Duration LOCK_DURATION = Duration.ofMinutes(15);
  /** Upper bound on what we feed to Argon2 at login (sign-up already caps at 128 characters). */
  private static final int LOGIN_PASSWORD_MAX = 1024;
  private static final Duration CLEANUP_EVERY = Duration.ofMinutes(10);

  /** A signed-in session: the user plus the two raw tokens that go into cookies. */
  public record Session(UserView user, String accessToken, String refreshToken) {}

  private final Users users;
  private final RefreshTokens refreshTokens;
  private final RevokedTokens revokedTokens;
  private final AccessTokens accessTokens;
  private final PasswordEncoder passwordEncoder;
  private final WalletAccounts walletAccounts;
  private final AuditLog audit;
  private final TransactionTemplate tx;
  private final JdbcClient jdbc;
  private final Clock clock;
  private final Duration refreshTtl;
  /** Hash of a random value: unknown emails are checked against it so they cost the same Argon2 time. */
  private final String dummyHash;
  private final AtomicReference<Instant> nextCleanup = new AtomicReference<>(Instant.EPOCH);

  AuthService(Users users, RefreshTokens refreshTokens, RevokedTokens revokedTokens, AccessTokens accessTokens,
      PasswordEncoder passwordEncoder, WalletAccounts walletAccounts, AuditLog audit, TransactionTemplate tx,
      JdbcClient jdbc, Clock clock, AppProperties props) {
    this.users = users;
    this.refreshTokens = refreshTokens;
    this.revokedTokens = revokedTokens;
    this.accessTokens = accessTokens;
    this.passwordEncoder = passwordEncoder;
    this.walletAccounts = walletAccounts;
    this.audit = audit;
    this.tx = tx;
    this.jdbc = jdbc;
    this.clock = clock;
    this.refreshTtl = props.security().jwt().refreshTtl();
    this.dummyHash = passwordEncoder.encode(UUID.randomUUID().toString());
  }

  // ------------------------------------------------------------------ sign-up

  /** Creates the user and their wallet; returns the new user's id (no session: the caller decides). */
  public UUID register(String rawEmail, String rawName, String password, RequestInfo request) {
    String email = SignupPolicy.normaliseEmail(rawEmail);
    String name = SignupPolicy.normaliseName(rawName);
    List<Map<String, String>> errors = SignupPolicy.validate(email, name, password);
    if (!errors.isEmpty()) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "validation", "Invalid request", "Some fields are invalid",
          errors);
    }
    // Fast path for the common case; the UNIQUE constraint still decides when two sign-ups race.
    if (users.emailExists(email)) {
      throw emailTaken();
    }
    String hash = passwordEncoder.encode(password); // slow (Argon2id): outside the transaction
    try {
      return tx.execute(s -> {
        User user = users.create(email, name, hash);
        walletAccounts.openWallet(user.id());
        audit.record(user.id(), ActorType.USER, "SIGNUP", request, Map.of("email", email));
        return user.id();
      });
    } catch (DuplicateKeyException e) {
      throw emailTaken();
    }
  }

  private static ApiException emailTaken() {
    return new ApiException(HttpStatus.CONFLICT, "email-taken", "Email already registered",
        "An account with this email already exists. Sign in instead.");
  }

  // ------------------------------------------------------------------ sign-in

  /** Checks email + password (lockout, audit); returns the user's id or throws 401 / 423. */
  public UUID authenticate(String rawEmail, String rawPassword, RequestInfo request) {
    cleanupExpiredTokens();
    String email = SignupPolicy.normaliseEmail(rawEmail);
    String password = rawPassword == null ? "" : rawPassword;
    User user = users.byEmail(email).orElse(null);

    if (user == null || password.length() > LOGIN_PASSWORD_MAX) {
      passwordEncoder.matches("not-the-password", dummyHash); // same Argon2 cost as a real check
      audit.record(user == null ? null : user.id(), user == null ? ActorType.ANONYMOUS : actorType(user),
          "LOGIN_FAILED", request, Map.of("email", truncate(email), "reason",
              user == null ? "unknown_email" : "password_too_long"));
      throw invalidCredentials();
    }

    Instant now = clock.instant();
    if (user.lockedUntil() != null && user.lockedUntil().isAfter(now)) {
      audit.record(user.id(), actorType(user), "LOGIN_FAILED", request, Map.of("email", email, "reason", "locked"));
      throw locked();
    }

    if (!passwordEncoder.matches(password, user.passwordHash())) {
      Instant lockedUntil = users.recordFailure(user.id(), MAX_FAILED_LOGINS, now.plus(LOCK_DURATION));
      audit.record(user.id(), actorType(user), "LOGIN_FAILED", request,
          Map.of("email", email, "reason", "bad_password"));
      if (lockedUntil != null && lockedUntil.isAfter(now)) {
        audit.record(user.id(), actorType(user), "LOGIN_LOCKED", request,
            Map.of("lockedUntil", lockedUntil.toString(), "failedAttempts", MAX_FAILED_LOGINS));
        throw locked();
      }
      throw invalidCredentials();
    }

    return tx.execute(s -> {
      // Re-check the lock after the (slow) hash: parallel wrong guesses may have locked the account meanwhile;
      // without this, a right guess sent in the same burst would still sign in (found by the independent review).
      Instant lockedNow = users.byId(user.id()).map(User::lockedUntil).orElse(null);
      if (lockedNow != null && lockedNow.isAfter(clock.instant())) {
        throw locked();
      }
      users.resetFailures(user.id());
      audit.record(user.id(), actorType(user), "LOGIN_SUCCESS", request, Map.of());
      return user.id();
    });
  }

  /** New wallet web app session (access + refresh token, new refresh family) for a user the caller verified. */
  public Session issueSession(UUID userId) {
    User user = users.byId(userId).orElseThrow(AuthService::invalidCredentials);
    return tx.execute(s -> startSession(user, UUID.randomUUID()));
  }

  /** Who is signed in, for the consent page. */
  public record Person(String email, String displayName) {}

  public Person person(UUID userId) {
    UserView view = me(userId);
    return new Person(view.email(), view.displayName());
  }

  static ApiException invalidCredentials() {
    return new ApiException(HttpStatus.UNAUTHORIZED, "invalid-credentials", "Sign-in failed",
        "Invalid email or password.");
  }

  private static ApiException locked() {
    return new ApiException(HttpStatus.LOCKED, "account-locked", "Account temporarily locked",
        "Too many failed sign-in attempts. Try again in " + LOCK_DURATION.toMinutes() + " minutes.");
  }

  // ------------------------------------------------------------------ refresh (rotation + reuse detection)

  Session refresh(String rawRefresh, RequestInfo request) {
    if (rawRefresh == null || rawRefresh.isBlank()) {
      throw invalidRefresh();
    }
    Instant now = clock.instant();
    // Reuse detection must commit even though the caller gets 401, so this returns null instead of throwing.
    Session session = tx.execute(s -> {
      RefreshTokens.Row row = refreshTokens.findForUpdate(rawRefresh).orElse(null);
      if (row == null || row.revokedAt() != null || !row.expiresAt().isAfter(now)) {
        return null;
      }
      if (row.rotatedAt() != null) {
        // A token we already replaced is back: either the user or a thief holds a stale copy. We cannot tell which,
        // so end the whole session for both (OAuth 2.0 Security BCP, refresh token rotation).
        int revoked = refreshTokens.revokeFamily(row.familyId(), now);
        audit.record(row.userId(), ActorType.USER, "TOKEN_REUSE_DETECTED", request,
            Map.of("familyId", row.familyId().toString(), "tokensRevoked", revoked));
        return null;
      }
      User user = users.byId(row.userId()).orElse(null);
      if (user == null) {
        return null;
      }
      refreshTokens.markRotated(row.id(), now);
      return startSession(user, row.familyId());
    });
    if (session == null) {
      throw invalidRefresh();
    }
    return session;
  }

  static ApiException invalidRefresh() {
    return new ApiException(HttpStatus.UNAUTHORIZED, "invalid-refresh-token", "Session expired",
        "Your session has ended. Please sign in again.");
  }

  // ------------------------------------------------------------------ logout

  /** Revokes what the caller presents: the access token (if still valid) and the refresh family (if any). */
  void logout(Jwt accessToken, String rawRefresh, RequestInfo request) {
    Instant now = clock.instant();
    tx.executeWithoutResult(s -> {
      UUID userId = accessToken == null ? null : UUID.fromString(accessToken.getSubject());
      if (accessToken != null) {
        Instant exp = accessToken.getExpiresAt() == null ? now.plus(Duration.ofMinutes(15)) : accessToken.getExpiresAt();
        revokedTokens.revoke(accessToken.getId(), userId, exp);
      }
      boolean refreshRevoked = false;
      if (rawRefresh != null && !rawRefresh.isBlank()) {
        var row = refreshTokens.findForUpdate(rawRefresh).orElse(null);
        // With an access token, the refresh token must belong to the same user; without one, the refresh token
        // itself is the proof (whoever holds it can end that session).
        if (row != null && (userId == null || row.userId().equals(userId))) {
          refreshTokens.revokeFamily(row.familyId(), now);
          refreshRevoked = true;
          userId = row.userId();
        }
      }
      if (userId == null) {
        return; // nothing valid presented: just clear cookies
      }
      List<String> roles = accessToken == null ? null : accessToken.getClaimAsStringList("roles");
      ActorType actor = roles != null && roles.contains(Roles.ADMIN) ? ActorType.ADMIN : ActorType.USER;
      audit.record(userId, actor, "LOGOUT", request, Map.of("refreshFamilyRevoked", refreshRevoked,
          "accessTokenRevoked", accessToken != null));
    });
  }

  // ------------------------------------------------------------------ me

  UserView me(UUID userId) {
    return users.byId(userId).map(User::view)
        .orElseThrow(() -> ApiException.notFound("user-not-found", "User not found."));
  }

  // ------------------------------------------------------------------ helpers

  /** Issues an access token and a refresh token of {@code familyId}. Call inside a transaction. */
  private Session startSession(User user, UUID familyId) {
    var access = accessTokens.issue(user.id(), user.email(), user.displayName(), user.role());
    String refresh = refreshTokens.issue(user.id(), familyId, clock.instant().plus(refreshTtl));
    return new Session(user.view(), access.token(), refresh);
  }

  /** Deletes expired denylist and refresh rows, at most every 10 minutes per instance (piggybacks on login). */
  private void cleanupExpiredTokens() {
    Instant now = clock.instant();
    Instant due = nextCleanup.get();
    if (now.isBefore(due) || !nextCleanup.compareAndSet(due, now.plus(CLEANUP_EVERY))) {
      return;
    }
    refreshTokens.deleteExpired(now);
    jdbc.sql("DELETE FROM wallet.revoked_tokens WHERE expires_at < :now").param("now", Timestamp.from(now)).update();
    jdbc.sql("DELETE FROM wallet.sso_sessions WHERE expires_at < :now").param("now", Timestamp.from(now)).update();
    // Authorization requests and merchant tokens: kept a day after they expire (investigation), then deleted.
    Timestamp dayAgo = Timestamp.from(now.minus(Duration.ofDays(1)));
    jdbc.sql("DELETE FROM wallet.oauth_access_tokens WHERE expires_at < :t").param("t", dayAgo).update();
    jdbc.sql("""
            DELETE FROM wallet.oauth_requests r WHERE r.expires_at < :t
            AND NOT EXISTS (SELECT 1 FROM wallet.oauth_access_tokens a WHERE a.request_id = r.id)""")
        .param("t", dayAgo).update();
  }

  private static ActorType actorType(User user) {
    return Roles.ADMIN.equals(user.role()) ? ActorType.ADMIN : ActorType.USER;
  }

  private static String truncate(String value) {
    return value.length() > SignupPolicy.EMAIL_MAX ? value.substring(0, SignupPolicy.EMAIL_MAX) : value;
  }
}
