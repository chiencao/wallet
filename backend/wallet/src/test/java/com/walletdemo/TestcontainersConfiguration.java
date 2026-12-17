// nexxo-fp: ff67c3c1
package com.walletdemo;

import com.walletdemo.shared.crypto.Hashing;
import com.walletdemo.shared.crypto.Keys;
import java.security.KeyPair;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Postgres in Docker + freshly generated keys and secrets for every test run (no secrets in the repo). Only the
 * wallet's own secrets: the bank and the shop are other apps (see the system-tests module for the three together).
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

  /** The seeded merchant's OAuth client (Gadget Hub): id + secret; the wallet is configured with the hash only. */
  public static final String SHOP_CLIENT_ID = "gadgethub";
  public static final String SHOP_CLIENT_SECRET = "sk_test_" + Hashing.randomToken(24);
  public static final String CRON_TOKEN = "cron_test_token";
  public static final String WEBHOOK_SECRET = "whsec_test_secret";

  /** {@code Authorization} header value with the shop's client credentials (client_secret_basic). */
  public static String shopBasicAuth() {
    return "Basic " + java.util.Base64.getEncoder().encodeToString(
        (SHOP_CLIENT_ID + ":" + SHOP_CLIENT_SECRET).getBytes(java.nio.charset.StandardCharsets.UTF_8));
  }

  @Bean
  @ServiceConnection
  PostgreSQLContainer postgresContainer() {
    return new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));
  }

  @Bean
  DynamicPropertyRegistrar testSecrets() {
    KeyPair jwt = Keys.generateEcKeyPair();
    KeyPair bankClient = Keys.generateEcKeyPair();
    return registry -> {
      registry.add("app.security.jwt.private-key", () -> Keys.toBase64(jwt.getPrivate()));
      registry.add("app.security.jwt.public-key", () -> Keys.toBase64(jwt.getPublic()));
      registry.add("app.security.cookie-secure", () -> "false");
      registry.add("app.security.cron-token", () -> CRON_TOKEN);
      registry.add("app.bank.client-private-key", () -> Keys.toBase64(bankClient.getPrivate()));
      registry.add("app.bank.webhook-secret", () -> WEBHOOK_SECRET);
      registry.add("app.seed-merchant.client-secret-sha256", () -> Hashing.sha256Hex(SHOP_CLIENT_SECRET));
    };
  }
}
