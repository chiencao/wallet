// nexxo-fp: 0b580364
package com.walletdemo.bankintegration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.walletdemo.support.IntegrationTest;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

/** Forged webhooks are stored for audit, but one IP cannot flood the table: invalid requests are rate-limited. */
@IntegrationTest
class WebhookFloodTest {

  @Autowired MockMvc mvc;
  @Autowired JdbcClient jdbc;

  @Test
  void invalidSignaturesFromOneIpAreThrottledAndNotStored() throws Exception {
    String ip = "203.0.113.77"; // own IP so other tests' budget is untouched
    long before = countInvalid();
    List<Integer> statuses = new ArrayList<>();
    for (int i = 0; i < BankWebhookService.INVALID_SIGNATURES_PER_MINUTE + 5; i++) {
      statuses.add(mvc.perform(post("/api/webhooks/bank")
              .with(r -> { r.setRemoteAddr(ip); return r; })
              .header("Bank-Signature", "t=1,v1=deadbeef")
              .contentType(MediaType.APPLICATION_JSON).content("{\"forged\":" + i + "}"))
          .andReturn().getResponse().getStatus());
    }
    assertThat(statuses.subList(0, BankWebhookService.INVALID_SIGNATURES_PER_MINUTE)).containsOnly(401);
    assertThat(statuses.subList(BankWebhookService.INVALID_SIGNATURES_PER_MINUTE, statuses.size())).containsOnly(429);
    assertThat(countInvalid() - before).isEqualTo(BankWebhookService.INVALID_SIGNATURES_PER_MINUTE);
  }

  private long countInvalid() {
    return jdbc.sql("SELECT count(*) FROM wallet.bank_webhook_events WHERE NOT signature_valid")
        .query(Long.class).single();
  }
}
