// nexxo-fp: 8376acc5
package com.walletdemo;

import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** The wallet: one of three separate systems (wallet, bank, shop), each its own app, port, database user and secrets. */
@SpringBootApplication
public class WalletPlatformApplication {

  public static void main(String[] args) {
    app().run(args);
  }

  /** Config file {@code wallet.yml}, not application.yml, so the three apps can also be booted in one test JVM. */
  public static SpringApplication app() {
    var app = new SpringApplication(WalletPlatformApplication.class);
    app.setDefaultProperties(Map.of("spring.config.name", "wallet"));
    return app;
  }
}
