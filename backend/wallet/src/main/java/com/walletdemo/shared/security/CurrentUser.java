// nexxo-fp: c2dfb360
package com.walletdemo.shared.security;

import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/** Reads the signed-in wallet user from the JWT. */
public final class CurrentUser {

  private CurrentUser() {}

  public static UUID id(Authentication authentication) {
    return UUID.fromString(jwt(authentication).getSubject());
  }

  public static Jwt jwt(Authentication authentication) {
    if (authentication instanceof JwtAuthenticationToken token) {
      return token.getToken();
    }
    throw new IllegalStateException("not a wallet user authentication");
  }

  public static boolean isAdmin(Authentication authentication) {
    return authentication.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_" + Roles.ADMIN));
  }
}
