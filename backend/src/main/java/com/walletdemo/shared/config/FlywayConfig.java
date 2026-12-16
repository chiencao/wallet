// nexxo-fp: bb3a9bb6
package com.walletdemo.shared.config;

import com.walletdemo.shared.crypto.Hashing;
import java.util.Map;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationInitializer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * One Flyway instance per schema, each with its own history table and migration folder, so the modules (and the agents
 * building them) never collide on version numbers. Spring Boot runs every Flyway bean before JDBC beans are used.
 * All SQL in the app must be schema-qualified ({@code wallet.accounts}, {@code bank.transfers}, {@code shop.orders}).
 */
@Configuration
public class FlywayConfig {

  @Bean
  Flyway walletFlyway(DataSource dataSource, AppProperties props, PasswordEncoder passwordEncoder) {
    String merchantKey = props.shop().merchantApiKey();
    String merchantKeyHash = merchantKey == null || merchantKey.isBlank()
        ? Hashing.sha256Hex(Hashing.randomToken(32)) // no key configured: nobody can use the seeded merchant
        : Hashing.sha256Hex(merchantKey);
    return flyway(dataSource, "wallet", Map.of(
        "demoPasswordHash", passwordEncoder.encode(props.demo().password()),
        "merchantApiKeyHash", merchantKeyHash,
        "shopReturnUrlPrefix", props.baseUrl() + "/shop/"));
  }

  @Bean
  Flyway bankFlyway(DataSource dataSource) {
    return flyway(dataSource, "bank", Map.of());
  }

  @Bean
  Flyway shopFlyway(DataSource dataSource) {
    return flyway(dataSource, "shop", Map.of());
  }

  @Bean
  FlywayMigrationInitializer walletFlywayInitializer(Flyway walletFlyway) {
    return new FlywayMigrationInitializer(walletFlyway);
  }

  @Bean
  FlywayMigrationInitializer bankFlywayInitializer(Flyway bankFlyway) {
    return new FlywayMigrationInitializer(bankFlyway);
  }

  @Bean
  FlywayMigrationInitializer shopFlywayInitializer(Flyway shopFlyway) {
    return new FlywayMigrationInitializer(shopFlyway);
  }

  private static Flyway flyway(DataSource dataSource, String schema, Map<String, String> placeholders) {
    return Flyway.configure()
        .dataSource(dataSource)
        .schemas(schema)
        .createSchemas(true)
        .locations("classpath:db/migration/" + schema)
        .placeholders(placeholders)
        .load();
  }
}
