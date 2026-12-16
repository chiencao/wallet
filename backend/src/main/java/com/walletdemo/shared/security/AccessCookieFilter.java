// nexxo-fp: ce2f3dbf
package com.walletdemo.shared.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collections;
import java.util.Enumeration;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.WebUtils;

/**
 * Turns the access-token cookie into an {@code Authorization: Bearer} header for the resource server.
 *
 * <p>Why a filter instead of a cookie-reading BearerTokenResolver: Spring Security's resource server disables CSRF
 * for requests in which its resolver finds a token (correct for real bearer headers, which browsers never send by
 * themselves). A cookie IS sent by the browser automatically, so cookie requests must keep CSRF protection. This
 * filter runs after the CsrfFilter, so CSRF is checked on the original request first.
 */
public class AccessCookieFilter extends OncePerRequestFilter {

  /** Public auth endpoints never need the access token; a stale one must not block sign-in or refresh. */
  private static final java.util.Set<String> PUBLIC_AUTH_PATHS =
      java.util.Set.of("/api/auth/signup", "/api/auth/login", "/api/auth/refresh", "/api/auth/logout");

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    String path = request.getRequestURI().substring(request.getContextPath().length());
    return "POST".equals(request.getMethod()) && PUBLIC_AUTH_PATHS.contains(path);
  }

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    var cookie = WebUtils.getCookie(request, AuthCookies.ACCESS);
    if (request.getHeader("Authorization") != null || cookie == null || cookie.getValue().isBlank()) {
      chain.doFilter(request, response);
      return;
    }
    String bearer = "Bearer " + cookie.getValue();
    chain.doFilter(new HttpServletRequestWrapper(request) {
      @Override
      public String getHeader(String name) {
        return "Authorization".equalsIgnoreCase(name) ? bearer : super.getHeader(name);
      }

      @Override
      public Enumeration<String> getHeaders(String name) {
        return "Authorization".equalsIgnoreCase(name)
            ? Collections.enumeration(java.util.List.of(bearer)) : super.getHeaders(name);
      }
    }, response);
  }
}
