// nexxo-fp: 804a8333
package com.gadgethub;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * The shop's HTTP client for the wallet, an OAuth client ("Pay with Wallet"): it pushes the payment as an
 * authorization request (PAR), redeems the code with its PKCE verifier, and charges with the access token. It knows
 * only the wallet's URLs and its own client id + secret, never wallet classes or tables.
 */
@Component
public class WalletMerchantClient {

  /** The wallet could not be reached, or failed (5xx). */
  public static class WalletUnavailableException extends RuntimeException {
    WalletUnavailableException(String message, Throwable cause) {
      super(message, cause);
    }
  }

  /** The wallet answered 4xx: {@code code} is its error ({@code invalid_grant}, {@code insufficient-funds}, ...). */
  public static class WalletRejectedException extends RuntimeException {
    private final String code;

    WalletRejectedException(String code, String message) {
      super(message);
      this.code = code;
    }

    public String code() {
      return code;
    }
  }

  /** {@code loginHint}: an email the wallet pre-fills on its sign-in page (OIDC login_hint), or null. */
  public record PaymentRequest(String state, String codeChallenge, long amountMinor, String orderRef,
      String loginHint) {}

  /** {@code payment_id}: the wallet payment this request creates (kept with the order for recovery). */
  public record Pushed(String request_uri, long expires_in, UUID payment_id) {}

  /** {@code authorization_details[0].payment_id}: the wallet payment the token is for. */
  public record Token(String access_token, String token_type, long expires_in, String scope,
      List<Map<String, Object>> authorization_details) {

    public UUID paymentId() {
      return UUID.fromString(String.valueOf(authorization_details.getFirst().get("payment_id")));
    }
  }

  public record Payment(UUID id, String status, long amountMinor, String currency, String orderRef) {}

  private final RestClient http;
  private final ShopProperties props;

  @Autowired
  public WalletMerchantClient(RestClient.Builder builder, ShopProperties props) {
    this(builder, props, props.walletApiUrl());
  }

  public WalletMerchantClient(RestClient.Builder builder, ShopProperties props, String walletApiUrl) {
    HttpClient jdk = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(jdk);
    // Long enough for a free-tier wallet to wake up (Render holds the request while the service starts, ~1 min).
    factory.setReadTimeout(Duration.ofSeconds(75));
    this.props = props;
    this.http = builder.clone().baseUrl(walletApiUrl).requestFactory(factory).build();
  }

  /**
   * Pushed authorization request (RFC 9126): the amount travels server to server, so the customer's browser cannot
   * change it. {@code idempotencyKey}: the order id, so a retried call cannot create a second payment.
   * Returns the {@code request_uri} for the browser and the wallet payment id.
   */
  public Pushed pushAuthorization(UUID idempotencyKey, PaymentRequest request) {
    var form = new LinkedMultiValueMap<String, String>();
    form.add("response_type", "code");
    form.add("client_id", props.clientId());
    form.add("redirect_uri", props.redirectUri());
    form.add("scope", "payment");
    form.add("state", request.state());
    form.add("code_challenge", request.codeChallenge());
    form.add("code_challenge_method", "S256");
    if (request.loginHint() != null) {
      form.add("login_hint", request.loginHint());
    }
    form.add("authorization_details", "[{\"type\":\"payment\",\"amount_minor\":" + request.amountMinor()
        + ",\"currency\":\"USD\",\"order_ref\":\"" + request.orderRef() + "\"}]");
    return call("push the payment request", () -> http.post().uri("/oauth2/par")
        .headers(this::clientCredentials)
        .header("Idempotency-Key", idempotencyKey.toString())
        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
        .body(form)
        .retrieve()
        .body(Pushed.class));
  }

  /** Code + PKCE verifier → access token for the one payment the customer approved. */
  public Token redeemCode(String code, String codeVerifier) {
    var form = new LinkedMultiValueMap<String, String>();
    form.add("grant_type", "authorization_code");
    form.add("code", code);
    form.add("redirect_uri", props.redirectUri());
    form.add("code_verifier", codeVerifier);
    return call("redeem the code", () -> http.post().uri("/oauth2/token")
        .headers(this::clientCredentials)
        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
        .body(form)
        .retrieve()
        .body(Token.class));
  }

  /** Moves the money (idempotent at the wallet). */
  public Payment charge(String accessToken) {
    return call("charge the payment", () -> http.post().uri("/api/merchant/v1/charges")
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
        .retrieve()
        .body(Payment.class));
  }

  /**
   * Recovery with the client credentials: charges a payment the customer already approved when the token step
   * failed (token response lost, or token revoked because the code was presented twice). Idempotent at the wallet;
   * {@code payment-not-approved} when the customer did not approve.
   */
  public Payment chargeApproved(UUID paymentId) {
    return call("charge the approved payment", () -> http.post()
        .uri("/api/merchant/v1/payment-intents/{id}/charge", paymentId)
        .headers(this::clientCredentials)
        .retrieve()
        .body(Payment.class));
  }

  private void clientCredentials(HttpHeaders headers) {
    headers.setBasicAuth(enc(props.clientId()), enc(props.clientSecret())); // RFC 6749 §2.3.1: form-encode first
  }

  private static String enc(String value) {
    return java.net.URLEncoder.encode(value == null ? "" : value, java.nio.charset.StandardCharsets.UTF_8);
  }

  private static <T> T call(String what, java.util.function.Supplier<T> call) {
    try {
      return call.get();
    } catch (HttpClientErrorException e) {
      throw new WalletRejectedException(errorCode(e), "wallet refused to " + what + ": " + e.getStatusCode());
    } catch (RestClientException e) {
      throw new WalletUnavailableException("could not " + what, e);
    }
  }

  /** OAuth errors carry {@code "error"}; API errors are problem+json with {@code "type": ".../problems/<slug>"}. */
  private static String errorCode(HttpClientErrorException e) {
    String body = e.getResponseBodyAsString();
    var oauth = java.util.regex.Pattern.compile("\"error\"\\s*:\\s*\"([a-z_]+)\"").matcher(body);
    if (oauth.find()) {
      return oauth.group(1);
    }
    var problem = java.util.regex.Pattern.compile("/problems/([a-z0-9-]+)\"").matcher(body);
    return problem.find() ? problem.group(1) : "http-" + e.getStatusCode().value();
  }
}
