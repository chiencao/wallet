// nexxo-fp: 41e2a78c
package com.walletdemo;

import com.walletdemo.shared.crypto.Keys;
import java.security.KeyPair;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** Postgres in Docker + freshly generated keys and secrets for every test run (no secrets in the repo). */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

  public static final String MERCHANT_API_KEY = "sk_test_" + com.walletdemo.shared.crypto.Hashing.randomToken(24);
  public static final String CRON_TOKEN = "cron_test_token";
  public static final String WEBHOOK_SECRET = "whsec_test_secret";

  @Bean
  @ServiceConnection
  PostgreSQLContainer postgresContainer() {
    return new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));
  }

  @Bean
  DynamicPropertyRegistrar testSecrets() {
    KeyPair jwt = Keys.generateEcKeyPair();
    KeyPair bankClient = Keys.generateEcKeyPair();
    KeyPair bankSim = Keys.generateEcKeyPair();
    return registry -> {
      registry.add("app.security.jwt.private-key", () -> Keys.toBase64(jwt.getPrivate()));
      registry.add("app.security.jwt.public-key", () -> Keys.toBase64(jwt.getPublic()));
      registry.add("app.security.cookie-secure", () -> "false");
      registry.add("app.security.cron-token", () -> CRON_TOKEN);
      registry.add("app.bank.client-private-key", () -> Keys.toBase64(bankClient.getPrivate()));
      registry.add("app.bank-sim.clients.wallet-app.public-key", () -> Keys.toBase64(bankClient.getPublic()));
      registry.add("app.bank-sim.token-signing-private-key", () -> Keys.toBase64(bankSim.getPrivate()));
      registry.add("app.bank-sim.token-signing-public-key", () -> Keys.toBase64(bankSim.getPublic()));
      registry.add("app.bank.webhook-secret", () -> WEBHOOK_SECRET);
      registry.add("app.bank-sim.webhook-secret", () -> WEBHOOK_SECRET);
      registry.add("app.shop.merchant-api-key", () -> MERCHANT_API_KEY);
    };
  }
}
