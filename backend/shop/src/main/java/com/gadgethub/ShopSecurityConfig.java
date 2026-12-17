// nexxo-fp: d86ef5b3
package com.gadgethub;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;

/** Public shop pages; the checkout form carries a CSRF token. */
@Configuration
class ShopSecurityConfig {

  /**
   * Own cookie name: locally all three systems run on localhost (different ports), and browsers share cookies by
   * host, not by port. With the default name, the shop's and the bank's CSRF cookies would overwrite each other.
   */
  static final String CSRF_COOKIE = "SHOP-XSRF-TOKEN";

  @Bean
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
