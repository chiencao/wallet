// nexxo-fp: 41e9c812
package com.walletdemo.auth;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** {@code wallet.users}: lookup, creation and the failed-login counter. */
@Component
class Users {

  record User(UUID id, String email, String displayName, String passwordHash, String role, Instant lockedUntil) {

    UserView view() {
      return new UserView(id, email, displayName, role);
    }
  }

  /** What the API returns: never the hash or the lock state. */
  record UserView(UUID id, String email, String displayName, String role) {}

  private static final String COLUMNS = "id, email, display_name, password_hash, role, locked_until";

  private final JdbcClient jdbc;

  Users(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  Optional<User> byEmail(String email) {
    return jdbc.sql("SELECT " + COLUMNS + " FROM wallet.users WHERE email = :email")
        .param("email", email).query(Users::map).optional();
  }

  Optional<User> byId(UUID id) {
    return jdbc.sql("SELECT " + COLUMNS + " FROM wallet.users WHERE id = :id")
        .param("id", id).query(Users::map).optional();
  }

  boolean emailExists(String email) {
    return jdbc.sql("SELECT EXISTS (SELECT 1 FROM wallet.users WHERE email = :email)")
        .param("email", email).query(Boolean.class).single();
  }

  /** Inserts a USER (throws DuplicateKeyException if the email is taken). */
  User create(String email, String displayName, String passwordHash) {
    UUID id = UUID.randomUUID();
    jdbc.sql("""
            INSERT INTO wallet.users (id, email, display_name, password_hash, role)
            VALUES (:id, :email, :name, :hash, 'USER')""")
        .param("id", id).param("email", email).param("name", displayName).param("hash", passwordHash)
        .update();
    return new User(id, email, displayName, passwordHash, "USER", null);
  }

  /**
   * Counts one failed password in a single atomic UPDATE. On the {@code max}-th failure the account is locked until
   * {@code lockUntil} and the counter restarts at 0. Returns the resulting locked_until (null when not locked).
   */
  Instant recordFailure(UUID id, int max, Instant lockUntil) {
    return jdbc.sql("""
            UPDATE wallet.users SET
              failed_login_count = CASE WHEN failed_login_count + 1 >= :max THEN 0 ELSE failed_login_count + 1 END,
              locked_until       = CASE WHEN failed_login_count + 1 >= :max THEN :lockUntil ELSE locked_until END
            WHERE id = :id
            RETURNING locked_until""")
        .param("id", id).param("max", max).param("lockUntil", Timestamp.from(lockUntil))
        .query((rs, n) -> instant(rs, "locked_until"))
        .optional().orElse(null);
  }

  void resetFailures(UUID id) {
    jdbc.sql("""
            UPDATE wallet.users SET failed_login_count = 0, locked_until = NULL
            WHERE id = :id AND (failed_login_count <> 0 OR locked_until IS NOT NULL)""")
        .param("id", id).update();
  }

  private static User map(ResultSet rs, int row) throws SQLException {
    return new User(rs.getObject("id", UUID.class), rs.getString("email"), rs.getString("display_name"),
        rs.getString("password_hash"), rs.getString("role"), instant(rs, "locked_until"));
  }

  private static Instant instant(ResultSet rs, String column) throws SQLException {
    Timestamp ts = rs.getTimestamp(column);
    return ts == null ? null : ts.toInstant();
  }
}
