// nexxo-fp: f9c2e252
package com.walletdemo.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.walletdemo.TestcontainersConfiguration;
import com.walletdemo.ledger.LedgerIntegrity;
import com.walletdemo.reconciliation.ReconciliationJob;
import com.walletdemo.reconciliation.ReconciliationTestBase;
import com.walletdemo.support.TestData.TestUser;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/** Use case 12 (design §9) and the admin / internal API contracts and access rules. */
class AdminReconciliationApiTest extends ReconciliationTestBase {

  @Autowired MockMvc mvc;
  @Autowired LockProvider lockProvider;
  @Autowired LedgerIntegrity integrity;

  @Test
  void internalEndpointNeedsTheCronToken() throws Exception {
    LocalDate day = LocalDate.of(2001, 4, 1);
    when(bank.fetchStatement(day)).thenReturn(statement(day, correctClosing(day)));

    mvc.perform(post("/internal/jobs/reconcile").param("date", day.toString())).andExpect(status().isUnauthorized());
    mvc.perform(post("/internal/jobs/reconcile").param("date", day.toString())
        .header("Authorization", "Bearer wrong")).andExpect(status().isUnauthorized());
    mvc.perform(post("/internal/jobs/reconcile").param("date", day.toString())
            .header("Authorization", "Bearer " + TestcontainersConfiguration.CRON_TOKEN))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.businessDate").value("2001-04-01"))
        .andExpect(jsonPath("$.trigger").value("EXTERNAL"))
        .andExpect(jsonPath("$.status").value("CLEAN"));
  }

  @Test
  void internalEndpointDefaultsToYesterdayUtc() throws Exception {
    mvc.perform(post("/internal/jobs/reconcile")
            .header("Authorization", "Bearer " + TestcontainersConfiguration.CRON_TOKEN))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.businessDate").value(LocalDate.now(ZoneOffset.UTC).minusDays(1).toString()));
  }

