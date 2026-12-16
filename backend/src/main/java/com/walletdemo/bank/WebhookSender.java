// nexxo-fp: 696eb3ba
package com.walletdemo.bank;

import com.walletdemo.shared.crypto.Hashing;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * Sends one signed webhook to the wallet, retrying with backoff. Signature (docs/design.md §3):
 * {@code Bank-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256(secret, t + "." + rawBody)>}, recomputed per attempt
 * so the timestamp is fresh.
 */
class WebhookSender {

  static final String SIGNATURE_HEADER = "Bank-Signature";

  private static final Logger log = LoggerFactory.getLogger(WebhookSender.class);

  /** Outcome of one logical send: delivered or not, and how many HTTP attempts it took. */
  record Result(boolean delivered, int attempts) {}

  interface Sleeper {
    void sleep(Duration d) throws InterruptedException;
  }

  private final RestClient http;
  private final Supplier<String> url;
  private final String secret;
  private final Clock clock;
  private final List<Duration> backoff;
  private final Sleeper sleeper;

  /**
   * @param backoff waits between attempts; attempts = backoff.size() + 1 (production: 1 s, 5 s, 25 s → 4 attempts)
   */
  WebhookSender(RestClient http, Supplier<String> url, String secret, Clock clock, List<Duration> backoff,
      Sleeper sleeper) {
    this.http = http;
    this.url = url;
    this.secret = secret;
    this.clock = clock;
    this.backoff = List.copyOf(backoff);
    this.sleeper = sleeper;
  }

  static String sign(String secret, long unixSeconds, String rawBody) {
    return "t=" + unixSeconds + ",v1=" + Hashing.hmacSha256Hex(secret, unixSeconds + "." + rawBody);
  }

  Result send(String rawBody) {
    int attempts = 0;
    while (true) {
      attempts++;
      if (tryOnce(rawBody)) {
        return new Result(true, attempts);
      }
      if (attempts > backoff.size()) {
        return new Result(false, attempts);
      }
      try {
        sleeper.sleep(backoff.get(attempts - 1));
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return new Result(false, attempts);
      }
    }
  }

  private boolean tryOnce(String rawBody) {
    try {
      var status = http.post().uri(url.get())
          .contentType(MediaType.APPLICATION_JSON)
          .header(SIGNATURE_HEADER, sign(secret, clock.instant().getEpochSecond(), rawBody))
          .body(rawBody)
          .retrieve()
          .onStatus(s -> true, (req, res) -> { }) // judge the status ourselves, never throw
          .toBodilessEntity()
          .getStatusCode();
      if (status.is2xxSuccessful()) {
        return true;
      }
      log.warn("Webhook rejected by wallet: HTTP {}", status.value());
    } catch (RuntimeException e) {
      log.warn("Webhook delivery failed: {}", e.toString());
    }
    return false;
  }
}
