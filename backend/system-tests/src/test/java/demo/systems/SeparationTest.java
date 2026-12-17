// nexxo-fp: 8bdf6f91
package demo.systems;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.DriverManager;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;

/** The three systems are kept apart: each database login opens only its own database, and secrets stay at home. */
class SeparationTest extends SystemTest {

  @Test
  void eachLoginOpensOnlyItsOwnDatabase() throws SQLException {
    for (String login : new String[] {"wallet", "bank", "shop"}) {
      try (var own = DriverManager.getConnection(systems.jdbcUrl(login), login, login)) {
        assertThat(own.isValid(2)).isTrue();
      }
      for (String other : new String[] {"wallet", "bank", "shop"}) {
        if (!other.equals(login)) {
          assertThatThrownBy(() -> DriverManager.getConnection(systems.jdbcUrl(other), login, login).close())
              .as("%s login must not open the %s database", login, other)
              .isInstanceOf(SQLException.class)
              .hasMessageContaining("permission denied");
        }
      }
    }
  }

  @Test
  void eachSystemHoldsOnlyItsOwnSecrets() {
    var walletEnv = wallet.getEnvironment();
    var bankEnv = bank.getEnvironment();
    var shopEnv = shop.getEnvironment();

    // The wallet has the hash of the client secret it issued to the shop, never the secret; none of the bank's keys.
    assertThat(walletEnv.getProperty("shop.client-secret")).isNull();
    assertThat(walletEnv.getProperty("app.seed-merchant.client-secret-sha256")).hasSize(64);
    assertThat(walletEnv.getProperty("bank.token-signing-private-key")).isNull();
    // The bank knows the wallet only by its public key (private_key_jwt) and the shared webhook secret.
    assertThat(bankEnv.getProperty("app.bank.client-private-key")).isNull();
    assertThat(bankEnv.getProperty("bank.clients.wallet-app.public-key")).isNotBlank();
    assertThat(bankEnv.getProperty("app.security.jwt.private-key")).isNull();
    // The shop has its client secret and nothing of the wallet's or the bank's.
    assertThat(shopEnv.getProperty("shop.client-secret")).startsWith("sk_");
    assertThat(shopEnv.getProperty("app.security.jwt.private-key")).isNull();
    assertThat(shopEnv.getProperty("bank.webhook-secret")).isNull();
  }
}
