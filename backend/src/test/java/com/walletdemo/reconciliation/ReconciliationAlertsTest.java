// nexxo-fp: 370b4487
package com.walletdemo.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.walletdemo.ledger.AuditLog;
import com.walletdemo.reconciliation.ReconciliationModel.RunSummary;
import com.walletdemo.reconciliation.ReconciliationModel.Status;
import com.walletdemo.reconciliation.ReconciliationModel.Trigger;
import com.walletdemo.shared.config.AppProperties;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpMethod;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** Alert email via the Brevo HTTP API (production provider); no Spring context. */
class ReconciliationAlertsTest {

  private MockRestServiceServer brevo;
  private AuditLog audit;
  private ReconciliationAlerts alerts;

  @BeforeEach
  @SuppressWarnings("unchecked")
  void setUp() {
    RestClient.Builder builder = RestClient.builder();
    brevo = MockRestServiceServer.bindTo(builder).build();
    audit = mock(AuditLog.class);
    var props = new AppProperties("https://wallet.example/", null, null, null, null, null, null,
        new AppProperties.Alerts("brevo", "ops@example.com", "alerts@example.com", "brevo-key"));
    alerts = new ReconciliationAlerts(props, mock(ObjectProvider.class), builder, audit);
  }

  @Test
  void sendsOneBrevoEmailWithCountsAndLink() {
    RunSummary run = run(Status.ISSUES, 3);
    brevo.expect(requestTo(ReconciliationAlerts.BREVO_URL))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header("api-key", "brevo-key"))
        .andExpect(jsonPath("$.sender.email").value("alerts@example.com"))
        .andExpect(jsonPath("$.to[0].email").value("ops@example.com"))
        .andExpect(jsonPath("$.subject").value("[Wallet] Reconciliation 2001-08-01: 3 issue(s)"))
        .andExpect(jsonPath("$.textContent").value(org.hamcrest.Matchers.containsString(
            "https://wallet.example/wallet/admin/reconciliation/runs/" + run.id())))
        .andRespond(withSuccess("{\"messageId\":\"m1\"}", org.springframework.http.MediaType.APPLICATION_JSON));

    assertThat(alerts.sendIfNeeded(run)).isTrue();

    brevo.verify();
    verify(audit).record(eq(null), eq(AuditLog.ActorType.SYSTEM), eq("RECONCILIATION_ALERT_SENT"), any(), any());
  }

  @Test
  void providerFailureIsSwallowed() {
    brevo.expect(requestTo(ReconciliationAlerts.BREVO_URL)).andRespond(withServerError());

    assertThat(alerts.sendIfNeeded(run(Status.FAILED, 0))).isFalse();
    verify(audit, never()).record(any(), any(), any(), any(), any());
  }

  @Test
  void cleanRunSendsNothing() {
    assertThat(alerts.sendIfNeeded(run(Status.CLEAN, 0))).isFalse();
    brevo.verify();
  }

  private static RunSummary run(Status status, int issues) {
    return new RunSummary(UUID.randomUUID(), LocalDate.of(2001, 8, 1), Trigger.SCHEDULED, status, false,
        Instant.now(), Instant.now(), 0, issues, true, issues == 0, 100L, 100L,
        status == Status.FAILED ? "bank down" : null,
        issues == 0 ? Map.of() : Map.of("MISSING_IN_WALLET", issues));
  }
}
