// nexxo-fp: f8615b4d
package com.walletdemo.oauth;

import com.walletdemo.auth.AuthService;
import com.walletdemo.auth.AuthService.Session;
import com.walletdemo.shared.config.AppProperties;
import com.walletdemo.shared.crypto.Hashing;
import com.walletdemo.shared.security.AuthCookies;
import com.walletdemo.shared.web.RequestInfo;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.regex.Pattern;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The wallet web app as an OAuth client ("backend for frontend"): its backend runs the code + PKCE flow and keeps the
 * tokens in HttpOnly cookies, so the browser's JavaScript never holds one (IETF OAuth for browser-based apps, BFF).
 * {@code /auth/login} creates {@code state} and the PKCE verifier, keeps them in a short HttpOnly cookie and sends
 * the browser to {@code /oauth2/authorize}; {@code /auth/callback} checks {@code state}, redeems the code with the
 * verifier and sets the session cookies.
 */
@RestController
class WebAppLoginController {

  static final String LOGIN_PATH = "/auth/login";
  static final String CALLBACK_PATH = "/auth/callback";
  static final String TX_COOKIE = "wallet_login";
  private static final Duration TX_TTL = Duration.ofMinutes(10);
  /** Where the app may send the user after sign-in: its own pages only (no open redirect). */
  private static final Pattern RETURN_TO = Pattern.compile("^/wallet/[A-Za-z0-9/_?=&%.-]*$");

  private final AuthorizationService authorization;
  private final AuthService auth;
  private final String redirectUri;
  private final boolean secureCookies;
  private final Duration accessTtl;
  private final Duration refreshTtl;

  WebAppLoginController(AuthorizationService authorization, AuthService auth, AppProperties props) {
    this.authorization = authorization;
    this.auth = auth;
    this.redirectUri = OAuthClients.webRedirectUri(props);
    this.secureCookies = props.security().cookieSecure();
    this.accessTtl = props.security().jwt().accessTtl();
    this.refreshTtl = props.security().jwt().refreshTtl();
  }

  @GetMapping(LOGIN_PATH)
  ResponseEntity<Void> login(@RequestParam(required = false) String returnTo) {
    String target = safeTarget(returnTo);
    String state = Hashing.randomToken(32);
    String verifier = Hashing.randomToken(32); // 43 characters, 256 bits
    String txValue = state + "." + verifier + "." + b64(target);
    String location = "/oauth2/authorize?response_type=code"
        + "&client_id=" + OAuthClient.WEB_CLIENT_ID
        + "&redirect_uri=" + enc(redirectUri)
        + "&scope=" + OAuthClient.WEB_SCOPE
        + "&state=" + state
        + "&code_challenge=" + Pkce.challenge(verifier)
        + "&code_challenge_method=S256";
    return ResponseEntity.status(HttpStatus.FOUND).header(HttpHeaders.LOCATION, location)
        .header(HttpHeaders.SET_COOKIE, txCookie(txValue, TX_TTL).toString())
        .cacheControl(CacheControl.noStore()).build();
  }

  @GetMapping(CALLBACK_PATH)
  ResponseEntity<Void> callback(@RequestParam(required = false) String code,
      @RequestParam(required = false) String state, @RequestParam(required = false) String error,
      @RequestParam(required = false) String iss, HttpServletRequest request) {
    String[] tx = txValue(request);
    if (tx == null || state == null || !Hashing.constantTimeEquals(tx[0], state)) {
      // No sign-in started from this browser, or a forged / stale callback (login CSRF): do not sign in.
      return redirect("/wallet/signin?error=login_expired", null);
    }
    if (!authorization.issuer().equals(iss)) {
      // RFC 9207: the answer must come from our own authorization server (mix-up defence).
      return redirect("/wallet/signin?error=login_failed", null);
    }
    if (error != null || code == null) {
      return redirect("/wallet/signin?error=" + enc(error == null ? "missing_code" : error), null);
    }
    Session session;
    try {
      session = auth.issueSession(authorization.redeemWebCode(code, tx[1], RequestInfo.of(request)));
    } catch (OAuthException e) {
      return redirect("/wallet/signin?error=login_failed", null);
    }
    // Checked again here: the cookie is not signed, so its target is never trusted blindly (no open redirect).
    return redirect(safeTarget(decode(tx[2])), session);
  }

  /** The app's own pages only; anything else becomes {@code /wallet/}. */
  static String safeTarget(String returnTo) {
    return returnTo != null && RETURN_TO.matcher(returnTo).matches() && !returnTo.contains("//")
        ? returnTo : "/wallet/";
  }

  private static String decode(String b64) {
    try {
      return new String(Base64.getUrlDecoder().decode(b64), StandardCharsets.UTF_8);
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  private ResponseEntity<Void> redirect(String location, Session session) {
    var builder = ResponseEntity.status(HttpStatus.FOUND).header(HttpHeaders.LOCATION, location)
        .header(HttpHeaders.SET_COOKIE, txCookie("", Duration.ZERO).toString())
        .cacheControl(CacheControl.noStore());
    if (session != null) {
      builder.header(HttpHeaders.SET_COOKIE,
              AuthCookies.access(session.accessToken(), accessTtl, secureCookies).toString())
          .header(HttpHeaders.SET_COOKIE,
              AuthCookies.refresh(session.refreshToken(), refreshTtl, secureCookies).toString());
    }
    return builder.build();
  }

  /** Lax: the callback is a top-level redirect back from the authorization server. Sent to the callback only. */
  private ResponseCookie txCookie(String value, Duration ttl) {
    return ResponseCookie.from(TX_COOKIE, value).httpOnly(true).secure(secureCookies).sameSite("Lax")
        .path(CALLBACK_PATH).maxAge(ttl).build();
  }

  private static String[] txValue(HttpServletRequest request) {
    if (request.getCookies() == null) {
      return null;
    }
    for (Cookie cookie : request.getCookies()) {
      if (TX_COOKIE.equals(cookie.getName())) {
        String[] parts = cookie.getValue().split("\\.");
        return parts.length == 3 ? parts : null;
      }
    }
    return null;
  }

  private static String b64(String value) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
  }

  private static String enc(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }
}
