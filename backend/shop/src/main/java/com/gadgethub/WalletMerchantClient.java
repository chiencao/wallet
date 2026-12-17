// nexxo-fp: 804a8333
package com.gadgethub;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * The shop's HTTP client for the wallet merchant API. The shop is an "outside system": it knows only the wallet's
 * base URL and its merchant API key, never wallet Java classes or tables (ArchUnit-enforced).
 */
@Component
public class WalletMerchantClient {

  /** Thrown when the wallet cannot be reached or rejects the call. */
  public static class WalletUnavailableException extends RuntimeException {
    WalletUnavailableException(String message, Throwable cause) {
      super(message, cause);
    }
  }

  public record CreateIntentRequest(long amountMinor, String currency, String orderRef, String returnUrl) {}

  public record CreatedIntent(UUID id, String status, String checkoutUrl) {}

  public record IntentStatus(UUID id, String status, long amountMinor, String orderRef) {}

  private final RestClient http;

  @Autowired
  public WalletMerchantClient(RestClient.Builder builder, ShopProperties props) {
    this(builder, props.walletApiUrl(), props.merchantApiKey());
  }

  public WalletMerchantClient(RestClient.Builder builder, String walletBaseUrl, String merchantApiKey) {
    HttpClient jdk = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(jdk);
    // Long enough for a free-tier wallet to wake up (Render holds the request while the service starts, ~1 min).
    factory.setReadTimeout(Duration.ofSeconds(75));
    this.http = builder.clone()
        .baseUrl(walletBaseUrl)
        .requestFactory(factory)
        .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + merchantApiKey)
        .build();
  }

  /** {@code idempotencyKey}: the shop uses its order id, so a retried checkout of one order reuses one intent. */
  public CreatedIntent createIntent(UUID idempotencyKey, CreateIntentRequest request) {
    try {
      return http.post().uri("/api/merchant/v1/payment-intents")
          .header("Idempotency-Key", idempotencyKey.toString())
          .contentType(MediaType.APPLICATION_JSON)
          .body(request)
          .retrieve()
          .body(CreatedIntent.class);
    } catch (RestClientException e) {
      throw new WalletUnavailableException("could not create payment intent", e);
    }
  }

  public IntentStatus getIntent(UUID id) {
    try {
      return http.get().uri("/api/merchant/v1/payment-intents/{id}", id).retrieve().body(IntentStatus.class);
    } catch (RestClientException e) {
      throw new WalletUnavailableException("could not read payment intent", e);
    }
  }
}
