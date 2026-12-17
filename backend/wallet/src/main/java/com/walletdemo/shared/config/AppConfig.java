// nexxo-fp: ad8b09bc
package com.walletdemo.shared.config;

import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(AppProperties.class)
public class AppConfig {

  /** Inject Clock instead of calling now() so tests can control time. */
  @Bean
  Clock clock() {
    return Clock.systemUTC();
  }
}
