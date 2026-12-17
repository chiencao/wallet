// nexxo-fp: 76c824a9
package com.walletdemo.oauth;

import com.walletdemo.shared.config.AppProperties;
import com.walletdemo.shared.crypto.Hashing;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Client registry and client authentication ({@code client_secret_basic} or {@code client_secret_post}). */
@Component
public class OAuthClients {

  private final JdbcClient jdbc;
  private final OAuthClient web;

  OAuthClients(JdbcClient jdbc, AppProperties props) {
    this.jdbc = jdbc;
    this.web = new OAuthClient(OAuthClient.WEB_CLIENT_ID, "Wallet", webRedirectUri(props), null, null, null);
  }

  static String webRedirectUri(AppProperties props) {
    return props.baseUrl() + WebAppLoginController.CALLBACK_PATH;
  }

  OAuthClient web() {
    return web;
  }

  Optional<OAuthClient> find(String clientId) {
    if (clientId == null || clientId.isBlank()) {
      return Optional.empty();
    }
    if (web.clientId().equals(clientId)) {
      return Optional.of(web);
    }
    return jdbc.sql("""
            SELECT id, name, seller_user_id, client_id, client_secret_hash, redirect_uri
            FROM wallet.merchants WHERE client_id = :c""")
        .param("c", clientId)
        .query((rs, n) -> new OAuthClient(rs.getString("client_id"), rs.getString("name"),
            rs.getString("redirect_uri"), rs.getString("client_secret_hash"), rs.getObject("id", UUID.class),
            rs.getObject("seller_user_id", UUID.class)))
        .optional();
  }

  /**
   * The merchant client whose credentials the request carries: HTTP Basic {@code client_id:client_secret}
   * (RFC 6749 §2.3.1, form-encoded) or {@code client_id} + {@code client_secret} form fields. Public clients
   * (wallet-web) cannot authenticate here.
   */
  OAuthClient authenticate(HttpServletRequest request) {
    return authenticated(request).orElseThrow(OAuthException::invalidClient);
  }

  Optional<OAuthClient> authenticated(HttpServletRequest request) {
    String id = null;
    String secret = null;
    String header = request.getHeader("Authorization");
    if (header != null && header.regionMatches(true, 0, "Basic ", 0, 6)) {
      try {
        String decoded = new String(Base64.getDecoder().decode(header.substring(6).strip()), StandardCharsets.UTF_8);
        int colon = decoded.indexOf(':');
        if (colon > 0) {
          id = java.net.URLDecoder.decode(decoded.substring(0, colon), StandardCharsets.UTF_8);
          secret = java.net.URLDecoder.decode(decoded.substring(colon + 1), StandardCharsets.UTF_8);
        }
      } catch (IllegalArgumentException e) {
        return Optional.empty();
      }
    } else if (header == null) {
      id = request.getParameter("client_id");
      secret = request.getParameter("client_secret");
    }
    String formId = request.getParameter("client_id");
    if (formId != null && id != null && !formId.equals(id)) {
      return Optional.empty(); // a client_id in the body must name the client that authenticated
    }
    if (id == null || secret == null || secret.isEmpty()) {
      return Optional.empty();
    }
    String presented = Hashing.sha256Hex(secret);
    return find(id).filter(c -> !c.isWeb() && Hashing.constantTimeEquals(c.secretHash(), presented));
  }
}
