// nexxo-fp: f098c0f8
package com.walletdemo.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.walletdemo.TestcontainersConfiguration;
import com.walletdemo.ledger.LedgerIntegrity;
import com.walletdemo.ledger.LedgerQueries;
import com.walletdemo.shared.config.AppProperties;
import com.walletdemo.shared.crypto.Hashing;
import com.walletdemo.shared.web.ApiException;
import com.walletdemo.shared.web.RequestInfo;
import com.walletdemo.support.IntegrationTest;
import com.walletdemo.support.TestData;
import com.walletdemo.support.TestData.TestUser;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.ObjectMapper;

/** Merchant API + pay page API (docs/design.md §6, use cases 7 and 8). */
@IntegrationTest
class PaymentApiTest {

  static final UUID SELLER_ID = UUID.fromString("00000000-0000-0000-0000-000000000004");
  static final UUID SELLER_WALLET = UUID.fromString("10000000-0000-0000-0000-000000000004");
  static final String KEY = "Bearer " + TestcontainersConfiguration.MERCHANT_API_KEY;

  @Autowired MockMvc mvc;
  @Autowired TestData data;
  @Autowired JdbcClient jdbc;
  @Autowired ObjectMapper json;
  @Autowired AppProperties props;
  @Autowired LedgerQueries ledgerQueries;
  @Autowired LedgerIntegrity integrity;
  @Autowired PaymentService payments;

  // ------------------------------------------------------------------------------------------------ helpers

  String returnUrl() {
    return props.seedMerchant().returnUrlPrefix() + "return";
  }

  String body(long amountMinor, String orderRef) {
    return body(amountMinor, orderRef, returnUrl());
  }

  String body(long amountMinor, String orderRef, String returnUrl) {
    return """
        {"amountMinor": %d, "currency": "USD", "orderRef": "%s", "returnUrl": "%s"}"""
        .formatted(amountMinor, orderRef, returnUrl);
  }

  ResultActions postIntent(UUID key, String body) throws Exception {
    return mvc.perform(post("/api/merchant/v1/payment-intents").header("Authorization", KEY)
        .header("Idempotency-Key", key.toString()).contentType(MediaType.APPLICATION_JSON).content(body));
  }

  UUID createIntent(long amountMinor) throws Exception {
    String response = postIntent(UUID.randomUUID(), body(amountMinor, "T-" + UUID.randomUUID().toString().substring(0, 8)))
        .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    return UUID.fromString(json.readTree(response).get("id").asString());
  }

  ResultActions confirm(UUID intentId, TestUser user) throws Exception {
    return mvc.perform(post("/api/payments/{id}/confirm", intentId).cookie(data.accessCookie(user)).with(csrf()));
  }

  long sellerBalance() {
    return ledgerQueries.account(SELLER_WALLET).orElseThrow().balanceMinor();
  }

  int paymentEntries(UUID intentId) {
    return jdbc.sql("SELECT count(*) FROM wallet.journal_entries WHERE payment_intent_id = :id AND type = 'PAYMENT'")
        .param("id", intentId).query(Integer.class).single();
  }

  String intentStatus(UUID intentId) {
    return jdbc.sql("SELECT status FROM wallet.payment_intents WHERE id = :id").param("id", intentId)
        .query(String.class).single();
  }

  // ------------------------------------------------------------------------------------------------ merchant API

  @Test
  void createIntentReturnsCheckoutUrlAndIsAudited() throws Exception {
    UUID key = UUID.randomUUID();
    String response = postIntent(key, body(9_800, "GH-CREATE1"))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.status").value("CREATED"))
        .andReturn().getResponse().getContentAsString();
    UUID id = UUID.fromString(json.readTree(response).get("id").asString());
    assertThat(json.readTree(response).get("checkoutUrl").asString())
        .isEqualTo(props.baseUrl() + "/wallet/pay/" + id);

    mvc.perform(get("/api/merchant/v1/payment-intents/{id}", id).header("Authorization", KEY))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(id.toString()))
        .andExpect(jsonPath("$.status").value("CREATED"))
        .andExpect(jsonPath("$.amountMinor").value(9_800))
        .andExpect(jsonPath("$.orderRef").value("GH-CREATE1"));

