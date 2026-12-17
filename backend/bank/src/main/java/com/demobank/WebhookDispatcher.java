// nexxo-fp: fe877bb8
package com.demobank;

import com.demobank.BankTransfers.Chaos;
import com.demobank.BankTransfers.Transfer;
import com.demobank.BankTransfers.WebhookStatus;
import jakarta.annotation.PreDestroy;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.core.env.Environment;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

/**
 * Delivers {@code deposit.completed} webhooks in the background (one virtual thread per delivery), applies the chaos
 * switch, and records the outcome on the transfer ({@code webhook_status}, {@code webhook_attempts}).
 */
@Component
public class WebhookDispatcher {

  /** Waits before each retry (design §3: 3 retries with backoff 1 s, 5 s, 25 s; 4 attempts in total). */
  static final List<Duration> BACKOFF = List.of(Duration.ofSeconds(1), Duration.ofSeconds(5), Duration.ofSeconds(25));

  private final BankTransfers transfers;
  private final WebhookSender sender;
  private final ObjectMapper json;
  private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

  public WebhookDispatcher(BankTransfers transfers, BankProperties props, Environment env, Clock clock,
      RestClient.Builder restClientBuilder, ObjectMapper json) {
    this.transfers = transfers;
    this.json = json;
    var requestFactory = new JdkClientHttpRequestFactory(
        HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
    // Long enough for a free-tier wallet to wake up (Render holds the request while the service starts, ~1 min).
    requestFactory.setReadTimeout(Duration.ofSeconds(75));
    String configuredUrl = props.walletWebhookUrl();
    // Resolved per call: lets tests point the URL at the random server port (${local.server.port}).
    this.sender = new WebhookSender(restClientBuilder.clone().requestFactory(requestFactory).build(),
        () -> env.resolvePlaceholders(configuredUrl), props.webhookSecret(), clock, BACKOFF, Thread::sleep);
  }

  /** After a top-up: send the webhook unless the chaos switch says DROP; DUPLICATE sends the same event twice. */
  public void afterTopUp(Transfer transfer) {
    if (transfer.chaos() == Chaos.DROP) {
      return; // already SUPPRESSED: the wallet never hears about it (reconciliation must find it)
    }
    int sends = transfer.chaos() == Chaos.DUPLICATE ? 2 : 1;
    executor.submit(() -> deliver(transfer, sends));
  }

  /** "Resend webhook": sends the same event again (same eventId), whatever happened before. */
  public void resend(Transfer transfer) {
    transfers.markPending(transfer.reference());
    executor.submit(() -> deliver(transfer, 1));
  }

  private void deliver(Transfer transfer, int sends) {
    String body = body(transfer);
    int attempts = 0;
    boolean allDelivered = true;
    String lastAnswer = null;
    for (int i = 0; i < sends; i++) {
      WebhookSender.Result result = sender.send(body);
      attempts += result.attempts();
      allDelivered &= result.delivered();
      lastAnswer = result.lastAnswer();
    }
    transfers.recordDelivery(transfer.reference(),
        allDelivered ? WebhookStatus.DELIVERED : WebhookStatus.FAILED, attempts, lastAnswer);
  }

  /** The event id is derived from the reference, so duplicates and resends carry the same id. */
  static String eventId(String reference) {
    return "evt_" + reference;
  }

  String body(Transfer t) {
    Map<String, Object> event = new LinkedHashMap<>();
    event.put("eventId", eventId(t.reference()));
    event.put("type", "deposit.completed");
    event.put("reference", t.reference());
    event.put("vaNumber", t.vaNumber());
    event.put("amountMinor", t.amountMinor());
    event.put("currency", t.currency());
    event.put("occurredAt", t.createdAt().toString());
    return json.writeValueAsString(event);
  }

  @PreDestroy
  void shutdown() {
    executor.shutdown();
  }
}
