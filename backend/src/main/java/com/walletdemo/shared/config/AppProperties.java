// nexxo-fp: 61eba924
package com.walletdemo.shared.config;

import java.time.Duration;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Typed view of the {@code app.*} configuration (see application.yml). */
@ConfigurationProperties(prefix = "app")
public record AppProperties(
    String baseUrl,
    String internalBaseUrl,
    Demo demo,
    Security security,
    Bank bank,
    BankSim bankSim,
    Shop shop,
    Alerts alerts) {

  public record Demo(String password) {}

  public record Security(Jwt jwt, boolean cookieSecure, String cronToken) {}

  public record Jwt(String issuer, String privateKey, String publicKey, Duration accessTtl, Duration refreshTtl) {}

  /** Wallet as a client of the bank. */
  public record Bank(String baseUrl, String clientId, String clientPrivateKey, String pooledAccount, String webhookSecret) {}

  /** The bank simulator itself. */
  public record BankSim(
      String walletWebhookUrl,
      String webhookSecret,
      String tokenSigningPrivateKey,
      String tokenSigningPublicKey,
      Map<String, BankClient> clients) {}

  public record BankClient(String publicKey, String scopes) {}

  public record Shop(String walletBaseUrl, String merchantApiKey) {}

  public record Alerts(String provider, String adminEmail, String fromEmail, String brevoApiKey) {}
}
