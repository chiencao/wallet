// nexxo-fp: 27743e4b
package com.walletdemo.shared.config;

import com.walletdemo.shared.crypto.Hashing;
import java.util.Map;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationInitializer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * The wallet's Flyway, defined here (not by Spring Boot's auto-configuration) because the seed migration needs values
 * computed at startup: the Argon2id hash of the demo password, and the seeded merchant's client secret hash and return URL
 * prefix. All SQL in the app is schema-qualified ({@code wallet.accounts}).
 */
@Configuration
public class FlywayConfig {

  private static final Pattern SHA256_HEX = Pattern.compile("^[0-9a-f]{64}$");

  @Bean
  Flyway walletFlyway(DataSource dataSource, AppProperties props, PasswordEncoder passwordEncoder) {
    String configured = props.seedMerchant().clientSecretSha256();
    String merchantKeyHash = configured != null && SHA256_HEX.matcher(configured.strip()).matches()
        ? configured.strip()
        : Hashing.sha256Hex(Hashing.randomToken(32)); // no secret configured: nobody can use the seeded merchant
    return Flyway.configure()
        .dataSource(dataSource)
        .schemas("wallet")
        .createSchemas(true)
        .locations("classpath:db/migration/wallet")
        .placeholders(Map.of(
            "demoPasswordHash", passwordEncoder.encode(props.demo().password()),
            "merchantApiKeyHash", merchantKeyHash,
            "shopReturnUrlPrefix", props.seedMerchant().returnUrlPrefix()))
        .load();
  }

  @Bean
  FlywayMigrationInitializer walletFlywayInitializer(Flyway walletFlyway) {
    return new FlywayMigrationInitializer(walletFlyway);
  }
}
