// nexxo-fp: 160378eb
package com.walletdemo.shared.security;

import com.walletdemo.shared.config.AppProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfFilter;

/**
 * RBAC for every entry point (docs/design.md §3). One filter chain per kind of caller:
 * merchant API key, scheduler token, machine endpoints that verify their own signatures, wallet users (JWT cookie),
 * and public web pages. Method security ({@code @PreAuthorize}) and ownership checks add a second layer.
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

  /** Shop backend: Authorization: Bearer sk_... → ROLE_MERCHANT. */
  @Bean
  @Order(1)
  SecurityFilterChain merchantChain(HttpSecurity http, JdbcClient jdbc) throws Exception {
    return http.securityMatcher("/api/merchant/**")
        .csrf(c -> c.disable()) // no cookies: API key in a header
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .addFilterBefore(new MerchantApiKeyFilter(jdbc), AnonymousAuthenticationFilter.class)
        .authorizeHttpRequests(a -> a.anyRequest().hasRole(Roles.MERCHANT))
        .exceptionHandling(e -> e.authenticationEntryPoint(ProblemAuthHandlers.unauthorized())
            .accessDeniedHandler(ProblemAuthHandlers.forbidden()))
        .build();
  }

  /** External scheduler (GitHub Actions cron): Authorization: Bearer <cron token> → ROLE_SCHEDULER. */
  @Bean
  @Order(2)
  SecurityFilterChain internalChain(HttpSecurity http, AppProperties props) throws Exception {
    return http.securityMatcher("/internal/**")
        .csrf(c -> c.disable())
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .addFilterBefore(new CronTokenFilter(props.security().cronToken()), AnonymousAuthenticationFilter.class)
        .authorizeHttpRequests(a -> a.anyRequest().hasRole(Roles.SCHEDULER))
        .exceptionHandling(e -> e.authenticationEntryPoint(ProblemAuthHandlers.unauthorized())
            .accessDeniedHandler(ProblemAuthHandlers.forbidden()))
        .build();
  }

  /**
   * Machine-to-machine endpoints that authenticate in their own module: the bank webhook (HMAC signature, checked by
   * bankintegration) and the bank simulator's OAuth token + API endpoints (client assertion / bank access token,
   * checked by bank). No cookies, so no CSRF.
   */
  @Bean
  @Order(3)
  SecurityFilterChain machineChain(HttpSecurity http) throws Exception {
    return http.securityMatcher("/api/webhooks/**", "/bank/oauth/**", "/bank/api/**")
        .csrf(c -> c.disable())
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(a -> a.anyRequest().permitAll())
        .build();
  }

  /** Wallet users: JWT access token from the HttpOnly cookie (CSRF-checked) or an Authorization header. */
  @Bean
  @Order(4)
  SecurityFilterChain apiChain(HttpSecurity http, JwtDecoder walletJwtDecoder) throws Exception {
    return http.securityMatcher("/api/**")
        .csrf(c -> c.spa()) // XSRF-TOKEN cookie → X-XSRF-TOKEN header; on top of SameSite=Strict cookies
        .addFilterAfter(new AccessCookieFilter(), CsrfFilter.class)
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .oauth2ResourceServer(o -> o
            .jwt(j -> j.decoder(walletJwtDecoder).jwtAuthenticationConverter(rolesConverter()))
            .authenticationEntryPoint(ProblemAuthHandlers.unauthorized())
            .accessDeniedHandler(ProblemAuthHandlers.forbidden()))
        .authorizeHttpRequests(a -> a
            .requestMatchers(HttpMethod.GET, "/api/auth/csrf").permitAll()
            .requestMatchers(HttpMethod.POST, "/api/auth/signup", "/api/auth/login", "/api/auth/refresh",
                "/api/auth/logout").permitAll()
            .requestMatchers("/api/me").authenticated()
            .requestMatchers("/api/admin/**").hasRole(Roles.ADMIN)
            .anyRequest().hasRole(Roles.USER))
        .exceptionHandling(e -> e.authenticationEntryPoint(ProblemAuthHandlers.unauthorized())
            .accessDeniedHandler(ProblemAuthHandlers.forbidden()))
        .build();
  }

  /** Public web: portal, bank and shop pages (Thymeleaf forms carry the CSRF token), wallet SPA files, JWKS, health. */
  @Bean
  @Order(5)
  SecurityFilterChain webChain(HttpSecurity http) throws Exception {
    return http
        .csrf(c -> c.csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse()))
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(a -> a
            .requestMatchers("/actuator/health/**", "/actuator/info").permitAll()
            .requestMatchers("/actuator/**").denyAll()
            .anyRequest().permitAll())
        .headers(h -> h.contentSecurityPolicy(csp -> csp.policyDirectives(
            "default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; frame-ancestors 'none'")))
        .build();
  }

  static JwtAuthenticationConverter rolesConverter() {
    JwtGrantedAuthoritiesConverter authorities = new JwtGrantedAuthoritiesConverter();
    authorities.setAuthoritiesClaimName("roles");
    authorities.setAuthorityPrefix("ROLE_");
    JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
    converter.setJwtGrantedAuthoritiesConverter(authorities);
    return converter;
  }
}
