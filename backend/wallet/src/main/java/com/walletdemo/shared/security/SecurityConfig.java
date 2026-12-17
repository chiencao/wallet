// nexxo-fp: c9642cfd
package com.walletdemo.shared.security;

import com.walletdemo.oauth.MerchantAuthFilter;
import com.walletdemo.oauth.OAuthClients;
import com.walletdemo.shared.config.AppProperties;
import java.time.Clock;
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
 * merchant (OAuth token or client secret), scheduler token, authorization server, machine endpoints that verify their own signatures, wallet users (JWT cookie),
 * and public web pages. Method security ({@code @PreAuthorize}) and ownership checks add a second layer.
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

  /**
   * Merchant servers: an OAuth access token for one approved payment (charges) or the client credentials (status).
   */
  @Bean
  @Order(1)
  SecurityFilterChain merchantChain(HttpSecurity http, JdbcClient jdbc, OAuthClients clients, Clock clock)
      throws Exception {
    return http.securityMatcher("/api/merchant/**")
        .csrf(c -> c.disable()) // no cookies: API key in a header
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .addFilterBefore(new MerchantAuthFilter(clients, jdbc, clock), AnonymousAuthenticationFilter.class)
        .authorizeHttpRequests(a -> a
            .requestMatchers(HttpMethod.POST, "/api/merchant/v1/charges")
            .hasAuthority(MerchantAuthFilter.PAYMENT_AUTHORITY)
            .anyRequest().hasRole(Roles.MERCHANT))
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
   * The bank's webhook (another company calling in): authenticated by its HMAC signature, checked in
   * bankintegration. No cookies, so no CSRF.
   */
  @Bean
  @Order(3)
  SecurityFilterChain machineChain(HttpSecurity http) throws Exception {
    return http.securityMatcher("/api/webhooks/**")
        .csrf(c -> c.disable())
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(a -> a.anyRequest().permitAll())
        .build();
  }

  /**
   * The authorization server and the web app's sign-in redirects. {@code /oauth2/token} and {@code /oauth2/par}
   * are server-to-server (client secret, no cookies): no CSRF. The sign-in, sign-up and consent calls come from the
   * wallet's pages with the {@code wallet_sso} cookie: CSRF-checked like the rest of the API.
   */
  @Bean
  @Order(4)
  SecurityFilterChain oauthChain(HttpSecurity http) throws Exception {
    return http.securityMatcher("/oauth2/**", "/auth/**", "/.well-known/oauth-authorization-server")
        .csrf(c -> c.spa().ignoringRequestMatchers("/oauth2/token", "/oauth2/par"))
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(a -> a.anyRequest().permitAll())
        .exceptionHandling(e -> e.authenticationEntryPoint(ProblemAuthHandlers.unauthorized())
            .accessDeniedHandler(ProblemAuthHandlers.forbidden()))
        .build();
  }

  /** Wallet users: JWT access token from the HttpOnly cookie (CSRF-checked) or an Authorization header. */
  @Bean
  @Order(5)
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
            .requestMatchers(HttpMethod.GET, "/api/auth/csrf", "/api/config").permitAll()
            .requestMatchers(HttpMethod.POST, "/api/auth/refresh", "/api/auth/logout").permitAll()
            .requestMatchers("/api/me").authenticated()
            .requestMatchers("/api/admin/**").hasRole(Roles.ADMIN)
            .anyRequest().hasRole(Roles.USER))
        .exceptionHandling(e -> e.authenticationEntryPoint(ProblemAuthHandlers.unauthorized())
            .accessDeniedHandler(ProblemAuthHandlers.forbidden()))
        .build();
  }

  /** Public web: wallet SPA files, JWKS, health. */
  @Bean
  @Order(6)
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
