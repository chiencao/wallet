// nexxo-fp: 191ba445
package com.walletdemo.oauth;

import com.walletdemo.ledger.AuditLog;
import com.walletdemo.ledger.AuditLog.ActorType;
import com.walletdemo.payment.PaymentIntent;
import com.walletdemo.payment.PaymentService;
import com.walletdemo.payment.PaymentService.CreateIntent;
import com.walletdemo.shared.config.AppProperties;
import com.walletdemo.shared.crypto.Hashing;
import com.walletdemo.shared.security.MerchantPrincipal;
import com.walletdemo.shared.web.ApiException;
import com.walletdemo.shared.web.RequestInfo;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.MultiValueMap;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The wallet's OAuth 2 authorization server (docs/design.md §3): authorization code + PKCE (S256, required for every
 * client), pushed authorization requests (RFC 9126) required for merchants, the payment itself carried as
 * {@code authorization_details} (RFC 9396), codes valid 60 s and once, merchant access tokens valid 5 min and bound
 * to one payment.
 */
@Service
public class AuthorizationService {

  static final String REQUEST_URI_PREFIX = "urn:ietf:params:oauth:request_uri:";
  static final Duration WEB_REQUEST_TTL = Duration.ofMinutes(10);
  static final Duration CODE_TTL = Duration.ofSeconds(60);
  static final Duration ACCESS_TOKEN_TTL = Duration.ofMinutes(5);
  static final String ACCESS_TOKEN_PREFIX = "wat_";
  private static final int STATE_MAX = 200;

  private final OAuthClients clients;
  private final OAuthRequests requests;
  private final PaymentService payments;
  private final AuditLog audit;
  private final TransactionTemplate tx;
  private final ObjectMapper json;
  private final Clock clock;
  private final String issuer;

  AuthorizationService(OAuthClients clients, OAuthRequests requests, PaymentService payments, AuditLog audit,
      TransactionTemplate tx, ObjectMapper json, Clock clock, AppProperties props) {
    this.clients = clients;
    this.requests = requests;
    this.payments = payments;
    this.audit = audit;
    this.tx = tx;
    this.json = json;
    this.clock = clock;
    this.issuer = props.baseUrl();
  }

  String issuer() {
    return issuer;
  }

  // ------------------------------------------------------------------------------------------ PAR (merchants)

  /** Result of a pushed authorization request: the {@code request_uri} the browser takes to /oauth2/authorize. */
  record Pushed(String requestUri, long expiresIn, UUID paymentId) {}

  /**
   * Validates a merchant's authorization request, creates its payment intent (idempotent on the
   * {@code Idempotency-Key}) and stores the request, in one transaction. The browser never carries the amount, so it
   * cannot change it. A replay must repeat the same parameters (amount, order, state, PKCE challenge); it returns the
   * same request while that is still open.
   */
  Pushed push(OAuthClient client, MultiValueMap<String, String> form, String idempotencyKey, RequestInfo info) {
    require("code".equals(form.getFirst("response_type")), "response_type must be code.");
    require(client.redirectUri().equals(form.getFirst("redirect_uri")),
        "redirect_uri must be the client's registered redirect URI.");
    require(client.scope().equals(form.getFirst("scope")), "scope must be " + client.scope() + ".");
    String state = form.getFirst("state");
    require(state != null && !state.isBlank() && state.length() <= STATE_MAX, "state is required (at most 200).");
    require("S256".equals(form.getFirst("code_challenge_method")), "code_challenge_method must be S256.");
    String challenge = form.getFirst("code_challenge");
    require(Pkce.isValidChallenge(challenge), "code_challenge must be BASE64URL(SHA-256(code_verifier)).");
    PaymentDetail payment = paymentDetail(form.getFirst("authorization_details"));

    var merchant = new MerchantPrincipal(client.merchantId(), client.name(), client.sellerUserId());
    return tx.execute(s -> {
      PaymentIntent intent;
      try {
        intent = payments.create(merchant, idempotencyKey,
            new CreateIntent(payment.amountMinor(), payment.currency(), payment.orderRef(), client.redirectUri()), info)
            .intent();
      } catch (ApiException e) { // invalid amount / currency / order ref, Idempotency-Key missing or reused
        throw new OAuthException(HttpStatus.BAD_REQUEST, e.slug().startsWith("idempotency")
            ? "invalid_request" : "invalid_authorization_details", e.getMessage());
      }
      Instant now = clock.instant();
      requests.insert(UUID.randomUUID(), client.clientId(), client.redirectUri(), client.scope(), state, challenge,
          intent.id(), intent.expiresAt(), now);
      OAuthRequest request = requests.findByPaymentIntent(intent.id()).orElseThrow();
      if (!request.state().equals(state) || !request.codeChallenge().equals(challenge)) {
        throw OAuthException.invalidRequest(
            "This Idempotency-Key was used with another state or code_challenge: retry with the same parameters.");
      }
      if (!request.isOpenAt(now)) {
        throw OAuthException.invalidRequest("This payment request was already answered or has expired.");
      }
      String loginHint = loginHint(form.getFirst("login_hint"));
      if (loginHint != null) {
        requests.setLoginHint(request.id(), loginHint);
      }
      long expiresIn = Math.max(0, Duration.between(now, request.expiresAt()).toSeconds());
      return new Pushed(REQUEST_URI_PREFIX + request.id(), expiresIn, intent.id());
    });
  }

