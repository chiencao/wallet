// nexxo-fp: ea70c139
package com.walletdemo.ledger;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Opens wallets for new users (sign-up). Balance starts at 0; money only arrives through the posting engine. */
@Component
public class WalletAccounts {

  private final JdbcClient jdbc;

  public WalletAccounts(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Creates the user's USD wallet with a new virtual account number (9704 + 12 digits). Joins the caller's tx. */
  @Transactional(propagation = Propagation.MANDATORY)
  public Account openWallet(UUID userId) {
    long seq = jdbc.sql("SELECT nextval('wallet.va_number_seq')").query(Long.class).single();
    String va = "9704" + String.format("%012d", seq);
    UUID id = UUID.randomUUID();
    jdbc.sql("""
            INSERT INTO wallet.accounts (id, user_id, type, va_number) VALUES (:id, :user, 'USER_WALLET', :va)""")
        .param("id", id).param("user", userId).param("va", va)
        .update();
    return new Account(id, userId, Account.USER_WALLET, va, "USD", 0);
  }
}
