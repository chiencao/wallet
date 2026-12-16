// nexxo-fp: 8f39e7ea
package com.walletdemo.shared.security;

import com.walletdemo.shared.crypto.Hashing;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/** Authenticates the external scheduler (GitHub Actions) on /internal/** with a shared bearer token. */
public class CronTokenFilter extends OncePerRequestFilter {

  private final String expected;

  public CronTokenFilter(String expected) {
    this.expected = expected;
  }

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String header = request.getHeader("Authorization");
    if (expected != null && !expected.isBlank() && header != null && header.startsWith("Bearer ")
        && Hashing.constantTimeEquals(header.substring(7).strip(), expected)) {
      SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
          "scheduler", null, List.of(new SimpleGrantedAuthority("ROLE_" + Roles.SCHEDULER))));
    }
    chain.doFilter(request, response);
  }
}
