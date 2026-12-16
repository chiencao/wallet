// nexxo-fp: 4d728422
package com.walletdemo.auth;

import com.walletdemo.shared.security.AuthCookies;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Arrays;
import java.util.Set;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Hides the access-token cookie from the public auth endpoints (signup, login, refresh).
 *
 * <p>Why: the access cookie (path /api) is also sent to these endpoints. AccessCookieFilter turns it into a bearer
 * header, and the resource server rejects an expired, revoked or foreign-key token with 401 <em>even on permitAll
 * URLs</em>. So a browser holding a stale access cookie could not refresh its session or sign in again. These
 * endpoints never need the access token, so it is dropped before Spring Security runs.
 *
 * <p>TODO(lead): this belongs in shared AccessCookieFilter (skip these three paths); then delete this class.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20) // before the Spring Security filter chain (order -100)
class PublicAuthCookieFilter extends OncePerRequestFilter {

  static final Set<String> PUBLIC_AUTH_PATHS = Set.of("/api/auth/signup", "/api/auth/login", "/api/auth/refresh");

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    String path = request.getRequestURI().substring(request.getContextPath().length());
    return !"POST".equals(request.getMethod()) || !PUBLIC_AUTH_PATHS.contains(path);
  }

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    Cookie[] cookies = request.getCookies();
    if (cookies == null || Arrays.stream(cookies).noneMatch(c -> AuthCookies.ACCESS.equals(c.getName()))) {
      chain.doFilter(request, response);
      return;
    }
    Cookie[] kept = Arrays.stream(cookies).filter(c -> !AuthCookies.ACCESS.equals(c.getName())).toArray(Cookie[]::new);
    chain.doFilter(new HttpServletRequestWrapper(request) {
      @Override
      public Cookie[] getCookies() {
        return kept.length == 0 ? null : kept;
      }
    }, response);
  }
}
