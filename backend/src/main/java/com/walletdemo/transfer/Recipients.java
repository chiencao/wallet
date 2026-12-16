// nexxo-fp: c1ba8562
package com.walletdemo.transfer;

import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Finds who money can be sent to: a USER (never an ADMIN) that has a USD wallet. Admins and unknown emails look the
 * same from outside ("not found"), so the lookup does not reveal staff accounts.
 */
@Component
public class Recipients {

  public record Recipient(UUID userId, String email, String displayName, UUID walletId) {

    /** "alice@demo.local" → "a***e@demo.local"; short local parts keep only the first character. */
    public String emailMasked() {
      int at = email.indexOf('@');
      String local = at < 0 ? email : email.substring(0, at);
      String domain = at < 0 ? "" : email.substring(at);
      String masked = local.length() <= 2
          ? local.charAt(0) + "***"
          : local.charAt(0) + "***" + local.charAt(local.length() - 1);
      return masked + domain;
    }
  }

  private final JdbcClient jdbc;

  public Recipients(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Emails are stored lower-case (DB CHECK), so the lookup normalises the same way. */
  public static String normaliseEmail(String email) {
    return email == null ? "" : email.strip().toLowerCase(Locale.ROOT);
  }

  public Optional<Recipient> find(String email) {
    String normalised = normaliseEmail(email);
    if (normalised.isEmpty()) {
      return Optional.empty();
    }
    return jdbc.sql("""
            SELECT u.id, u.email, u.display_name, a.id AS wallet_id
            FROM wallet.users u
            JOIN wallet.accounts a ON a.user_id = u.id AND a.type = 'USER_WALLET' AND a.currency = 'USD'
            WHERE u.email = :email AND u.role = 'USER'""")
        .param("email", normalised)
        .query((rs, n) -> new Recipient(rs.getObject("id", UUID.class), rs.getString("email"),
            rs.getString("display_name"), rs.getObject("wallet_id", UUID.class)))
        .optional();
  }
}
