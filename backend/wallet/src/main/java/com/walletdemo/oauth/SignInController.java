// nexxo-fp: fa7694b4
package com.walletdemo.oauth;

import com.walletdemo.auth.AuthService;
import com.walletdemo.auth.SsoSessions;
import com.walletdemo.payment.PaymentService;
import com.walletdemo.shared.config.AppProperties;
import com.walletdemo.shared.web.ApiException;
import com.walletdemo.shared.web.GlobalExceptionHandler;
import com.walletdemo.shared.web.IpRateLimiter;
import com.walletdemo.shared.web.RequestInfo;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * JSON API behind the authorization server's pages, which the wallet SPA renders ({@code /wallet/signin},
 * {@code /wallet/signup}, {@code /wallet/consent}). Each call continues one authorization request ({@code req}) and
 * answers with where the browser goes next. CSRF-checked; the sign-in session is the {@code wallet_sso} cookie.
 */
@RestController
public class SignInController {

  /** Sign-in attempts per IP per minute (sign-in and sign-up have separate buckets). */
  public static final int ATTEMPTS_PER_MINUTE = 10;

  record LoginRequest(UUID requestId, String email, String password) {}

  record SignupRequest(UUID requestId, String email, String displayName, String password) {}

  record Next(String redirectUrl) {}

  record Payment(String merchantName, long amountMinor, String currency, String orderRef, String status) {}

  record RequestView(UUID id, String clientName, String signedInAs, String signedInEmail, Payment payment,
      long balanceMinor, String vaNumber, Instant expiresAt) {}

  private final AuthorizationService authorization;
  private final AuthService auth;
  private final SsoSessions ssoSessions;
  private final PaymentService payments;
  private final boolean secureCookies;
  private final IpRateLimiter loginLimiter = new IpRateLimiter(ATTEMPTS_PER_MINUTE);
  private final IpRateLimiter signupLimiter = new IpRateLimiter(ATTEMPTS_PER_MINUTE);

  SignInController(AuthorizationService authorization, AuthService auth, SsoSessions ssoSessions,
      PaymentService payments, AppProperties props) {
    this.authorization = authorization;
    this.auth = auth;
    this.ssoSessions = ssoSessions;
    this.payments = payments;
    this.secureCookies = props.security().cookieSecure();
  }

  @PostMapping("/oauth2/login")
  ResponseEntity<?> login(@RequestBody LoginRequest body, HttpServletRequest request) {
    long wait = loginLimiter.tryAcquire(request.getRemoteAddr());
    if (wait > 0) {
      return tooManyRequests(wait);
    }
    OAuthRequest authRequest = authorization.openRequest(requireId(body.requestId()));
    RequestInfo info = RequestInfo.of(request);
    UUID userId = auth.authenticate(body.email(), body.password(), info);
    return signedIn(ResponseEntity.ok(), userId, authRequest, info);
  }

  @PostMapping("/oauth2/signup")
  ResponseEntity<?> signup(@RequestBody SignupRequest body, HttpServletRequest request) {
    long wait = signupLimiter.tryAcquire(request.getRemoteAddr());
    if (wait > 0) {
      return tooManyRequests(wait);
    }
    OAuthRequest authRequest = authorization.openRequest(requireId(body.requestId()));
    RequestInfo info = RequestInfo.of(request);
    UUID userId = auth.register(body.email(), body.displayName(), body.password(), info);
    return signedIn(ResponseEntity.status(HttpStatus.CREATED), userId, authRequest, info);
  }

  /** The consent page's data: who asks, for which payment, and whether the balance covers it. */
  @GetMapping("/oauth2/requests/{id}")
  RequestView request(@PathVariable UUID id, HttpServletRequest request) {
    UUID userId = signedInUser(request);
    OAuthRequest authRequest = authorization.openRequest(id);
    OAuthClient client = authorization.client(authRequest);
    AuthService.Person person = auth.person(userId);
    Payment payment = null;
    long balance = 0;
    String vaNumber = null;
    if (authRequest.paymentIntentId() != null) {
      var preview = payments.preview(authRequest.paymentIntentId(), userId);
      var intent = preview.intent();
      payment = new Payment(intent.merchantName(), intent.amountMinor(), intent.currency(), intent.orderRef(),
          intent.effectiveStatus(payments.now()));
      balance = preview.balanceMinor();
      vaNumber = preview.vaNumber();
    }
    return new RequestView(authRequest.id(), client.name(), person.displayName(), person.email(), payment, balance,
        vaNumber, authRequest.expiresAt());
  }

  record LoginHint(String loginHint) {}

  /**
   * The sign-in page's pre-filled email: the client's {@code login_hint} (e.g. the shop's "Shopping as" customer). No
   * sign-in needed (the page is before sign-in); only the browser holding the unguessable request id can ask, and it
   * is only a hint: any account can sign in.
   */
  @GetMapping("/oauth2/requests/{id}/login-hint")
  LoginHint loginHint(@PathVariable UUID id) {
    return new LoginHint(authorization.loginHintOf(id).orElse(null));
  }

  @PostMapping("/oauth2/requests/{id}/approve")
  Next approve(@PathVariable UUID id, HttpServletRequest request) {
    signedInUser(request);
    // Approving a payment needs a recent password, not just a live session (the page may have sat open).
    UUID userId = ssoSessions.currentUser(request, SsoSessions.PAYMENT_REAUTH).orElseThrow(() -> new ApiException(
        HttpStatus.UNAUTHORIZED, "reauthentication-required", "Sign in again",
        "For your security, sign in again to approve this payment."));
    return new Next(authorization.approvePayment(id, userId, RequestInfo.of(request)));
  }

  @PostMapping("/oauth2/requests/{id}/deny")
  Next deny(@PathVariable UUID id, HttpServletRequest request) {
    return new Next(authorization.deny(id, signedInUser(request), RequestInfo.of(request)));
  }

  private ResponseEntity<Next> signedIn(ResponseEntity.BodyBuilder builder, UUID userId, OAuthRequest authRequest,
      RequestInfo info) {
    String sso = ssoSessions.start(userId);
    return builder.header(HttpHeaders.SET_COOKIE, SsoSessions.cookie(sso, secureCookies).toString())
        .body(new Next(authorization.nextStep(authRequest, userId, info)));
  }

  private UUID signedInUser(HttpServletRequest request) {
    return ssoSessions.currentUser(request).orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED,
        "not-signed-in", "Not signed in", "Sign in to the wallet first."));
  }

  private static UUID requireId(UUID requestId) {
    if (requestId == null) {
      throw ApiException.badRequest("request-id-required", "requestId is required.");
    }
    return requestId;
  }

  private static ResponseEntity<ProblemDetail> tooManyRequests(long retryAfterSeconds) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS,
        "Too many attempts from your network. Try again in " + retryAfterSeconds + " seconds.");
    problem.setType(GlobalExceptionHandler.type("rate-limited"));
    problem.setTitle("Too many attempts");
    return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
        .header(HttpHeaders.RETRY_AFTER, Long.toString(retryAfterSeconds)).body(problem);
  }
}
