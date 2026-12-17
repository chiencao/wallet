// nexxo-fp: f8fa36b3
package com.walletdemo.bankintegration;

import static org.assertj.core.api.Assertions.assertThat;

import com.walletdemo.bankintegration.WebhookSignature.Result;
import com.walletdemo.shared.crypto.Hashing;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** Bank-Signature verification on the wallet side. */
class WebhookSignatureTest {

  private static final String SECRET = "whsec_unit";
  private static final String BODY = "{\"eventId\":\"evt_1\",\"amountMinor\":2550}";
  private static final Instant NOW = Instant.parse("2026-12-17T10:00:00Z");

  private static String header(String secret, long t, String body) {
    return "t=" + t + ",v1=" + Hashing.hmacSha256Hex(secret, t + "." + body);
  }

  @Test
  void validSignature() {
    assertThat(WebhookSignature.verify(header(SECRET, NOW.getEpochSecond(), BODY), BODY, SECRET, NOW))
        .isEqualTo(Result.VALID);
  }

  @Test
  void tamperedBody() {
    String h = header(SECRET, NOW.getEpochSecond(), BODY);
    assertThat(WebhookSignature.verify(h, BODY.replace("2550", "9550"), SECRET, NOW)).isEqualTo(Result.MISMATCH);
  }

  @Test
  void wrongSecret() {
    assertThat(WebhookSignature.verify(header("other", NOW.getEpochSecond(), BODY), BODY, SECRET, NOW))
        .isEqualTo(Result.MISMATCH);
  }

  @Test
  void timestampIsPartOfTheMac() {
    // Old signature with a new timestamp swapped in: MAC no longer matches.
    String old = header(SECRET, NOW.getEpochSecond() - 3600, BODY);
    String swapped = old.replaceFirst("t=\\d+", "t=" + NOW.getEpochSecond());
    assertThat(WebhookSignature.verify(swapped, BODY, SECRET, NOW)).isEqualTo(Result.MISMATCH);
  }

  @Test
  void oldOrFutureTimestamp() {
    assertThat(WebhookSignature.verify(header(SECRET, NOW.getEpochSecond() - 301, BODY), BODY, SECRET, NOW))
        .isEqualTo(Result.STALE);
    assertThat(WebhookSignature.verify(header(SECRET, NOW.getEpochSecond() + 301, BODY), BODY, SECRET, NOW))
        .isEqualTo(Result.STALE);
    assertThat(WebhookSignature.verify(header(SECRET, NOW.getEpochSecond() - 299, BODY), BODY, SECRET, NOW))
        .isEqualTo(Result.VALID);
  }

  @Test
  void missingOrMalformedHeader() {
    assertThat(WebhookSignature.verify(null, BODY, SECRET, NOW)).isEqualTo(Result.MISSING);
    assertThat(WebhookSignature.verify("v1=abc", BODY, SECRET, NOW)).isEqualTo(Result.MALFORMED);
    assertThat(WebhookSignature.verify("t=abc,v1=abc", BODY, SECRET, NOW)).isEqualTo(Result.MALFORMED);
  }

  @Test
  void emptySecretNeverValidates() {
    String anyHeader = header("x", NOW.getEpochSecond(), BODY);
    assertThat(WebhookSignature.verify(anyHeader, BODY, "", NOW)).isEqualTo(Result.MISMATCH);
    assertThat(WebhookSignature.verify(anyHeader, BODY, null, NOW)).isEqualTo(Result.MISMATCH);
  }
}
