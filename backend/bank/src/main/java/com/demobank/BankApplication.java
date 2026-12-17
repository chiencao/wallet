// nexxo-fp: 9a7ced5b
package com.demobank;

import java.time.Clock;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/** Demo Bank: a separate system (own process, port, database user and secrets) that the wallet integrates with. */
@SpringBootApplication
@EnableConfigurationProperties(BankProperties.class)
public class BankApplication {

  public static void main(String[] args) {
    app().run(args);
  }

  /** Config file {@code bank.yml}, not application.yml, so the three apps can also be booted in one test JVM. */
  public static SpringApplication app() {
    var app = new SpringApplication(BankApplication.class);
    app.setDefaultProperties(Map.of("spring.config.name", "bank"));
    return app;
  }

  /** Inject Clock instead of calling now() so tests can control time. */
  @Bean
  Clock clock() {
    return Clock.systemUTC();
  }
}
