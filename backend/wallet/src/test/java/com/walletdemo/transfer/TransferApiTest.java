// nexxo-fp: 9aa37758
package com.walletdemo.transfer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.walletdemo.ledger.JournalCommand;
import com.walletdemo.ledger.LedgerIntegrity;
import com.walletdemo.ledger.LedgerService;
import com.walletdemo.shared.crypto.Hashing;
import com.walletdemo.support.IntegrationTest;
import com.walletdemo.support.TestData;
import com.walletdemo.support.TestData.TestUser;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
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
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Use cases 4, 5, 6 and 9 (docs/design.md §9) through the HTTP API, against a real Postgres. */
@IntegrationTest
class TransferApiTest {

  @Autowired MockMvc mvc;
  @Autowired TestData data;
  @Autowired JdbcClient jdbc;
  @Autowired LedgerIntegrity integrity;
  @Autowired LedgerService ledger;
  @Autowired ObjectMapper json;

  // ------------------------------------------------------------------ wallet + recipients

  @Test
  void walletShowsOwnAccountAndBalance() throws Exception {
    TestUser alice = data.user();
    data.fund(alice, 4_250);
    mvc.perform(get("/api/wallet").cookie(data.accessCookie(alice)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.accountId").value(alice.wallet().id().toString()))
        .andExpect(jsonPath("$.vaNumber").value(alice.wallet().vaNumber()))
        .andExpect(jsonPath("$.currency").value("USD"))
        .andExpect(jsonPath("$.balanceMinor").value(4_250));
  }

  @Test
  void recipientLookupRevealsOnlyNameAndMaskedEmail() throws Exception {
    TestUser alice = data.user();
    TestUser bob = data.user();
    String local = bob.email().substring(0, bob.email().indexOf('@'));
    mvc.perform(get("/api/recipients").param("email", "  " + bob.email().toUpperCase() + " ")
            .cookie(data.accessCookie(alice)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.displayName").value(bob.displayName()))
        .andExpect(jsonPath("$.emailMasked").value(
            local.charAt(0) + "***" + local.charAt(local.length() - 1) + "@test.local"))
        .andExpect(jsonPath("$.length()").value(2));

    mvc.perform(get("/api/recipients").param("email", "nobody-" + UUID.randomUUID() + "@x.local")
            .cookie(data.accessCookie(alice)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.type").value("/problems/recipient-not-found"));
    // Staff accounts are not recipients and look exactly like unknown emails.
    mvc.perform(get("/api/recipients").param("email", "admin@demo.local").cookie(data.accessCookie(alice)))
        .andExpect(status().isNotFound());
  }

  // ------------------------------------------------------------------ UC 4: send money

  @Test
  void transferMovesMoneyRecordsAuditAndReturnsTheTransaction() throws Exception {
    TestUser alice = data.user();
    TestUser bob = data.user();
    data.fund(alice, 10_000);
    UUID key = UUID.randomUUID();

    mvc.perform(transfer(alice, key, body(bob.email(), 2_550, "  lunch  ")))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.type").value("TRANSFER"))
        .andExpect(jsonPath("$.direction").value("OUT"))
        .andExpect(jsonPath("$.amountMinor").value(2_550))
        .andExpect(jsonPath("$.counterparty").value(bob.displayName()))
        .andExpect(jsonPath("$.memo").value("lunch"))
        .andExpect(jsonPath("$.balanceAfterMinor").value(7_450))
        .andExpect(jsonPath("$.postings", hasSize(2)))
        .andExpect(jsonPath("$.postings[0].accountLabel").value("Your wallet"))
        .andExpect(jsonPath("$.postings[0].amountMinor").value(-2_550))
        .andExpect(jsonPath("$.postings[1].accountLabel").value(bob.displayName()))
        .andExpect(jsonPath("$.postings[1].amountMinor").value(2_550))
        .andExpect(jsonPath("$.postings[1].balanceAfterMinor").doesNotExist()); // bob's balance is private

    assertThat(data.balance(alice)).isEqualTo(7_450);
    assertThat(data.balance(bob)).isEqualTo(2_550);
    assertThat(auditCount(alice, key)).isEqualTo(1);
    assertThat(integrity.check().ok()).isTrue();
  }

  // ------------------------------------------------------------------ UC 5: rejected transfers

  @Test
  void rejectsBadRequestsWith400() throws Exception {
    TestUser alice = data.user();
    TestUser bob = data.user();
    data.fund(alice, 10_000);
    String ok = body(bob.email(), 100, null);

    mvc.perform(post("/api/transfers").with(csrf()).cookie(data.accessCookie(alice))
            .contentType(MediaType.APPLICATION_JSON).content(ok))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.type").value("/problems/missing-idempotency-key"));
    for (String badKey : List.of("not-a-uuid", "1-1-1-1-1", "")) {
      mvc.perform(post("/api/transfers").with(csrf()).cookie(data.accessCookie(alice))
              .header("Idempotency-Key", badKey).contentType(MediaType.APPLICATION_JSON).content(ok))
          .andExpect(status().isBadRequest());
    }

    List<String> badBodies = List.of(
        "{\"recipientEmail\":\"" + bob.email() + "\",\"amountMinor\":0}",
        "{\"recipientEmail\":\"" + bob.email() + "\",\"amountMinor\":-100}",
        "{\"recipientEmail\":\"" + bob.email() + "\",\"amountMinor\":1000001}",
        "{\"recipientEmail\":\"" + bob.email() + "\",\"amountMinor\":25.5}",
        "{\"recipientEmail\":\"" + bob.email() + "\",\"amountMinor\":\"2550\"}",
        "{\"recipientEmail\":\"" + bob.email() + "\",\"amountMinor\":99999999999999999999}",
        "{\"recipientEmail\":\"" + bob.email() + "\"}",
        "{\"amountMinor\":100}",
        "{\"recipientEmail\":\"not an email\",\"amountMinor\":100}",
        "{\"recipientEmail\":\"" + bob.email() + "\",\"amountMinor\":100,\"memo\":\"" + "x".repeat(141) + "\"}");
    for (String bad : badBodies) {
      mvc.perform(transfer(alice, UUID.randomUUID(), bad))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.type").value("/problems/validation"))
          .andExpect(jsonPath("$.errors[0].field").exists());
    }
    mvc.perform(transfer(alice, UUID.randomUUID(), "{not json"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.type").value("/problems/invalid-json"));

    // Boundaries are accepted: 1 cent with a memo of exactly 140, and exactly $10,000.00.
    mvc.perform(transfer(alice, UUID.randomUUID(), body(bob.email(), 1, "m".repeat(140))))
        .andExpect(status().isCreated());
    data.fund(alice, 1_000_000);
    mvc.perform(transfer(alice, UUID.randomUUID(), body(bob.email(), 1_000_000, null)))
        .andExpect(status().isCreated());
    assertThat(data.balance(alice)).isEqualTo(9_999);
  }

  @Test
  void rejectsBusinessRuleViolationsWith422AndMovesNothing() throws Exception {
    TestUser alice = data.user();
    TestUser bob = data.user();
    data.fund(alice, 1_000);

    mvc.perform(transfer(alice, UUID.randomUUID(), body(bob.email(), 1_001, null)))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.type").value("/problems/insufficient-funds"));
    mvc.perform(transfer(alice, UUID.randomUUID(), body(alice.email().toUpperCase(), 100, null)))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.type").value("/problems/self-transfer"));
    mvc.perform(transfer(alice, UUID.randomUUID(), body("ghost-" + UUID.randomUUID() + "@x.local", 100, null)))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.type").value("/problems/unknown-recipient"));
    mvc.perform(transfer(alice, UUID.randomUUID(), body("admin@demo.local", 100, null)))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.type").value("/problems/unknown-recipient"));

    assertThat(data.balance(alice)).isEqualTo(1_000);
    assertThat(data.balance(bob)).isZero();
    assertThat(jdbc.sql("SELECT count(*) FROM wallet.audit_events WHERE actor_user_id = :u AND type = 'TRANSFER'")
        .param("u", alice.id()).query(Long.class).single()).isZero();
  }

  // ------------------------------------------------------------------ UC 6: safe retry

  @Test
  void replayReturns200WithTheSameBodyAndMovesMoneyOnce() throws Exception {
    TestUser alice = data.user();
    TestUser bob = data.user();
    data.fund(alice, 10_000);
    UUID key = UUID.randomUUID();

    String first = mvc.perform(transfer(alice, key, body(bob.email(), 1_000, "rent")))
        .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    // Same request again, email in another case: canonical form is the same → replay.
    String again = mvc.perform(transfer(alice, key, body(bob.email().toUpperCase(), 1_000, "rent")))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

    assertThat(json.readTree(again)).isEqualTo(json.readTree(first));
    assertThat(data.balance(alice)).isEqualTo(9_000);
    assertThat(data.balance(bob)).isEqualTo(1_000);
    assertThat(auditCount(alice, key)).isEqualTo(1);
  }

  @Test
  void sameKeyWithAnotherBodyIsRejected() throws Exception {
    TestUser alice = data.user();
    TestUser bob = data.user();
    data.fund(alice, 10_000);
    UUID key = UUID.randomUUID();

    mvc.perform(transfer(alice, key, body(bob.email(), 1_000, null))).andExpect(status().isCreated());
    mvc.perform(transfer(alice, key, body(bob.email(), 2_000, null)))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.type").value("/problems/idempotency-key-reused"));
    mvc.perform(transfer(alice, key, body(bob.email(), 1_000, "now with memo")))
        .andExpect(status().isUnprocessableContent());

    // Keys are scoped to the sender: bob may use the same key for his own transfer.
    data.fund(bob, 500);
    mvc.perform(transfer(bob, key, body(alice.email(), 500, null))).andExpect(status().isCreated());
    assertThat(data.balance(alice)).isEqualTo(9_500);
  }

  @Test
  void concurrentIdenticalRequestsMakeOneTransfer() throws Exception {
    TestUser alice = data.user();
    TestUser bob = data.user();
    data.fund(alice, 10_000);
    UUID key = UUID.randomUUID();
    String body = body(bob.email(), 700, "double click");

    List<MvcResult> results = runConcurrently(12, () -> mvc.perform(transfer(alice, key, body)).andReturn());

    List<Integer> statuses = results.stream().map(r -> r.getResponse().getStatus()).toList();
    assertThat(statuses).containsOnly(201, 200);
    assertThat(statuses).filteredOn(s -> s == 201).hasSize(1);
    Set<JsonNode> bodies = new HashSet<>();
    for (MvcResult r : results) {
      bodies.add(json.readTree(r.getResponse().getContentAsString()));
    }
    assertThat(bodies).hasSize(1);
    assertThat(data.balance(alice)).isEqualTo(9_300);
    assertThat(data.balance(bob)).isEqualTo(700);
    assertThat(auditCount(alice, key)).isEqualTo(1);
  }

  @Test
  void concurrentTransfersBothWaysConserveMoney() throws Exception {
    TestUser alice = data.user();
    TestUser bob = data.user();
    data.fund(alice, 3_000);
    data.fund(bob, 3_000);
    AtomicInteger n = new AtomicInteger();

    List<MvcResult> results = runConcurrently(40, () -> {
      boolean aliceToBob = n.incrementAndGet() % 2 == 0;
      TestUser from = aliceToBob ? alice : bob;
      TestUser to = aliceToBob ? bob : alice;
      return mvc.perform(transfer(from, UUID.randomUUID(), body(to.email(), 250, null))).andReturn();
    });

    assertThat(results).extracting(r -> r.getResponse().getStatus()).isSubsetOf(201, 422);
    assertThat(data.balance(alice) + data.balance(bob)).isEqualTo(6_000);
    assertThat(integrity.check().ok()).isTrue();
  }

  // ------------------------------------------------------------------ UC 9: history + detail

  @Test
  void historyIsNewestFirstAndPaginatesWithAnOpaqueCursor() throws Exception {
    TestUser alice = data.user();
    TestUser bob = data.user();
    data.fund(alice, 10_000);
    for (int i = 1; i <= 4; i++) {
      mvc.perform(transfer(alice, UUID.randomUUID(), body(bob.email(), i * 100L, "t" + i)))
          .andExpect(status().isCreated());
    }
    data.fund(bob, 1_000);
    mvc.perform(transfer(bob, UUID.randomUUID(), body(alice.email(), 50, "back"))).andExpect(status().isCreated());

    // 1 deposit + 4 sent + 1 received = 6 items → pages of 2, 2, 2.
    List<JsonNode> all = new ArrayList<>();
    String cursor = null;
    int pages = 0;
    do {
      var request = get("/api/transactions").param("limit", "2").cookie(data.accessCookie(alice));
      if (cursor != null) {
        request = request.param("cursor", cursor);
      }
      JsonNode page = json.readTree(mvc.perform(request).andExpect(status().isOk())
          .andReturn().getResponse().getContentAsString());
      page.get("items").forEach(all::add);
      cursor = page.hasNonNull("nextCursor") ? page.get("nextCursor").asString() : null;
      pages++;
    } while (cursor != null && pages < 10);

    assertThat(pages).isEqualTo(3);
    assertThat(all).hasSize(6);
    assertThat(all.stream().map(i -> i.get("memo") == null ? null : i.get("memo").asString()).toList())
        .containsExactly("back", "t4", "t3", "t2", "t1", "test funding");
    JsonNode received = all.getFirst();
    assertThat(received.get("direction").asString()).isEqualTo("IN");
    assertThat(received.get("amountMinor").asLong()).isEqualTo(50);
    assertThat(received.get("counterparty").asString()).isEqualTo(bob.displayName());
    assertThat(received.get("balanceAfterMinor").asLong()).isEqualTo(10_000 - 1_000 + 50);
    JsonNode sent = all.get(1);
    assertThat(sent.get("direction").asString()).isEqualTo("OUT");
    assertThat(sent.get("amountMinor").asLong()).isEqualTo(400);
    JsonNode deposit = all.getLast();
    assertThat(deposit.get("type").asString()).isEqualTo("BANK_DEPOSIT");
    assertThat(deposit.get("counterparty").asString()).isEqualTo("Bank top-up");
    List<Instant> times = all.stream().map(i -> Instant.parse(i.get("createdAt").asString())).toList();
    assertThat(times).isSortedAccordingTo((a, b) -> b.compareTo(a));

    // Default page size is 20; bad cursor / limit are client errors.
    mvc.perform(get("/api/transactions").cookie(data.accessCookie(alice)))
        .andExpect(status().isOk()).andExpect(jsonPath("$.items", hasSize(6)))
        .andExpect(jsonPath("$.nextCursor").doesNotExist());
    mvc.perform(get("/api/transactions").param("cursor", "%%garbage").cookie(data.accessCookie(alice)))
        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.type").value("/problems/invalid-cursor"));
    for (String limit : List.of("0", "101", "abc")) {
      mvc.perform(get("/api/transactions").param("limit", limit).cookie(data.accessCookie(alice)))
          .andExpect(status().isBadRequest()).andExpect(jsonPath("$.type").value("/problems/invalid-limit"));
    }
  }

  @Test
  void paymentShowsMerchantNameToTheCustomer() throws Exception {
    TestUser customer = data.user();
    TestUser seller = data.user();
    data.fund(customer, 5_000);
    UUID merchant = UUID.randomUUID();
    jdbc.sql("""
            INSERT INTO wallet.merchants (id, name, seller_user_id, client_secret_hash, allowed_return_url_prefix,
              client_id, redirect_uri)
            VALUES (:id, 'Test Shop', :seller, :hash, 'http://localhost/', :id::text, 'http://localhost/return')""")
        .param("id", merchant).param("seller", seller.id()).param("hash", Hashing.sha256Hex(merchant.toString()))
        .update();
    UUID intent = UUID.randomUUID();
    jdbc.sql("""
            INSERT INTO wallet.payment_intents (id, merchant_id, order_ref, amount_minor, return_url, idempotency_key,
              request_hash, customer_user_id, expires_at)
            VALUES (:id, :m, 'ORD-1', 1200, 'http://localhost/r', :key, 'h', :c, :exp)""")
        .param("id", intent).param("m", merchant).param("key", UUID.randomUUID()).param("c", customer.id())
        .param("exp", java.sql.Timestamp.from(Instant.now().plus(1, ChronoUnit.HOURS)))
        .update();
    var entry = ledger.post(JournalCommand.payment(intent, customer.id(), customer.wallet().id(),
        seller.wallet().id(), 1_200, "Order ORD-1"));

    mvc.perform(get("/api/transactions/" + entry.id()).cookie(data.accessCookie(customer)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.type").value("PAYMENT"))
        .andExpect(jsonPath("$.direction").value("OUT"))
        .andExpect(jsonPath("$.counterparty").value("Test Shop"))
        .andExpect(jsonPath("$.postings[1].accountLabel").value("Test Shop"));
    mvc.perform(get("/api/transactions/" + entry.id()).cookie(data.accessCookie(seller)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.direction").value("IN"))
        .andExpect(jsonPath("$.counterparty").value(customer.displayName()));
  }

  @Test
  void detailShowsLedgerLinesOnlyToParties() throws Exception {
    TestUser alice = data.user();
    TestUser bob = data.user();
    TestUser eve = data.user();
    data.fund(alice, 5_000);
    String id = json.readTree(mvc.perform(transfer(alice, UUID.randomUUID(), body(bob.email(), 1_500, "gift")))
        .andReturn().getResponse().getContentAsString()).get("id").asString();

    mvc.perform(get("/api/transactions/" + id).cookie(data.accessCookie(bob)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.direction").value("IN"))
        .andExpect(jsonPath("$.counterparty").value(alice.displayName()))
        .andExpect(jsonPath("$.balanceAfterMinor").value(1_500))
        .andExpect(jsonPath("$.postings[0].accountLabel").value(alice.displayName()))
        .andExpect(jsonPath("$.postings[0].balanceAfterMinor").doesNotExist())
        .andExpect(jsonPath("$.postings[1].accountLabel").value("Your wallet"))
        .andExpect(jsonPath("$.postings[1].balanceAfterMinor").value(1_500));

    // Deposit detail labels the settlement account.
    String depositId = json.readTree(mvc.perform(get("/api/transactions").cookie(data.accessCookie(alice)))
        .andReturn().getResponse().getContentAsString()).get("items").get(1).get("id").asString();
    mvc.perform(get("/api/transactions/" + depositId).cookie(data.accessCookie(alice)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.postings[0].accountLabel").value("Bank settlement"))
        .andExpect(jsonPath("$.postings[0].balanceAfterMinor").doesNotExist());

    mvc.perform(get("/api/transactions/" + id).cookie(data.accessCookie(eve)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.type").value("/problems/transaction-not-found"));
    mvc.perform(get("/api/transactions/" + UUID.randomUUID()).cookie(data.accessCookie(alice)))
        .andExpect(status().isNotFound());
    mvc.perform(get("/api/transactions/not-a-uuid").cookie(data.accessCookie(alice)))
        .andExpect(status().isNotFound());
  }

  // ------------------------------------------------------------------ access control

  @Test
  void adminCannotUseWalletEndpointsAndAnonymousIsUnauthorized() throws Exception {
    TestUser admin = data.admin();
    TestUser bob = data.user();
    mvc.perform(get("/api/wallet").cookie(data.accessCookie(admin))).andExpect(status().isForbidden());
    mvc.perform(get("/api/recipients").param("email", bob.email()).cookie(data.accessCookie(admin)))
        .andExpect(status().isForbidden());
    mvc.perform(get("/api/transactions").cookie(data.accessCookie(admin))).andExpect(status().isForbidden());
    mvc.perform(transfer(admin, UUID.randomUUID(), body(bob.email(), 100, null))).andExpect(status().isForbidden());

    mvc.perform(get("/api/transactions")).andExpect(status().isUnauthorized());
    mvc.perform(post("/api/transfers").with(csrf()).header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON).content(body(bob.email(), 100, null)))
        .andExpect(status().isUnauthorized());
  }

  // ------------------------------------------------------------------ helpers

  private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder transfer(TestUser from,
      UUID key, String body) {
    return post("/api/transfers").with(csrf()).cookie(data.accessCookie(from))
        .header("Idempotency-Key", key.toString())
        .contentType(MediaType.APPLICATION_JSON).content(body);
  }

  private String body(String email, long amountMinor, String memo) {
    var node = json.createObjectNode().put("recipientEmail", email).put("amountMinor", amountMinor);
    if (memo != null) {
      node.put("memo", memo);
    }
    return json.writeValueAsString(node);
  }

  private long auditCount(TestUser user, UUID key) {
    return jdbc.sql("""
            SELECT count(*) FROM wallet.audit_events
            WHERE actor_user_id = :u AND type = 'TRANSFER' AND details ->> 'idempotencyKey' = :k""")
        .param("u", user.id()).param("k", key.toString()).query(Long.class).single();
  }

  private static <T> List<T> runConcurrently(int count, Callable<T> task) throws Exception {
    try (var pool = Executors.newFixedThreadPool(count)) {
      List<Future<T>> futures = new ArrayList<>();
      for (int i = 0; i < count; i++) {
        futures.add(pool.submit(task));
      }
      List<T> results = new ArrayList<>();
      for (Future<T> f : futures) {
        results.add(f.get());
      }
      return results;
    }
  }
}
