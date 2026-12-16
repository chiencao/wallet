// nexxo-fp: 54ae31f7
package com.walletdemo.bankintegration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.walletdemo.TestcontainersConfiguration;
import com.walletdemo.bankintegration.BankHttpTest.Await;
import com.walletdemo.shared.crypto.Hashing;
import com.walletdemo.support.TestData;
import com.walletdemo.support.TestData.TestUser;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Use cases 3 and 6 end to end: the bank page creates a transfer, the bank sends a signed webhook over real HTTP, the
 * wallet credits the user once. Plus the chaos switches, resend, and forged / replayed webhooks.
 */
@BankHttpTest
class BankTopUpFlowTest {

  @Autowired MockMvc mvc;
  @Autowired TestData data;
  @Autowired JdbcClient jdbc;

  @Test
  void topUpAtBankCreditsWalletThroughSignedWebhook() throws Exception {
    TestUser user = data.user();
    String ref = topUp(user, "25.50", "NONE");
    assertThat(ref).matches("BNK-\\d{8}-\\d{6}");

    Await.until("webhook delivered", () -> "DELIVERED".equals(webhookStatus(ref)));
    assertThat(data.balance(user)).isEqualTo(2550);
    assertThat(depositEntries(ref)).isEqualTo(1);
    assertThat(jdbc.sql("""
            SELECT count(*) FROM wallet.bank_webhook_events
            WHERE event_id = :e AND signature_valid AND journal_entry_id IS NOT NULL AND amount_minor = 2550""")
        .param("e", "evt_" + ref).query(Long.class).single()).isEqualTo(1);
    assertThat(jdbc.sql("""
            SELECT count(*) FROM wallet.audit_events
            WHERE type = 'TOPUP' AND actor_type = 'BANK' AND details ->> 'bankReference' = :ref""")
        .param("ref", ref).query(Long.class).single()).isEqualTo(1);
  }

  @Test
  void duplicateWebhookCreditsOnce() throws Exception {
    TestUser user = data.user();
    String ref = topUp(user, "10", "DUPLICATE");

    Await.until("both webhooks delivered",
        () -> "DELIVERED".equals(webhookStatus(ref)) && webhookAttempts(ref) == 2);
    assertThat(data.balance(user)).isEqualTo(1000);
    assertThat(depositEntries(ref)).isEqualTo(1);
    assertThat(events(ref)).isEqualTo(1);
  }

  @Test
  void droppedWebhookLeavesMoneyAtBankOnlyUntilResent() throws Exception {
    TestUser user = data.user();
    String ref = topUp(user, "7.25", "DROP");

    assertThat(webhookStatus(ref)).isEqualTo("SUPPRESSED");
    Thread.sleep(500); // nothing is in flight; make sure nothing arrives either
    assertThat(webhookAttempts(ref)).isZero();
    assertThat(data.balance(user)).isZero();
    assertThat(depositEntries(ref)).isZero();

    resend(ref);
    Await.until("resent webhook delivered", () -> "DELIVERED".equals(webhookStatus(ref)));
    assertThat(data.balance(user)).isEqualTo(725);

    resend(ref); // a second resend is a duplicate: no second credit
    Await.until("second resend delivered",
        () -> "DELIVERED".equals(webhookStatus(ref)) && webhookAttempts(ref) == 2);
    assertThat(data.balance(user)).isEqualTo(725);
    assertThat(depositEntries(ref)).isEqualTo(1);
  }