  /** An email-shaped hint (OIDC {@code login_hint}), else none: a hint is never an error. */
  private static String loginHint(String raw) {
    if (raw == null) {
      return null;
    }
    String hint = raw.strip().toLowerCase(java.util.Locale.ROOT);
    return hint.length() <= 254 && hint.matches("^[^@\\s]{1,64}@[^@\\s]+\\.[^@\\s]+$") ? hint : null;
  }

  /** The email the sign-in page pre-fills for an open request (from the client's {@code login_hint}), if any. */
  Optional<String> loginHintOf(UUID requestId) {
    return requests.find(requestId).filter(r -> r.isOpenAt(clock.instant()))
        .flatMap(r -> requests.loginHint(r.id()));
  }

  private record PaymentDetail(Number amountMinor, String currency, String orderRef) {}

  /** {@code [{"type":"payment","amount_minor":2599,"currency":"USD","order_ref":"GH-..."}]}, exactly one entry. */
  private PaymentDetail paymentDetail(String raw) {
    require(raw != null && !raw.isBlank(), "authorization_details is required.");
    JsonNode root;
    try {
      root = json.readTree(raw);
    } catch (RuntimeException e) {
      throw new OAuthException(HttpStatus.BAD_REQUEST, "invalid_authorization_details", "Not valid JSON.");
    }
    if (root == null || !root.isArray() || root.size() != 1 || !"payment".equals(root.get(0).path("type").asString(""))) {
      throw new OAuthException(HttpStatus.BAD_REQUEST, "invalid_authorization_details",
          "Expected one entry of type payment.");
    }
    JsonNode detail = root.get(0);
    JsonNode amount = detail.path("amount_minor");
    Number amountMinor = amount.isIntegralNumber() ? amount.numberValue() : Double.valueOf(amount.asDouble(0));
    return new PaymentDetail(amountMinor, detail.path("currency").asString(null),
        detail.path("order_ref").asString(null));
  }

  private static void require(boolean condition, String description) {
    if (!condition) {
      throw OAuthException.invalidRequest(description);
    }
  }

  // ------------------------------------------------------------------------------------------ /oauth2/authorize

  /** The request a browser arrived with: a pushed one ({@code request_uri}) or the web app's front-channel one. */
  OAuthRequest authorizationRequest(MultiValueMap<String, String> params) {
    OAuthClient client = clients.find(params.getFirst("client_id"))
        .orElseThrow(() -> AuthorizeException.shown("invalid_client", "Unknown client_id."));
    Instant now = clock.instant();
    String requestUri = params.getFirst("request_uri");
    if (requestUri != null) {
      OAuthRequest request = parseRequestUri(requestUri)
          .flatMap(requests::find)
          .filter(r -> r.clientId().equals(client.clientId()))
          .orElseThrow(() -> AuthorizeException.shown("invalid_request_uri", "Unknown request_uri."));
      if (!request.isOpenAt(now)) {
        throw AuthorizeException.shown("invalid_request_uri",
            "This payment request was already answered or has expired. Go back to the shop and check out again.");
      }
      return request;
    }
    if (!client.isWeb()) {
      throw AuthorizeException.shown("invalid_request", "This client must use a pushed authorization request.");
    }
    String redirectUri = params.getFirst("redirect_uri");
    if (!client.redirectUri().equals(redirectUri)) {
      throw AuthorizeException.shown("invalid_request", "redirect_uri does not match the registered one.");
    }
    String state = params.getFirst("state");
    if (state == null || state.isBlank() || state.length() > STATE_MAX) {
      throw new AuthorizeException("invalid_request", "state is required.", redirectUri, null);
    }
    if (!"code".equals(params.getFirst("response_type"))) {
      throw new AuthorizeException("unsupported_response_type", "Only response_type=code.", redirectUri, state);
    }
    String challenge = params.getFirst("code_challenge");
    if (!"S256".equals(params.getFirst("code_challenge_method")) || !Pkce.isValidChallenge(challenge)) {
      throw new AuthorizeException("invalid_request", "PKCE with code_challenge_method=S256 is required.",
          redirectUri, state);
    }
    String scope = params.getFirst("scope");
    if (scope != null && !scope.isBlank() && !client.scope().equals(scope)) {
      throw new AuthorizeException("invalid_scope", "scope must be " + client.scope() + ".", redirectUri, state);
    }
    UUID id = UUID.randomUUID();
    requests.insert(id, client.clientId(), redirectUri, client.scope(), state, challenge, null,
        now.plus(WEB_REQUEST_TTL), now);
    return requests.find(id).orElseThrow();
  }

