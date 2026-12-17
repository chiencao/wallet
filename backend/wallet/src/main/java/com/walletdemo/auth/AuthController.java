// nexxo-fp: 173e378d
package com.walletdemo.auth;

import com.walletdemo.auth.AuthService.Session;
import com.walletdemo.auth.Users.UserView;
import com.walletdemo.shared.config.AppProperties;
import com.walletdemo.shared.security.AuthCookies;
import com.walletdemo.shared.security.CurrentUser;
import com.walletdemo.shared.web.ApiException;
import com.walletdemo.shared.web.GlobalExceptionHandler;
import com.walletdemo.shared.web.IpRateLimiter;
import com.walletdemo.shared.web.RequestInfo;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Wallet user auth API (docs/design.md §6). Tokens travel only in HttpOnly cookies, never in response bodies. */
@RestController
class AuthController {

  /** Sign-in attempts per IP per minute (login and sign-up have separate buckets). */
  static final int ATTEMPTS_PER_MINUTE = 10;

  record SignupRequest(String email, String displayName, String password) {}

  record LoginRequest(String email, String password) {}

  record UserResponse(UserView user) {}

  private final AuthService auth;
  private final boolean secureCookies;
  private final Duration accessTtl;
  private final Duration refreshTtl;
  private final IpRateLimiter loginLimiter = new IpRateLimiter(ATTEMPTS_PER_MINUTE);
  private final IpRateLimiter signupLimiter = new IpRateLimiter(ATTEMPTS_PER_MINUTE);

  private final org.springframework.security.oauth2.jwt.JwtDecoder jwtDecoder;

  AuthController(AuthService auth, AppProperties props,
      org.springframework.security.oauth2.jwt.JwtDecoder walletJwtDecoder) {
    this.auth = auth;
    this.jwtDecoder = walletJwtDecoder;
    this.secureCookies = props.security().cookieSecure();
    this.accessTtl = props.security().jwt().accessTtl();
    this.refreshTtl = props.security().jwt().refreshTtl();
  }

  @PostMapping("/api/auth/signup")
  ResponseEntity<?> signup(@RequestBody SignupRequest body, HttpServletRequest request) {
    long wait = signupLimiter.tryAcquire(request.getRemoteAddr());
    if (wait > 0) {
      return tooManyRequests(wait);
    }
    Session session = auth.signup(body.email(), body.displayName(), body.password(), RequestInfo.of(request));
    return withCookies(ResponseEntity.status(HttpStatus.CREATED), session).body(new UserResponse(session.user()));
  }

  @PostMapping("/api/auth/login")
  ResponseEntity<?> login(@RequestBody LoginRequest body, HttpServletRequest request) {
    long wait = loginLimiter.tryAcquire(request.getRemoteAddr());
    if (wait > 0) {
      return tooManyRequests(wait);
    }
    Session session = auth.login(body.email(), body.password(), RequestInfo.of(request));
    return withCookies(ResponseEntity.ok(), session).body(new UserResponse(session.user()));
  }

  @PostMapping("/api/auth/refresh")
  ResponseEntity<?> refresh(@CookieValue(name = AuthCookies.REFRESH, required = false) String refreshToken,
      HttpServletRequest request) {
    try {
      Session session = auth.refresh(refreshToken, RequestInfo.of(request));
      return withCookies(ResponseEntity.status(HttpStatus.NO_CONTENT), session).build();
    } catch (ApiException e) {
      // Dead session: also drop the cookies so the browser stops sending them.
      return ResponseEntity.status(e.status())
          .header(HttpHeaders.SET_COOKIE, AuthCookies.clearAccess(secureCookies).toString())
          .header(HttpHeaders.SET_COOKIE, AuthCookies.clearRefresh(secureCookies).toString())
          .body(problem(e.status(), e.slug(), e.title(), e.getMessage()));
    }
  }

  @PostMapping("/api/auth/logout")
  ResponseEntity<Void> logout(@CookieValue(name = AuthCookies.ACCESS, required = false) String accessToken,
      @CookieValue(name = AuthCookies.REFRESH, required = false) String refreshToken, HttpServletRequest request) {
    // Public on purpose: after 15 idle minutes the access cookie is gone, but the refresh family must still be
    // revoked, or the session silently comes back (found by the independent review). The access token, if still
    // valid, is revoked too; an expired or already-revoked one needs nothing.
    org.springframework.security.oauth2.jwt.Jwt access = null;
    if (accessToken != null && !accessToken.isBlank()) {
      try {
        access = jwtDecoder.decode(accessToken);
      } catch (org.springframework.security.oauth2.jwt.JwtException ignored) {
        // expired, revoked or forged: nothing to revoke
      }
    }
    auth.logout(access, refreshToken, RequestInfo.of(request));
    return ResponseEntity.noContent()
        .header(HttpHeaders.SET_COOKIE, AuthCookies.clearAccess(secureCookies).toString())
        .header(HttpHeaders.SET_COOKIE, AuthCookies.clearRefresh(secureCookies).toString())
        .build();
  }

  @GetMapping("/api/me")
  UserView me(Authentication authentication) {
    return auth.me(CurrentUser.id(authentication));
  }

  private <B extends ResponseEntity.HeadersBuilder<B>> B withCookies(B builder, Session session) {
    return builder
        .header(HttpHeaders.SET_COOKIE, AuthCookies.access(session.accessToken(), accessTtl, secureCookies).toString())
        .header(HttpHeaders.SET_COOKIE,
            AuthCookies.refresh(session.refreshToken(), refreshTtl, secureCookies).toString());
  }

  private static ResponseEntity<ProblemDetail> tooManyRequests(long retryAfterSeconds) {
    return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
        .header(HttpHeaders.RETRY_AFTER, Long.toString(retryAfterSeconds))
        .body(problem(HttpStatus.TOO_MANY_REQUESTS, "rate-limited", "Too many attempts",
            "Too many attempts from your network. Try again in " + retryAfterSeconds + " seconds."));
  }

  private static ProblemDetail problem(HttpStatusCode status, String slug, String title, String detail) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
    problem.setType(GlobalExceptionHandler.type(slug));
    problem.setTitle(title);
    return problem;
  }
}
