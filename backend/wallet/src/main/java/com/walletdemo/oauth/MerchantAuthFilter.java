// nexxo-fp: ac1ee1b1
package com.walletdemo.oauth;

import com.walletdemo.shared.crypto.Hashing;
import com.walletdemo.shared.security.MerchantPrincipal;
import com.walletdemo.shared.security.PaymentGrant;
import com.walletdemo.shared.security.Roles;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates merchant servers on {@code /api/merchant/**}:
 * <ul>
 *   <li>{@code Authorization: Bearer wat_...}: an access token from {@code /oauth2/token} → {@link PaymentGrant}
 *       with authority {@code SCOPE_payment} (only the hash is stored; expired or revoked tokens are ignored);</li>
 *   <li>{@code Authorization: Basic client_id:client_secret} → {@link MerchantPrincipal}, {@code ROLE_MERCHANT}.</li>
 * </ul>
 */
public class MerchantAuthFilter extends OncePerRequestFilter {

  public static final String PAYMENT_AUTHORITY = "SCOPE_" + OAuthClient.PAYMENT_SCOPE;

  private final OAuthClients clients;
  private final JdbcClient jdbc;
  private final Clock clock;

  public MerchantAuthFilter(OAuthClients clients, JdbcClient jdbc, Clock clock) {
    this.clients = clients;
    this.jdbc = jdbc;
    this.clock = clock;
  }

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String header = request.getHeader("Authorization");
    if (header != null && header.startsWith("Bearer " + AuthorizationService.ACCESS_TOKEN_PREFIX)) {
      String hash = Hashing.sha256Hex(header.substring("Bearer ".length()).strip());
      jdbc.sql("""
              SELECT r.client_id, m.id AS merchant_id, r.user_id, r.payment_intent_id
              FROM wallet.oauth_access_tokens t
              JOIN wallet.oauth_requests r ON r.id = t.request_id
              JOIN wallet.merchants m ON m.client_id = r.client_id
              WHERE t.token_hash = :h AND t.revoked_at IS NULL AND t.expires_at > :now""")
          .param("h", hash).param("now", Timestamp.from(clock.instant()))
          .query((rs, n) -> new PaymentGrant(rs.getString("client_id"), rs.getObject("merchant_id", UUID.class),
              rs.getObject("user_id", UUID.class), rs.getObject("payment_intent_id", UUID.class)))
          .optional()
          .ifPresent(grant -> authenticate(grant, PAYMENT_AUTHORITY));
    } else if (header != null && header.regionMatches(true, 0, "Basic ", 0, 6)) {
      clients.authenticated(request).ifPresent(client -> authenticate(
          new MerchantPrincipal(client.merchantId(), client.name(), client.sellerUserId()), "ROLE_" + Roles.MERCHANT));
    }
    chain.doFilter(request, response);
  }

  private static void authenticate(Object principal, String authority) {
    SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
        principal, null, List.of(new SimpleGrantedAuthority(authority))));
  }
}