  @Test
  void adminApiRequiresAdmin() throws Exception {
    TestUser user = data.user();
    mvc.perform(get("/api/admin/reconciliation/summary").cookie(data.accessCookie(user)))
        .andExpect(status().isForbidden());
    mvc.perform(get("/api/admin/reconciliation/runs").cookie(data.accessCookie(user)))
        .andExpect(status().isForbidden());
    mvc.perform(post("/api/admin/reconciliation/runs").with(csrf()).cookie(data.accessCookie(user))
        .contentType(MediaType.APPLICATION_JSON).content("{\"businessDate\":\"2001-04-02\"}"))
        .andExpect(status().isForbidden());
    mvc.perform(post("/api/admin/reconciliation/items/1/resolve").with(csrf()).cookie(data.accessCookie(user))
        .contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"MARK_RESOLVED\",\"note\":\"x\"}"))
        .andExpect(status().isForbidden());
    mvc.perform(get("/api/admin/transactions/search").param("q", "x").cookie(data.accessCookie(user)))
        .andExpect(status().isForbidden());
    mvc.perform(get("/api/admin/transactions/" + UUID.randomUUID() + "/timeline").cookie(data.accessCookie(user)))
        .andExpect(status().isForbidden());
    mvc.perform(get("/api/admin/reconciliation/summary")).andExpect(status().isUnauthorized());
  }

  @Test
  void adminInvestigatesPostsTheMissingDepositAndTheRerunIsClean() throws Exception {
    TestUser admin = data.admin();
    TestUser user = data.user();
    LocalDate day = LocalDate.of(2001, 5, 1);
    String okRef = ref("BNK-UC12-OK");
    String missingRef = ref("BNK-UC12-MISSING");
    pastDeposit(user, okRef, 2000, day);
    long closing = correctClosing(day) + 5000; // the bank also received the deposit whose webhook never came
    when(bank.fetchStatement(day)).thenReturn(statement(day, closing,
        bankEntry(okRef, user, 2000, day), bankEntry(missingRef, user, 5000, day)));

    // Run now (MANUAL) → issues
    String runJson = runNow(admin, day).andExpect(status().isAccepted())
        .andExpect(jsonPath("$.status").value("ISSUES"))
        .andExpect(jsonPath("$.trigger").value("MANUAL"))
        .andExpect(jsonPath("$.issuesByKind.MISSING_IN_WALLET").value(1))
        .andReturn().getResponse().getContentAsString();
    String runId = JsonPath.read(runJson, "$.id");

    // Run detail lists the item with the bank entry's VA
    String detail = mvc.perform(get("/api/admin/reconciliation/runs/" + runId).cookie(data.accessCookie(admin)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.run.id").value(runId))
        .andReturn().getResponse().getContentAsString();
    Integer itemId = ((net.minidev.json.JSONArray) JsonPath.read(detail,
        "$.items[?(@.kind == 'MISSING_IN_WALLET')].id")).stream().map(Integer.class::cast).findFirst().orElseThrow();
    assertThat(JsonPath.read(detail, "$.items[?(@.kind == 'MISSING_IN_WALLET')].details.vaNumber").toString())
        .contains(user.wallet().vaNumber());

    // Summary shows the open issues and the last run
    mvc.perform(get("/api/admin/reconciliation/summary").cookie(data.accessCookie(admin)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.lastRun.id").value(runId))
        .andExpect(jsonPath("$.balanceOk").value(false))
        .andExpect(jsonPath("$.bankClosingMinor").value(closing))
        .andExpect(jsonPath("$.settlementBalanceMinor").isNumber());

    // Validation: note is required and ≤ 500; unknown action → 400
    resolve(admin, itemId, "POST_MISSING_DEPOSIT", " ").andExpect(status().isBadRequest());
    resolve(admin, itemId, "POST_MISSING_DEPOSIT", "x".repeat(501)).andExpect(status().isBadRequest());
    resolve(admin, itemId, "DELETE_EVERYTHING", "note").andExpect(status().isBadRequest());

    // The test wallet was opened just now, after the (fake) bank transfer: crediting it is refused, because the
    // current VA owner did not send that money. Backdate the wallet to before the transfer to model the real case.
    resolve(admin, itemId, "POST_MISSING_DEPOSIT", "Webhook lost; checked bank statement")
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.type").value("/problems/wallet-opened-after-transfer"));
    jdbc.sql("UPDATE wallet.accounts SET created_at = :t WHERE id = :id")
        .param("t", java.sql.Timestamp.from(day.minusDays(1).atStartOfDay().toInstant(java.time.ZoneOffset.UTC)))
        .param("id", user.wallet().id()).update();

    long before = data.balance(user);
    resolve(admin, itemId, "POST_MISSING_DEPOSIT", "Webhook lost; checked bank statement")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("RESOLVED"))
        .andExpect(jsonPath("$.resolvedBy").value(admin.id().toString()))
        .andExpect(jsonPath("$.resolutionNote").value("Webhook lost; checked bank statement"));
    assertThat(data.balance(user)).isEqualTo(before + 5000);

    // Resolving again is refused and never credits twice
    resolve(admin, itemId, "POST_MISSING_DEPOSIT", "again").andExpect(status().isConflict());
    assertThat(data.balance(user)).isEqualTo(before + 5000);
    UUID depositId = jdbc.sql("SELECT id FROM wallet.journal_entries WHERE external_ref = :r")
        .param("r", missingRef).query(UUID.class).single();

    // Re-run the day: clean now (the old run is superseded)
    runNow(admin, day).andExpect(status().isAccepted())
        .andExpect(jsonPath("$.status").value("CLEAN"))
        .andExpect(jsonPath("$.matchedCount").value(2))
        .andExpect(jsonPath("$.balanceOk").value(true));
    mvc.perform(get("/api/admin/reconciliation/runs/" + runId).cookie(data.accessCookie(admin)))
        .andExpect(jsonPath("$.run.superseded").value(true));

    // Timeline of the admin-posted deposit: postings, audit trail, reconciliation item
    mvc.perform(get("/api/admin/transactions/" + depositId + "/timeline").cookie(data.accessCookie(admin)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.entry.type").value("BANK_DEPOSIT"))
        .andExpect(jsonPath("$.entry.externalRef").value(missingRef))
        .andExpect(jsonPath("$.entry.initiatedBy").value(admin.id().toString()))
        .andExpect(jsonPath("$.postings.length()").value(2))
        .andExpect(jsonPath("$.postings[*].accountLabel", hasItem("Bank settlement")))
        .andExpect(jsonPath("$.postings[*].accountLabel", hasItem(startsWith(user.displayName()))))
        .andExpect(jsonPath("$.auditEvents[*].type", hasItem("RECON_ITEM_RESOLVED")))
        .andExpect(jsonPath("$.reconciliationItems[*].id", hasItem(itemId)));

    assertThat(integrity.check().ok()).isTrue();
  }

  @Test
  void markResolvedOnlyClosesAndPostMissingDepositIsOnlyForMissingInWallet() throws Exception {
    TestUser admin = data.admin();
    TestUser user = data.user();
    LocalDate day = LocalDate.of(2001, 5, 10);
    pastDeposit(user, ref("BNK-MR"), 800, day);
    when(bank.fetchStatement(day)).thenReturn(statement(day, correctClosing(day)));

    String runJson = runNow(admin, day).andExpect(status().isAccepted())
        .andReturn().getResponse().getContentAsString();
    String detail = mvc.perform(get("/api/admin/reconciliation/runs/" + JsonPath.read(runJson, "$.id"))
        .cookie(data.accessCookie(admin))).andReturn().getResponse().getContentAsString();
    Integer itemId = JsonPath.read(detail, "$.items[0].id");
    assertThat((String) JsonPath.read(detail, "$.items[0].kind")).isEqualTo("MISSING_IN_BANK");

    long before = data.balance(user);
    resolve(admin, itemId, "POST_MISSING_DEPOSIT", "try").andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.type").value("/problems/action-not-allowed"));
    resolve(admin, itemId, "MARK_RESOLVED", "Bank confirmed by phone; statement late")
        .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RESOLVED"));
    assertThat(data.balance(user)).isEqualTo(before);
    resolve(admin, 999_999_999, "MARK_RESOLVED", "missing").andExpect(status().isNotFound());
  }

  @Test
  void runNowWhileTheLockIsHeldIs409() throws Exception {
    TestUser admin = data.admin();
    var lock = lockProvider.lock(new LockConfiguration(Instant.now(), ReconciliationJob.LOCK_NAME,
        Duration.ofMinutes(1), Duration.ZERO)).orElseThrow();
    try {
      runNow(admin, LocalDate.of(2001, 5, 20)).andExpect(status().isConflict())
          .andExpect(jsonPath("$.type").value("/problems/reconciliation-running"));
      mvc.perform(post("/internal/jobs/reconcile").param("date", "2001-05-20")
              .header("Authorization", "Bearer " + TestcontainersConfiguration.CRON_TOKEN))
          .andExpect(status().isConflict());
    } finally {
      lock.unlock();
    }
    assertThat(runsFor(LocalDate.of(2001, 5, 20))).isZero();
  }

  @Test
  void runsListIsNewestFirstWithKeysetCursor() throws Exception {
    TestUser admin = data.admin();
    LocalDate day = LocalDate.of(2001, 6, 1);
    when(bank.fetchStatement(day)).thenAnswer(i -> statement(day, correctClosing(day)));
    for (int i = 0; i < 3; i++) {
      runNow(admin, day).andExpect(status().isAccepted());
    }
    String page = mvc.perform(get("/api/admin/reconciliation/runs").cookie(data.accessCookie(admin)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items[0].businessDate").value("2001-06-01"))
        .andExpect(jsonPath("$.items[0].superseded").value(false))
        .andExpect(jsonPath("$.items[1].superseded").value(true))
        .andReturn().getResponse().getContentAsString();
    String firstId = JsonPath.read(page, "$.items[0].id");
    String cursor = com.walletdemo.reconciliation.RunCursor.encode(
        Instant.parse(JsonPath.read(page, "$.items[0].startedAt")), UUID.fromString(firstId));
    mvc.perform(get("/api/admin/reconciliation/runs").param("cursor", cursor).cookie(data.accessCookie(admin)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items[0].id").value(JsonPath.<String>read(page, "$.items[1].id")));
    mvc.perform(get("/api/admin/reconciliation/runs").param("cursor", "garbage!").cookie(data.accessCookie(admin)))
        .andExpect(status().isBadRequest());
  }

  @Test
  void searchFindsEntriesByUserReferenceAmountAndId() throws Exception {
    TestUser admin = data.admin();
    TestUser user = data.user();
    String reference = ref("BNK-SEARCH");
    LocalDate day = LocalDate.of(2001, 7, 1);
    UUID entry = pastDeposit(user, reference, 4321, day);
    jdbc.sql("""
            INSERT INTO wallet.bank_webhook_events
              (event_id, type, bank_reference, va_number, amount_minor, raw_body, signature_valid, journal_entry_id)
            VALUES (:e, 'deposit.completed', :ref, :va, 4321, '{"raw":true}', true, :entry)""")
        .param("e", "evt-" + reference).param("ref", reference).param("va", user.wallet().vaNumber())
        .param("entry", entry).update();

    search(admin, "q", user.email()).andExpect(jsonPath("$.items[*].id", hasItem(entry.toString())));
    search(admin, "q", reference.toLowerCase()).andExpect(jsonPath("$.items[0].id").value(entry.toString()))
        .andExpect(jsonPath("$.items[0].kind").value("JOURNAL_ENTRY"))
        .andExpect(jsonPath("$.items[0].amountMinor").value(4321));
    search(admin, "q", entry.toString()).andExpect(jsonPath("$.items.length()").value(1));
    mvc.perform(get("/api/admin/transactions/search").param("amountMinor", "4321")
            .param("from", day.toString()).param("to", day.toString()).cookie(data.accessCookie(admin)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items[*].id", hasItem(entry.toString())));
    mvc.perform(get("/api/admin/transactions/search").param("q", user.email())
            .param("from", day.plusDays(1).toString()).cookie(data.accessCookie(admin)))
        .andExpect(jsonPath("$.items.length()").value(0));
    search(admin, "q", "no-such-thing-" + UUID.randomUUID()).andExpect(jsonPath("$.items.length()").value(0));

    mvc.perform(get("/api/admin/transactions/" + entry + "/timeline").cookie(data.accessCookie(admin)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.webhookEvents[0].rawBody").value("{\"raw\":true}"))
        .andExpect(jsonPath("$.webhookEvents[0].signatureValid").value(true))
        .andExpect(jsonPath("$.postings[1].balanceAfterMinor").isNumber());
    mvc.perform(get("/api/admin/transactions/" + UUID.randomUUID() + "/timeline").cookie(data.accessCookie(admin)))
        .andExpect(status().isNotFound());
  }

  // ------------------------------------------------------------------ helpers

  private ResultActions runNow(TestUser admin, LocalDate day) throws Exception {
    return mvc.perform(post("/api/admin/reconciliation/runs").with(csrf()).cookie(data.accessCookie(admin))
        .contentType(MediaType.APPLICATION_JSON).content("{\"businessDate\":\"" + day + "\"}"));
  }

  private ResultActions resolve(TestUser admin, long itemId, String action, String note) throws Exception {
    String body = "{\"action\":\"" + action + "\",\"note\":\"" + note + "\"}";
    return mvc.perform(post("/api/admin/reconciliation/items/" + itemId + "/resolve").with(csrf())
        .cookie(data.accessCookie(admin)).contentType(MediaType.APPLICATION_JSON).content(body));
  }

  private ResultActions search(TestUser admin, String param, String value) throws Exception {
    return mvc.perform(get("/api/admin/transactions/search").param(param, value).cookie(data.accessCookie(admin)))
        .andExpect(status().isOk());
  }
}
