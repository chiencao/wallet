// nexxo-fp: c3583be8
package com.walletdemo.bankintegration;

import com.walletdemo.shared.crypto.Hashing;
import java.time.Duration;
import java.time.Instant;

/**
 * Verifies {@code Bank-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256(secret, t + "." + rawBody)>}.
 * The MAC covers the timestamp, so an old request cannot be replayed with a new timestamp; requests older or newer
 * than 5 minutes are refused; the comparison is constant-time. Replays inside the window are harmless: events are
 * deduplicated by eventId and deposits by bank reference.
 */
public final class WebhookSignature {

  public static final String HEADER = "Bank-Signature";
  static final Duration TOLERANCE = Duration.ofMinutes(5);

  public enum Result { VALID, MISSING, MALFORMED, STALE, MISMATCH }

  private WebhookSignature() {}

  public static Result verify(String header, String rawBody, String secret, Instant now) {
    if (header == null || header.isBlank()) {
      return Result.MISSING;
    }
    if (secret == null || secret.isBlank() || rawBody == null) {
      return Result.MISMATCH;
    }
    Long timestamp = null;
    String v1 = null;
    for (String part : header.split(",")) {
      String[] kv = part.trim().split("=", 2);
      if (kv.length != 2) {
        continue;
      }
      if (kv[0].equals("t")) {
        try {
          timestamp = Long.parseLong(kv[1]);
        } catch (NumberFormatException e) {
          return Result.MALFORMED;
        }
      } else if (kv[0].equals("v1")) {
        v1 = kv[1];
      }
    }
    if (timestamp == null || v1 == null) {
      return Result.MALFORMED;
    }
    if (Math.abs(now.getEpochSecond() - timestamp) > TOLERANCE.toSeconds()) {
      return Result.STALE;
    }
    String expected = Hashing.hmacSha256Hex(secret, timestamp + "." + rawBody);
    return Hashing.constantTimeEquals(expected, v1) ? Result.VALID : Result.MISMATCH;
  }
}