  @Test
  void forgedOrStaleWebhookIsRefusedAndStored() throws Exception {
    TestUser user = data.user();
    String ref = "BNK-FORGED-" + UUID.randomUUID().toString().substring(0, 8);
    String body = event("evt_" + ref, ref, user.wallet().vaNumber(), 99900);
    long now = Instant.now().getEpochSecond();

    webhook(body, "t=" + now + ",v1=" + Hashing.hmacSha256Hex("wrong-secret", now + "." + body))
        .andExpect(status().isUnauthorized());
    webhook(body, sign(body, now - 600)).andExpect(status().isUnauthorized()); // replayed too late
    webhook(body, null).andExpect(status().isUnauthorized());
    // Signed for another body (amount changed in transit).
    webhook(body.replace("99900", "99999"), sign(body, now)).andExpect(status().isUnauthorized());

    assertThat(data.balance(user)).isZero();
    assertThat(depositEntries(ref)).isZero();
    assertThat(jdbc.sql("""
            SELECT count(*) FROM wallet.bank_webhook_events
            WHERE NOT signature_valid AND event_id IS NULL AND raw_body LIKE :ref""")
        .param("ref", "%" + ref + "%").query(Long.class).single()).isEqualTo(4);

    // The forged attempts did not "use up" the event id: the genuine event still credits.
    webhook(body, sign(body, now)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CREDITED"));
    assertThat(data.balance(user)).isEqualTo(99900);
  }

  @Test
  void sameEventOrSameReferenceTwiceCreditsOnce() throws Exception {
    TestUser user = data.user();
    String ref = "BNK-DIRECT-" + UUID.randomUUID().toString().substring(0, 8);
    String body = event("evt_" + ref, ref, user.wallet().vaNumber(), 1234);

    webhook(body, sign(body)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CREDITED"));
    webhook(body, sign(body)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DUPLICATE"));
    String otherEvent = event("evt_other_" + ref, ref, user.wallet().vaNumber(), 1234);
    webhook(otherEvent, sign(otherEvent)).andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("DUPLICATE"));

    assertThat(data.balance(user)).isEqualTo(1234);
    assertThat(depositEntries(ref)).isEqualTo(1);
  }

  @Test
  void unknownVirtualAccountIsStoredButNotCredited() throws Exception {
    String ref = "BNK-NOVA-" + UUID.randomUUID().toString().substring(0, 8);
    String body = event("evt_" + ref, ref, "1111222233334444", 500);

    webhook(body, sign(body)).andExpect(status().isAccepted())
        .andExpect(jsonPath("$.status").value("UNKNOWN_ACCOUNT"));
    webhook(body, sign(body)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DUPLICATE"));
    assertThat(depositEntries(ref)).isZero();
    assertThat(jdbc.sql("""
            SELECT count(*) FROM wallet.bank_webhook_events
            WHERE bank_reference = :ref AND signature_valid AND journal_entry_id IS NULL""")
        .param("ref", ref).query(Long.class).single()).isEqualTo(1);
  }

  @Test
  void signedButInvalidEventIsRejected() throws Exception {
    TestUser user = data.user();
    String ref = "BNK-BAD-" + UUID.randomUUID().toString().substring(0, 8);
    String fractional = event("evt_" + ref, ref, user.wallet().vaNumber(), 1).replace("\"amountMinor\":1",
        "\"amountMinor\":25.5");
    webhook(fractional, sign(fractional)).andExpect(status().isBadRequest());
    String euro = event("evt_" + ref, ref, user.wallet().vaNumber(), 100).replace("USD", "EUR");
    webhook(euro, sign(euro)).andExpect(status().isBadRequest());
    assertThat(data.balance(user)).isZero();
  }

  @Test
  void bankPageRendersAndValidatesInput() throws Exception {
    mvc.perform(get("/bank").param("va", "9704000000000001"))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("Demo Bank")))
        .andExpect(content().string(org.hamcrest.Matchers.containsString("value=\"9704000000000001\"")));

    String badAmount = mvc.perform(post("/bank/topups").with(csrf()).param("va", "9704000000000001")
            .param("amount", "12.345"))
        .andExpect(status().is3xxRedirection()).andReturn().getResponse().getRedirectedUrl();
    assertThat(badAmount).contains("error=amount");
    String badVa = mvc.perform(post("/bank/topups").with(csrf()).param("va", "abc").param("amount", "1"))
        .andExpect(status().is3xxRedirection()).andReturn().getResponse().getRedirectedUrl();
    assertThat(badVa).contains("error=va");
    mvc.perform(post("/bank/topups").param("va", "9704000000000001").param("amount", "1"))
        .andExpect(status().isForbidden()); // CSRF token required on the bank form
  }

  // ------------------------------------------------------------------ helpers

  private String topUp(TestUser user, String amount, String chaos) throws Exception {
    String location = mvc.perform(post("/bank/topups").with(csrf())
            .param("va", user.wallet().vaNumber()).param("amount", amount).param("chaos", chaos))
        .andExpect(status().is3xxRedirection()).andReturn().getResponse().getRedirectedUrl();
    return UriComponentsBuilder.fromUriString(location).build().getQueryParams().getFirst("created");
  }

  private void resend(String ref) throws Exception {
    mvc.perform(post("/bank/topups/{ref}/resend-webhook", ref).with(csrf()))
        .andExpect(status().is3xxRedirection());
  }

  private ResultActions webhook(String body, String signature) throws Exception {
    var request = post("/api/webhooks/bank").contentType(MediaType.APPLICATION_JSON).content(body);
    if (signature != null) {
      request.header("Bank-Signature", signature);
    }
    return mvc.perform(request);
  }

  private static String sign(String body) {
    return sign(body, Instant.now().getEpochSecond());
  }

  private static String sign(String body, long t) {
    return "t=" + t + ",v1=" + Hashing.hmacSha256Hex(TestcontainersConfiguration.WEBHOOK_SECRET, t + "." + body);
  }

  private static String event(String eventId, String ref, String va, long amountMinor) {
    return "{\"eventId\":\"" + eventId + "\",\"type\":\"deposit.completed\",\"reference\":\"" + ref
        + "\",\"vaNumber\":\"" + va + "\",\"amountMinor\":" + amountMinor
        + ",\"currency\":\"USD\",\"occurredAt\":\"" + Instant.now() + "\"}";
  }

  private String webhookStatus(String ref) {
    return jdbc.sql("SELECT webhook_status FROM bank.transfers WHERE reference = :r").param("r", ref)
        .query(String.class).single();
  }

  private int webhookAttempts(String ref) {
    return jdbc.sql("SELECT webhook_attempts FROM bank.transfers WHERE reference = :r").param("r", ref)
        .query(Integer.class).single();
  }

  private long depositEntries(String ref) {
    return jdbc.sql("SELECT count(*) FROM wallet.journal_entries WHERE external_ref = :r").param("r", ref)
        .query(Long.class).single();
  }

  private long events(String ref) {
    return jdbc.sql("SELECT count(*) FROM wallet.bank_webhook_events WHERE bank_reference = :r").param("r", ref)
        .query(Long.class).single();
  }
}
