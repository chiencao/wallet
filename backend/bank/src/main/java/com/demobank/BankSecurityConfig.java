// nexxo-fp: 2c39816f
package com.demobank;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;

/**
 * Two kinds of callers. API clients (the wallet) call {@code /oauth/token} and {@code /api/**}: no cookies, so no CSRF;
 * those endpoints check the client assertion / bank access token themselves (ClientAssertionVerifier,
 * BankAccessTokens). Browsers use the top-up page: a cookie-based CSRF token on every form.
 */
@Configuration
class BankSecurityConfig {

  /**
   * Own cookie name: locally all three systems run on localhost (different ports), and browsers share cookies by
   * host, not by port. With the default name, the bank's and the shop's CSRF cookies would overwrite each other.
   */
  static final String CSRF_COOKIE = "BANK-XSRF-TOKEN";

  @Bean
  @Order(1)
  SecurityFilterChain apiChain(HttpSecurity http) throws Exception {
    return http.securityMatcher("/oauth/**", "/api/**")
        .csrf(c -> c.disable())
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(a -> a.anyRequest().permitAll())
        .build();
  }

  @Bean
  @Order(2)
  SecurityFilterChain webChain(HttpSecurity http) throws Exception {
    var csrf = CookieCsrfTokenRepository.withHttpOnlyFalse();
    csrf.setCookieName(CSRF_COOKIE);
    return http
        .csrf(c -> c.csrfTokenRepository(csrf))
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(a -> a
            .requestMatchers("/actuator/health/**", "/actuator/info").permitAll()
            .requestMatchers("/actuator/**").denyAll()
            .anyRequest().permitAll())
        .headers(h -> h.contentSecurityPolicy(csp -> csp.policyDirectives(
            "default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; frame-ancestors 'none'")))
        .build();
  }
}
