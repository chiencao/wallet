// nexxo-fp: 41faf2f4
package com.gadgethub;

import java.time.Clock;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/** Gadget Hub: a separate system (own process, port, database user and secrets), a merchant of the wallet. */
@SpringBootApplication
@EnableConfigurationProperties(ShopProperties.class)
public class ShopApplication {

  public static void main(String[] args) {
    app().run(args);
  }

  /** Config file {@code shop.yml}, not application.yml, so the three apps can also be booted in one test JVM. */
  public static SpringApplication app() {
    var app = new SpringApplication(ShopApplication.class);
    app.setDefaultProperties(Map.of("spring.config.name", "shop"));
    return app;
  }

  /** Inject Clock instead of calling now() so tests can control time. */
  @Bean
  Clock clock() {
    return Clock.systemUTC();
  }
}
