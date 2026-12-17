// nexxo-fp: ab5708c5
package com.demobank;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.demobank.support.Hashing;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** Signing and retry/backoff of the bank's webhook sender. */
class WebhookSenderTest {

  private static final String URL = "http://wallet.test/api/webhooks/bank";
  private static final Instant NOW = Instant.parse("2026-12-17T10:00:00Z");
  private static final String BODY = "{\"eventId\":\"evt_1\"}";
  private static final List<Duration> BACKOFF = List.of(Duration.ofSeconds(1), Duration.ofSeconds(5),
      Duration.ofSeconds(25));

  private final RestClient.Builder builder = RestClient.builder();
  private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
  private final List<Duration> slept = new ArrayList<>();
  private final WebhookSender sender = new WebhookSender(builder.build(), () -> URL, "secret",
      Clock.fixed(NOW, ZoneOffset.UTC), BACKOFF, slept::add);

  @Test
  void signsTimestampDotRawBody() {
    String expected = "t=" + NOW.getEpochSecond() + ",v1="
        + Hashing.hmacSha256Hex("secret", NOW.getEpochSecond() + "." + BODY);
    server.expect(requestTo(URL)).andExpect(method(HttpMethod.POST))
        .andExpect(header(WebhookSender.SIGNATURE_HEADER, expected))
        .andRespond(withSuccess("{\"status\":\"CREDITED\"}", MediaType.APPLICATION_JSON));
    assertThat(sender.send(BODY)).isEqualTo(new WebhookSender.Result(true, 1, "HTTP 200 CREDITED"));
    assertThat(slept).isEmpty();
    server.verify();
  }

  @Test
  void retriesWithBackoffUntilDelivered() {
    server.expect(requestTo(URL)).andRespond(withServerError());
    server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.UNAUTHORIZED));
    server.expect(requestTo(URL)).andRespond(withSuccess());
    assertThat(sender.send(BODY)).isEqualTo(new WebhookSender.Result(true, 3, "HTTP 200"));
    assertThat(slept).containsExactly(Duration.ofSeconds(1), Duration.ofSeconds(5));
    server.verify();
  }

  @Test
  void givesUpAfterLastRetry() {
    server.expect(ExpectedCount.times(4), requestTo(URL)).andRespond(withServerError());
    assertThat(sender.send(BODY)).isEqualTo(new WebhookSender.Result(false, 4, "HTTP 500"));
    assertThat(slept).isEqualTo(BACKOFF);
    server.verify();
  }
}
