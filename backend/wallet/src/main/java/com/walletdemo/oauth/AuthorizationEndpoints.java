// nexxo-fp: 21e1fc38
package com.walletdemo.oauth;

import com.walletdemo.auth.SsoSessions;
import com.walletdemo.shared.web.GlobalExceptionHandler;
import com.walletdemo.shared.web.IpRateLimiter;
import com.walletdemo.shared.web.RequestInfo;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Authorization server endpoints (docs/design.md §3, §6): {@code /oauth2/par} and {@code /oauth2/token} are called
 * by merchant servers (client secret, no cookies, no CSRF); {@code /oauth2/authorize} is a browser navigation.
 */
@RestController
class AuthorizationEndpoints {

  private final AuthorizationService authorization;
  private final OAuthClients clients;
  private final SsoSessions ssoSessions;
  /** Each authorization request writes a row: bound how many one IP can create. */
  private final IpRateLimiter authorizeLimiter = new IpRateLimiter(AUTHORIZE_PER_MINUTE);

  static final int AUTHORIZE_PER_MINUTE = 120;

  AuthorizationEndpoints(AuthorizationService authorization, OAuthClients clients, SsoSessions ssoSessions) {
    this.authorization = authorization;
    this.clients = clients;
    this.ssoSessions = ssoSessions;
  }

  /** RFC 8414 metadata, so a client can discover the endpoints. */
  @GetMapping("/.well-known/oauth-authorization-server")
  Map<String, Object> metadata() {
    String issuer = authorization.issuer();
    var body = new LinkedHashMap<String, Object>();
    body.put("issuer", issuer);
    body.put("authorization_endpoint", issuer + "/oauth2/authorize");
    body.put("token_endpoint", issuer + "/oauth2/token");
    body.put("pushed_authorization_request_endpoint", issuer + "/oauth2/par");
    body.put("response_types_supported", List.of("code"));
    body.put("grant_types_supported", List.of("authorization_code"));
    body.put("code_challenge_methods_supported", List.of("S256"));
    body.put("token_endpoint_auth_methods_supported", List.of("client_secret_basic", "client_secret_post"));
    body.put("authorization_details_types_supported", List.of("payment"));
    body.put("authorization_response_iss_parameter_supported", true);
    body.put("scopes_supported", List.of(OAuthClient.WEB_SCOPE, OAuthClient.PAYMENT_SCOPE));
    return body;
  }

  /** Pushed authorization request (RFC 9126): the merchant's server sends the payment; 201 {request_uri}. */
  @PostMapping(path = "/oauth2/par", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
  ResponseEntity<Map<String, Object>> par(@RequestParam MultiValueMap<String, String> form,
      @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey, HttpServletRequest request) {
    OAuthClient client = clients.authenticate(request);
    var pushed = authorization.push(client, form, idempotencyKey, RequestInfo.of(request));
    return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
        .body(Map.of("request_uri", pushed.requestUri(), "expires_in", pushed.expiresIn(),
            "payment_id", pushed.paymentId().toString()));
  }

  @PostMapping(path = "/oauth2/token", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
  ResponseEntity<Map<String, Object>> token(@RequestParam MultiValueMap<String, String> form,
      HttpServletRequest request) {
    OAuthClient client = clients.authenticate(request);
    return ResponseEntity.ok().cacheControl(CacheControl.noStore())
        .body(authorization.token(client, form, RequestInfo.of(request)));
  }

  /**
   * Browser arrives from a client. Signed in at the wallet already ({@code wallet_sso}) → straight to the next step;
   * else → the sign-in page, which continues the same request. A payment needs a recent sign-in
   * ({@link SsoSessions#PAYMENT_REAUTH}): an older session must type the password again (like OIDC {@code max_age}).
   */
  @GetMapping("/oauth2/authorize")
  ResponseEntity<?> authorize(@RequestParam MultiValueMap<String, String> params, HttpServletRequest request) {
    long wait = authorizeLimiter.tryAcquire(request.getRemoteAddr());
    if (wait > 0) {
      return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).header(HttpHeaders.RETRY_AFTER, Long.toString(wait))
          .build();
    }
    OAuthRequest authRequest = authorization.authorizationRequest(params);
    UUID userId = authorization.client(authRequest).isWeb()
        ? ssoSessions.currentUser(request).orElse(null)
        : ssoSessions.currentUser(request, SsoSessions.PAYMENT_REAUTH).orElse(null);
    String location = userId == null
        ? "/wallet/signin?req=" + authRequest.id()
        : authorization.nextStep(authRequest, userId, RequestInfo.of(request));
    return found(location);
  }

  @ExceptionHandler(AuthorizeException.class)
  ResponseEntity<?> authorizeError(AuthorizeException e) {
    if (e.redirectUri() == null) {
      ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
      problem.setType(GlobalExceptionHandler.type("oauth-" + e.error().replace('_', '-')));
      problem.setTitle("Cannot continue to the wallet");
      return ResponseEntity.badRequest().contentType(MediaType.APPLICATION_PROBLEM_JSON).body(problem);
    }
    StringBuilder url = new StringBuilder(e.redirectUri()).append("?error=").append(enc(e.error()))
        .append("&error_description=").append(enc(e.getMessage()));
    if (e.state() != null) {
      url.append("&state=").append(enc(e.state()));
    }
    url.append("&iss=").append(enc(authorization.issuer()));
    return found(url.toString());
  }

  @ExceptionHandler(OAuthException.class)
  ResponseEntity<Map<String, String>> oauthError(OAuthException e) {
    var builder = ResponseEntity.status(e.status()).cacheControl(CacheControl.noStore());
    if (e.status() == HttpStatus.UNAUTHORIZED) {
      builder.header(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"wallet\"");
    }
    return builder.body(Map.of("error", e.error(), "error_description", e.getMessage()));
  }

  private static ResponseEntity<Void> found(String location) {
    return ResponseEntity.status(HttpStatus.FOUND).header(HttpHeaders.LOCATION, location)
        .cacheControl(CacheControl.noStore()).build();
  }

  private static String enc(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }
}