  private static java.util.Optional<UUID> parseRequestUri(String requestUri) {
    if (!requestUri.startsWith(REQUEST_URI_PREFIX)) {
      return java.util.Optional.empty();
    }
    try {
      return java.util.Optional.of(UUID.fromString(requestUri.substring(REQUEST_URI_PREFIX.length())));
    } catch (IllegalArgumentException e) {
      return java.util.Optional.empty();
    }
  }

  /** An open request for the sign-in and consent pages, else 400 with a message for the user. */
  OAuthRequest openRequest(UUID id) {
    OAuthRequest request = requests.find(id).orElseThrow(AuthorizationService::requestClosed);
    if (!request.isOpenAt(clock.instant())) {
      throw requestClosed();
    }
    return request;
  }

  OAuthClient client(OAuthRequest request) {
    return clients.find(request.clientId()).orElseThrow(AuthorizationService::requestClosed);
  }

  private static ApiException requestClosed() {
    return new ApiException(HttpStatus.BAD_REQUEST, "authorization-request-closed", "Sign-in link expired",
        "This sign-in request was already answered or has expired. Start again from the site you came from.");
  }

  /**
   * Where the browser goes once {@code userId} is signed in: the wallet web app (first party) gets its code at once;
   * a merchant request goes to the consent page, where the user sees the payment.
   */
  String nextStep(OAuthRequest request, UUID userId, RequestInfo info) {
    if (client(request).isWeb()) {
      return approve(request, userId, info);
    }
    return "/wallet/consent?req=" + request.id();
  }

  // ------------------------------------------------------------------------------------------ consent (merchants)

  /** The user approves a merchant's payment request: checks it can be paid, then issues the code. */
  String approvePayment(UUID requestId, UUID userId, RequestInfo info) {
    OAuthRequest request = openRequest(requestId);
    if (client(request).isWeb()) {
      throw requestClosed();
    }
    payments.checkPayable(request.paymentIntentId(), userId);
    return approve(request, userId, info);
  }

  /** The user declines: back to the client with {@code error=access_denied}. */
  String deny(UUID requestId, UUID userId, RequestInfo info) {
    OAuthRequest request = openRequest(requestId);
    if (!requests.deny(request.id(), userId, clock.instant())) {
      throw requestClosed();
    }
    audit.record(userId, ActorType.USER, "OAUTH_DENIED", info, details(request));
    var params = new LinkedHashMap<String, String>();
    params.put("error", "access_denied");
    params.put("error_description", "The user declined.");
    return redirect(request, params);
  }

  /** Issues a one-time code (only its hash is stored) and returns the client's redirect with code, state and iss. */
  private String approve(OAuthRequest request, UUID userId, RequestInfo info) {
    String code = Hashing.randomToken(32);
    Instant now = clock.instant();
    if (!requests.approve(request.id(), userId, Hashing.sha256Hex(code), now.plus(CODE_TTL), now)) {
      throw requestClosed();
    }
    audit.record(userId, ActorType.USER, "OAUTH_APPROVED", info, details(request));
    return redirect(request, Map.of("code", code));
  }

