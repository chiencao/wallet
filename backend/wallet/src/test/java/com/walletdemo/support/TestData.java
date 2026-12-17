// nexxo-fp: daba57ba
package com.walletdemo.support;

import com.walletdemo.ledger.Account;
import com.walletdemo.ledger.JournalCommand;
import com.walletdemo.ledger.LedgerQueries;
import com.walletdemo.ledger.LedgerService;
import com.walletdemo.ledger.WalletAccounts;
import com.walletdemo.shared.security.AccessTokens;
import com.walletdemo.shared.security.AuthCookies;
import jakarta.servlet.http.Cookie;
import java.util.UUID;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** Builders for integration tests: users with wallets and money, and access-token cookies to call the API. */
@TestComponent
public class TestData {

  public static final UUID ADMIN_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
  public static final UUID ALICE_ID = UUID.fromString("00000000-0000-0000-0000-000000000002");

  public record TestUser(UUID id, String email, String displayName, String role, Account wallet) {}

  private final JdbcClient jdbc;
  private final TransactionTemplate tx;
  private final WalletAccounts walletAccounts;
  private final LedgerService ledger;
  private final LedgerQueries queries;
  private final AccessTokens accessTokens;

  public TestData(JdbcClient jdbc, TransactionTemplate tx, WalletAccounts walletAccounts, LedgerService ledger,
      LedgerQueries queries, AccessTokens accessTokens) {
    this.jdbc = jdbc;
    this.tx = tx;
    this.walletAccounts = walletAccounts;
    this.ledger = ledger;
    this.queries = queries;
    this.accessTokens = accessTokens;
  }

  /** New USER with an empty wallet. Password hash is a dummy (use the seeded users to test real login). */
  public TestUser user() {
    return user("USER");
  }

  public TestUser admin() {
    return user("ADMIN");
  }

  private TestUser user(String role) {
    UUID id = UUID.randomUUID();
    String email = "t-" + id.toString().substring(0, 8) + "@test.local";
    String name = "Test " + id.toString().substring(0, 4);
    return tx.execute(s -> {
      jdbc.sql("INSERT INTO wallet.users (id, email, display_name, password_hash, role) VALUES (:id,:e,:n,'x',:r)")
          .param("id", id).param("e", email).param("n", name).param("r", role).update();
      Account wallet = "USER".equals(role) ? walletAccounts.openWallet(id) : null;
      return new TestUser(id, email, name, role, wallet);
    });
  }

  /** Gives the user money the way production does: a bank deposit from the settlement account. */
  public void fund(TestUser user, long amountMinor) {
    ledger.post(JournalCommand.bankDeposit("TEST-" + UUID.randomUUID(), queries.bankSettlement().id(),
        user.wallet().id(), amountMinor, null, "test funding"));
  }

  public long balance(TestUser user) {
    return queries.account(user.wallet().id()).orElseThrow().balanceMinor();
  }

  /** Access-token cookie for MockMvc: {@code .cookie(testData.accessCookie(user))}. */
  public Cookie accessCookie(TestUser user) {
    return new Cookie(AuthCookies.ACCESS, accessToken(user));
  }

  public String accessToken(TestUser user) {
    return accessTokens.issue(user.id(), user.email(), user.displayName(), user.role()).token();
  }
}
