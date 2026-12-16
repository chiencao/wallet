// nexxo-fp: 39386177
package com.walletdemo.bank;

import com.walletdemo.shared.config.AppProperties;
import com.walletdemo.shared.crypto.Keys;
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

  static final String TOKEN_PATH = "/bank/oauth/token";

  @Bean
  ClientAssertionVerifier clientAssertionVerifier(AppProperties props, Environment env, JdbcClient jdbc, Clock clock) {
    Map<String, ClientAssertionVerifier.RegisteredClient> clients = new HashMap<>();
    props.bankSim().clients().forEach((id, c) -> clients.put(id, new ClientAssertionVerifier.RegisteredClient(
        Keys.ecPublicKey(c.publicKey(), "app.bank-sim.clients." + id + ".public-key"),
        new LinkedHashSet<>(Arrays.asList(c.scopes().trim().split("[\\s,]+"))))));
    return new ClientAssertionVerifier(clients, () -> acceptedAudiences(props, env), jtiStore(jdbc), clock);
  }

  @Bean
  BankAccessTokens bankAccessTokens(AppProperties props, Clock clock) {
    var sim = props.bankSim();
    return new BankAccessTokens(
        Keys.ecPrivateKey(sim.tokenSigningPrivateKey(), "app.bank-sim.token-signing-private-key"),
        Keys.ecPublicKey(sim.tokenSigningPublicKey(), "app.bank-sim.token-signing-public-key"),
        clock);
  }

  /**
   * The token endpoint's own URL, as clients may know it. The same app is reachable by a public URL (browser, proxy)
   * and an internal URL (module-to-module calls), so the bank accepts the token URL under either, plus the bank URL the
   * wallet is configured with (in one deployment that is the bank's internal URL). The Host header of the request is
   * deliberately not used: it is client-controlled. Resolved per call so tests can use ${local.server.port}.
   */
  static Set<String> acceptedAudiences(AppProperties props, Environment env) {
    return Stream.of(props.baseUrl() + TOKEN_PATH, props.internalBaseUrl() + TOKEN_PATH,
            props.bank().baseUrl() + "/oauth/token")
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
