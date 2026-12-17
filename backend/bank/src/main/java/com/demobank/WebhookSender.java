// nexxo-fp: 936a42ed
package com.demobank;

import com.demobank.support.Hashing;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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

  /**
   * Outcome of one logical send: delivered or not, how many HTTP attempts it took, and what the wallet answered to the
   * last attempt (shown on the bank page, e.g. "HTTP 200 CREDITED" or "no answer: ConnectException").
   */
  record Result(boolean delivered, int attempts, String lastAnswer) {}

  private record Attempt(boolean delivered, String answer) {}

  private static final Pattern STATUS_FIELD = Pattern.compile("\"status\"\\s*:\\s*\"([A-Z_]{1,40})\"");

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
      Attempt attempt = tryOnce(rawBody);
      if (attempt.delivered()) {
        return new Result(true, attempts, attempt.answer());
      }
      if (attempts > backoff.size()) {
        return new Result(false, attempts, attempt.answer());
      }
      try {
        sleeper.sleep(backoff.get(attempts - 1));
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return new Result(false, attempts, attempt.answer());
      }
    }
  }

  private Attempt tryOnce(String rawBody) {
    try {
      var response = http.post().uri(url.get())
          .contentType(MediaType.APPLICATION_JSON)
          .header(SIGNATURE_HEADER, sign(secret, clock.instant().getEpochSecond(), rawBody))
          .body(rawBody)
          .retrieve()
          .onStatus(s -> true, (req, res) -> { }) // judge the status ourselves, never throw
          .toEntity(String.class);
      var status = response.getStatusCode();
      String answer = "HTTP " + status.value() + walletStatus(response.getBody());
      if (status.is2xxSuccessful()) {
        return new Attempt(true, answer);
      }
      log.warn("Webhook rejected by wallet: {}", answer);
      return new Attempt(false, answer);
    } catch (RuntimeException e) {
      log.warn("Webhook delivery failed: {}", e.toString());
      Throwable root = e;
      while (root.getCause() != null) {
        root = root.getCause();
      }
      return new Attempt(false, "no answer: " + root.getClass().getSimpleName());
    }
  }

  /** The wallet's { status} field (CREDITED, DUPLICATE, UNKNOWN_ACCOUNT...), if the body has one. */
  private static String walletStatus(String body) {
    if (body == null) {
      return "";
    }
    Matcher m = STATUS_FIELD.matcher(body);
    return m.find() ? " " + m.group(1) : "";
  }
}
