// nexxo-fp: 75263d75
package com.walletdemo.shared.security;

import com.walletdemo.shared.crypto.Hashing;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates the shop backend on /api/merchant/** with {@code Authorization: Bearer sk_...}. Only the SHA-256 of
 * the key is stored; lookup by hash (the hash of a 256-bit random key is not guessable, so no timing concern).
 */
public class MerchantApiKeyFilter extends OncePerRequestFilter {

  private final JdbcClient jdbc;

  public MerchantApiKeyFilter(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String header = request.getHeader("Authorization");
    if (header != null && header.startsWith("Bearer sk_")) {
      String hash = Hashing.sha256Hex(header.substring("Bearer ".length()).strip());
      jdbc.sql("SELECT id, name, seller_user_id FROM wallet.merchants WHERE api_key_hash = :h")
          .param("h", hash)
          .query((rs, n) -> new MerchantPrincipal(rs.getObject("id", UUID.class), rs.getString("name"),
              rs.getObject("seller_user_id", UUID.class)))
          .optional()
          .ifPresent(m -> SecurityContextHolder.getContext().setAuthentication(
              UsernamePasswordAuthenticationToken.authenticated(m, null,
                  List.of(new SimpleGrantedAuthority("ROLE_" + Roles.MERCHANT)))));
    }
    chain.doFilter(request, response);
  }
}
