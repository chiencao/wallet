// nexxo-fp: 16685a8e
package com.walletdemo.shared.security;

import java.time.Duration;
import org.springframework.http.ResponseCookie;

/**
 * Token cookies: HttpOnly (no JavaScript access, so XSS cannot steal tokens), Secure, SameSite=Strict, narrow paths.
 * The access token is sent only to /api, the refresh token only to /api/auth.
 */
public final class AuthCookies {

  public static final String ACCESS = "access_token";
  public static final String REFRESH = "refresh_token";

  private AuthCookies() {}

  public static ResponseCookie access(String token, Duration ttl, boolean secure) {
    return cookie(ACCESS, token, "/api", ttl, secure);
  }

  public static ResponseCookie refresh(String token, Duration ttl, boolean secure) {
    return cookie(REFRESH, token, "/api/auth", ttl, secure);
  }

  public static ResponseCookie clearAccess(boolean secure) {
    return cookie(ACCESS, "", "/api", Duration.ZERO, secure);
  }

  public static ResponseCookie clearRefresh(boolean secure) {
    return cookie(REFRESH, "", "/api/auth", Duration.ZERO, secure);
  }

  private static ResponseCookie cookie(String name, String value, String path, Duration ttl, boolean secure) {
    return ResponseCookie.from(name, value)
        .httpOnly(true)
        .secure(secure)
        .sameSite("Strict")
        .path(path)
        .maxAge(ttl)
        .build();
  }
}
