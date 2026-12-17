// nexxo-fp: adc8596a
package com.demobank;

import com.demobank.support.Keys;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Wiring of the bank's OAuth server: registered clients (from config), accepted audiences, replay store, keys. */
@Configuration
class BankOAuthConfig {

  static final String TOKEN_PATH = "/oauth/token";

  @Bean
  ClientAssertionVerifier clientAssertionVerifier(BankProperties props, Environment env, JdbcClient jdbc, Clock clock) {
    Map<String, ClientAssertionVerifier.RegisteredClient> clients = new HashMap<>();
    props.clients().forEach((id, c) -> clients.put(id, new ClientAssertionVerifier.RegisteredClient(
        Keys.ecPublicKey(c.publicKey(), "bank.clients." + id + ".public-key"),
        new LinkedHashSet<>(Arrays.asList(c.scopes().trim().split("[\\s,]+"))))));
    return new ClientAssertionVerifier(clients, () -> acceptedAudiences(props, env), jtiStore(jdbc), clock);
  }

  @Bean
  BankAccessTokens bankAccessTokens(BankProperties sim, Clock clock) {
    return new BankAccessTokens(
        Keys.ecPrivateKey(sim.tokenSigningPrivateKey(), "bank.token-signing-private-key"),
        Keys.ecPublicKey(sim.tokenSigningPublicKey(), "bank.token-signing-public-key"),
        clock);
  }

  /**
   * The token endpoint's own URL, as clients may know it: by the bank's public URL or by its internal URL (how the
   * wallet reaches it inside the Docker network). The Host header of the request is deliberately not used: it is
   * client-controlled. Resolved per call so tests can use ${local.server.port}.
   */
  static Set<String> acceptedAudiences(BankProperties props, Environment env) {
    return Stream.of(props.baseUrl() + TOKEN_PATH, props.internalBaseUrl() + TOKEN_PATH)
        .map(env::resolvePlaceholders)
        .collect(Collectors.toUnmodifiableSet());
  }

  /** Replay protection: a jti can be inserted once; expired rows are pruned on the way. */
  static ClientAssertionVerifier.JtiStore jtiStore(JdbcClient jdbc) {
    return (jti, expiresAt) -> {
      jdbc.sql("DELETE FROM bank.used_client_assertions WHERE expires_at < now() - interval '1 hour'").update();
      return jdbc.sql("""
              INSERT INTO bank.used_client_assertions (jti, expires_at) VALUES (:jti, :exp)
              ON CONFLICT (jti) DO NOTHING""")
          .param("jti", jti).param("exp", Timestamp.from(expiresAt)).update() == 1;
    };
  }
}
