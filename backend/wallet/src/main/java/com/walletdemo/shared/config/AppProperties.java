// nexxo-fp: c724d53d
package com.walletdemo.shared.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Typed view of the {@code app.*} configuration (see application.yml). */
@ConfigurationProperties(prefix = "app")
public record AppProperties(
    String baseUrl,
    Demo demo,
    Security security,
    Bank bank,
    SeedMerchant seedMerchant,
    Alerts alerts) {

  public record Demo(String password) {}

  public record Security(Jwt jwt, boolean cookieSecure, String cronToken) {}

  public record Jwt(String issuer, String privateKey, String publicKey, Duration accessTtl, Duration refreshTtl) {}

  /**
   * The wallet as a client of the bank (a separate company). {@code baseUrl}: the bank API as the wallet's server
   * reaches it; {@code publicUrl}: the bank's website, for "Top up at bank" links in the browser.
   */
  public record Bank(String baseUrl, String publicUrl, String clientId, String clientPrivateKey, String pooledAccount,
      String webhookSecret) {}

  /**
   * The demo merchant seeded by Flyway (Gadget Hub), an OAuth client (id gadgethub). The wallet stores only the
   * SHA-256 of the client secret it issued; the secret lives in the shop's secrets. Redirect URI: prefix + "return".
   */
  public record SeedMerchant(String clientSecretSha256, String returnUrlPrefix) {}

  public record Alerts(String provider, String adminEmail, String fromEmail, String brevoApiKey) {}
}