    int audits = jdbc.sql("""
            SELECT count(*) FROM wallet.audit_events
            WHERE type = 'PAYMENT_INTENT_CREATED' AND actor_type = 'MERCHANT' AND details->>'paymentIntentId' = :id""")
        .param("id", id.toString()).query(Integer.class).single();
    assertThat(audits).isEqualTo(1);
  }

  @Test
  void sameIdempotencyKeyAndBodyReturnsSameIntentOtherBodyIs422() throws Exception {
    UUID key = UUID.randomUUID();
    String first = postIntent(key, body(1_000, "GH-IDEM")).andExpect(status().isCreated())
        .andReturn().getResponse().getContentAsString();
    String second = postIntent(key, body(1_000, "GH-IDEM")).andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString();
    assertThat(json.readTree(second).get("id")).isEqualTo(json.readTree(first).get("id"));

    postIntent(key, body(1_001, "GH-IDEM")).andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.type").value("/problems/idempotency-key-reused"));
    int rows = jdbc.sql("SELECT count(*) FROM wallet.payment_intents WHERE idempotency_key = :k").param("k", key)
        .query(Integer.class).single();
    assertThat(rows).isEqualTo(1);
  }

  @Test
  void createIntentValidatesInput() throws Exception {
    postIntent(UUID.randomUUID(), body(9_800, "GH-X", "https://evil.example/shop/return"))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.type").value("/problems/return-url-not-allowed"));
    postIntent(UUID.randomUUID(), body(0, "GH-X")).andExpect(status().isBadRequest());
    postIntent(UUID.randomUUID(), body(1_000_001, "GH-X")).andExpect(status().isBadRequest());
    postIntent(UUID.randomUUID(), """
        {"amountMinor": 10.5, "currency": "USD", "orderRef": "GH-X", "returnUrl": "%s"}""".formatted(returnUrl()))
        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.type").value("/problems/invalid-amount"));
    postIntent(UUID.randomUUID(), body(100, "GH-X").replace("USD", "EUR")).andExpect(status().isBadRequest());
    postIntent(UUID.randomUUID(), body(100, "")).andExpect(status().isBadRequest());
    mvc.perform(post("/api/merchant/v1/payment-intents").header("Authorization", KEY)
            .contentType(MediaType.APPLICATION_JSON).content(body(100, "GH-X")))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.type").value("/problems/idempotency-key-required"));
  }

  @Test
  void merchantApiNeedsAValidKeyAndSeesOnlyItsOwnIntents() throws Exception {
    UUID id = createIntent(500);
    mvc.perform(get("/api/merchant/v1/payment-intents/{id}", id)).andExpect(status().isUnauthorized());
    mvc.perform(get("/api/merchant/v1/payment-intents/{id}", id).header("Authorization", "Bearer sk_wrong"))
        .andExpect(status().isUnauthorized());
    TestUser user = data.user();
    mvc.perform(get("/api/merchant/v1/payment-intents/{id}", id).cookie(data.accessCookie(user)))
        .andExpect(status().isUnauthorized());

    String otherKey = "sk_other_" + Hashing.randomToken(16);
    TestUser otherSeller = data.user();
    jdbc.sql("""
            INSERT INTO wallet.merchants (name, seller_user_id, api_key_hash, allowed_return_url_prefix)
            VALUES ('Other shop', :s, :h, 'https://other.example/')""")
        .param("s", otherSeller.id()).param("h", Hashing.sha256Hex(otherKey)).update();
    mvc.perform(get("/api/merchant/v1/payment-intents/{id}", id).header("Authorization", "Bearer " + otherKey))
        .andExpect(status().isNotFound());
    mvc.perform(get("/api/merchant/v1/payment-intents/{id}", UUID.randomUUID()).header("Authorization", KEY))
        .andExpect(status().isNotFound());
  }

  // ------------------------------------------------------------------------------------------------ pay page API

  @Test
  void payPageShowsTheIntent() throws Exception {
    UUID id = createIntent(9_800);
    TestUser alice = data.user();
    mvc.perform(get("/api/payments/{id}", id).cookie(data.accessCookie(alice)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.merchantName").value("Gadget Hub"))
        .andExpect(jsonPath("$.amountMinor").value(9_800))
        .andExpect(jsonPath("$.status").value("CREATED"))
        .andExpect(jsonPath("$.expiresAt").exists());
    mvc.perform(get("/api/payments/{id}", id)).andExpect(status().isUnauthorized());
    mvc.perform(get("/api/payments/{id}", UUID.randomUUID()).cookie(data.accessCookie(alice)))
        .andExpect(status().isNotFound());
  }

  @Test
  void confirmMovesMoneyCustomerToSellerOnceAndIsIdempotent() throws Exception {
    TestUser alice = data.user();
    data.fund(alice, 10_000);
    long sellerBefore = sellerBalance();
    UUID id = createIntent(9_800);

    confirm(id, alice).andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("SUCCEEDED"))
        .andExpect(jsonPath("$.redirectUrl").value(returnUrl() + "?paymentId=" + id));
    confirm(id, alice).andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("SUCCEEDED"))
        .andExpect(jsonPath("$.redirectUrl").value(returnUrl() + "?paymentId=" + id));

    assertThat(data.balance(alice)).isEqualTo(200);
    assertThat(sellerBalance()).isEqualTo(sellerBefore + 9_800);
    assertThat(paymentEntries(id)).isEqualTo(1);
    var row = jdbc.sql("SELECT status, customer_user_id, journal_entry_id FROM wallet.payment_intents WHERE id = :id")
        .param("id", id).query().singleRow();
    assertThat(row.get("status")).isEqualTo("SUCCEEDED");
    assertThat(row.get("customer_user_id")).isEqualTo(alice.id());
    assertThat(row.get("journal_entry_id")).isNotNull();

    mvc.perform(get("/api/merchant/v1/payment-intents/{id}", id).header("Authorization", KEY))
        .andExpect(jsonPath("$.status").value("SUCCEEDED"));
    int audits = jdbc.sql("""
            SELECT count(*) FROM wallet.audit_events
            WHERE type = 'PAYMENT' AND actor_type = 'USER' AND details->>'paymentIntentId' = :id""")
        .param("id", id.toString()).query(Integer.class).single();
    assertThat(audits).isEqualTo(1);
    assertThat(integrity.check().ok()).isTrue();
  }

  @Test
  void anotherUserCannotReuseAPaidIntent() throws Exception {
    TestUser alice = data.user();
    TestUser bob = data.user();
    data.fund(alice, 1_000);
    data.fund(bob, 1_000);
    UUID id = createIntent(700);
    confirm(id, alice).andExpect(status().isOk());
    confirm(id, bob).andExpect(status().isConflict());
    assertThat(data.balance(bob)).isEqualTo(1_000);
  }

  @Test
  void concurrentConfirmsMakeOnePayment() throws Exception {
    TestUser alice = data.user();
    data.fund(alice, 5_000);
    long sellerBefore = sellerBalance();
    UUID id = createIntent(1_000);

    var pool = Executors.newFixedThreadPool(8);
    AtomicInteger ok = new AtomicInteger();
    List<Future<?>> futures = new ArrayList<>();
    for (int i = 0; i < 8; i++) {
      futures.add(pool.submit((Callable<Void>) () -> {
        var result = payments.confirm(id, alice.id(), RequestInfo.system());
        if ("SUCCEEDED".equals(result.status())) {
          ok.incrementAndGet();
        }
        return null;
      }));
    }
    for (Future<?> f : futures) {
      f.get();
    }
    pool.shutdown();

    assertThat(ok.get()).isEqualTo(8);
    assertThat(paymentEntries(id)).isEqualTo(1);
    assertThat(data.balance(alice)).isEqualTo(4_000);
    assertThat(sellerBalance()).isEqualTo(sellerBefore + 1_000);
  }

  @Test
  void expiredIntentCannotBePaid() throws Exception {
    TestUser alice = data.user();
    data.fund(alice, 5_000);
    UUID id = createIntent(1_000);
    jdbc.sql("UPDATE wallet.payment_intents SET expires_at = now() - interval '1 minute' WHERE id = :id")
        .param("id", id).update();

    confirm(id, alice).andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.type").value("/problems/payment-expired"));
    assertThat(data.balance(alice)).isEqualTo(5_000);
    assertThat(paymentEntries(id)).isZero();

    mvc.perform(get("/api/merchant/v1/payment-intents/{id}", id).header("Authorization", KEY))
        .andExpect(jsonPath("$.status").value("EXPIRED"));
    assertThat(intentStatus(id)).isEqualTo("EXPIRED"); // lazily persisted
    confirm(id, alice).andExpect(status().isUnprocessableContent());
  }

  @Test
  void insufficientFundsLeavesIntentCreated() throws Exception {
    TestUser alice = data.user();
    data.fund(alice, 100);
    long sellerBefore = sellerBalance();
    UUID id = createIntent(9_800);

    confirm(id, alice).andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.type").value("/problems/insufficient-funds"));
    assertThat(intentStatus(id)).isEqualTo("CREATED");
    assertThat(data.balance(alice)).isEqualTo(100);
    assertThat(sellerBalance()).isEqualTo(sellerBefore);
    assertThat(paymentEntries(id)).isZero();

    // After a top-up the same intent can be paid.
    data.fund(alice, 10_000);
    confirm(id, alice).andExpect(status().isOk());
    assertThat(data.balance(alice)).isEqualTo(300);
  }

  @Test
  void sellerCannotPayOwnIntent() throws Exception {
    var sellerWallet = ledgerQueries.walletOfUser(SELLER_ID).orElseThrow();
    TestUser seller = new TestUser(SELLER_ID, "seller@demo.local", "Sam Seller", "USER", sellerWallet);
    UUID id = createIntent(100);
    confirm(id, seller).andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.type").value("/problems/cannot-pay-own-merchant"));
  }

  @Test
  void confirmNeedsCsrfAndAUser() throws Exception {
    UUID id = createIntent(100);
    TestUser alice = data.user();
    mvc.perform(post("/api/payments/{id}/confirm", id).cookie(data.accessCookie(alice)))
        .andExpect(status().isForbidden());
    mvc.perform(post("/api/payments/{id}/confirm", id).with(csrf())).andExpect(status().isUnauthorized());
    mvc.perform(post("/api/payments/{id}/confirm", id).header("Authorization", KEY).with(csrf()))
        .andExpect(status().isUnauthorized());
    mvc.perform(post("/api/payments/{id}/confirm", UUID.randomUUID()).cookie(data.accessCookie(alice)).with(csrf()))
        .andExpect(status().isNotFound());
    assertThat(intentStatus(id)).isEqualTo("CREATED");
  }

  @Test
  void serviceRejectsUnknownIntent() {
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> payments.confirm(UUID.randomUUID(), UUID.randomUUID(), RequestInfo.system()))
        .isInstanceOf(ApiException.class);
  }
}