  /** Redirect to the client: {@code state} and {@code iss} (RFC 9207, mix-up defence) are always added. */
  private String redirect(OAuthRequest request, Map<String, String> params) {
    StringBuilder url = new StringBuilder(request.redirectUri());
    char separator = request.redirectUri().contains("?") ? '&' : '?';
    Map<String, String> all = new LinkedHashMap<>(params);
    all.put("state", request.state());
    all.put("iss", issuer);
    for (var entry : all.entrySet()) {
      url.append(separator).append(entry.getKey()).append('=')
          .append(URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8));
      separator = '&';
    }
    return url.toString();
  }

  private static Map<String, Object> details(OAuthRequest request) {
    var details = new LinkedHashMap<String, Object>();
    details.put("clientId", request.clientId());
    details.put("requestId", request.id().toString());
    if (request.paymentIntentId() != null) {
      details.put("paymentIntentId", request.paymentIntentId().toString());
    }
    return details;
  }

  // ------------------------------------------------------------------------------------------ recovery charge

  /**
   * The customer who approved {@code paymentIntentId}, for the merchant's recovery charge with its client
   * credentials: when the token was lost (a timed-out token response, or revoked because the shop presented the code
   * twice), the customer's approval still stands and the merchant can complete it. 404 if the payment is not this
   * merchant's; 409 if the customer has not approved it.
   */
  public UUID approvingCustomer(UUID merchantId, UUID paymentIntentId) {
    OAuthRequest request = requests.findByPaymentIntent(paymentIntentId)
        .filter(r -> clients.find(r.clientId()).map(c -> merchantId.equals(c.merchantId())).orElse(false))
        .orElseThrow(() -> ApiException.notFound("payment-not-found", "Payment not found."));
    if (!OAuthRequest.APPROVED.equals(request.status())) {
      throw ApiException.conflict("payment-not-approved", "The customer has not approved this payment.");
    }
    return request.userId();
  }

  // ------------------------------------------------------------------------------------------ token endpoint

  /** {@code grant_type=authorization_code} for a merchant: code + PKCE verifier → access token for one payment. */
  Map<String, Object> token(OAuthClient client, MultiValueMap<String, String> form, RequestInfo info) {
    if (!"authorization_code".equals(form.getFirst("grant_type"))) {
      throw new OAuthException(HttpStatus.BAD_REQUEST, "unsupported_grant_type", "Only authorization_code.");
    }
    String token = ACCESS_TOKEN_PREFIX + Hashing.randomToken(32);
    // Burning the code and storing the token commit together: never a spent code without its token.
    OAuthRequest request = redeem(client.clientId(), form.getFirst("code"), form.getFirst("redirect_uri"),
        form.getFirst("code_verifier"), info, r -> {
          Instant now = clock.instant();
          requests.insertAccessToken(Hashing.sha256Hex(token), r.id(), now.plus(ACCESS_TOKEN_TTL), now);
        });
    PaymentIntent intent = payments.get(request.paymentIntentId());

    var detail = new LinkedHashMap<String, Object>();
    detail.put("type", "payment");
    detail.put("payment_id", intent.id().toString());
    detail.put("amount_minor", intent.amountMinor());
    detail.put("currency", intent.currency());
    detail.put("order_ref", intent.orderRef());
    var body = new LinkedHashMap<String, Object>();
    body.put("access_token", token);
    body.put("token_type", "Bearer");
    body.put("expires_in", ACCESS_TOKEN_TTL.toSeconds());
    body.put("scope", request.scope());
    body.put("authorization_details", List.of(detail));
    return body;
  }

  /** The wallet web app's backend redeems its own code in-process (its redirect URI and client are fixed). */
  public UUID redeemWebCode(String code, String codeVerifier, RequestInfo info) {
    OAuthClient web = clients.web();
    return redeem(web.clientId(), code, web.redirectUri(), codeVerifier, info, r -> { }).userId();
  }

  /**
   * Checks and burns a code: right client, same redirect URI, within 60 s, PKCE verifier matches. A code presented
   * a second time is treated as stolen (RFC 6749 §4.1.2): the tokens already issued from it are revoked.
   */
  private OAuthRequest redeem(String clientId, String code, String redirectUri, String verifier, RequestInfo info,
      java.util.function.Consumer<OAuthRequest> inSameTransaction) {
    if (code == null || code.isBlank()) {
      throw OAuthException.invalidRequest("code is required.");
    }
    Instant now = clock.instant();
    // A replayed code must commit its revocation even though the caller gets an error: return a marker, not throw.
    Object outcome = tx.execute(s -> {
      OAuthRequest request = requests.findByCodeHashForUpdate(Hashing.sha256Hex(code)).orElse(null);
      if (request == null || !request.clientId().equals(clientId)) {
        return "invalid";
      }
      if (request.codeUsedAt() != null) {
        int revoked = requests.revokeAccessTokens(request.id(), now);
        var details = details(request);
        details.put("tokensRevoked", revoked);
        audit.record(request.userId(), ActorType.SYSTEM, "OAUTH_CODE_REUSED", info, details);
        return "reused";
      }
      if (!now.isBefore(request.codeExpiresAt()) || !request.redirectUri().equals(redirectUri)
          || !Pkce.verify(verifier, request.codeChallenge())) {
        return "invalid";
      }
      requests.markCodeUsed(request.id(), now);
      inSameTransaction.accept(request);
      return request;
    });
    if (outcome instanceof OAuthRequest request) {
      return request;
    }
    throw OAuthException.invalidGrant("reused".equals(outcome)
        ? "This code was already used."
        : "The code is invalid or expired, or the redirect_uri or code_verifier does not match.");
  }
}
