// nexxo-fp: 7ea8c31b
package com.walletdemo.reconciliation;

import com.walletdemo.ledger.AuditLog;
import com.walletdemo.reconciliation.ReconciliationModel.RunSummary;
import com.walletdemo.reconciliation.ReconciliationModel.Status;
import com.walletdemo.shared.config.AppProperties;
import com.walletdemo.shared.web.RequestInfo;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.MediaType;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * One email per run with issues (or a failed run) to the admin. Provider {@code smtp} uses JavaMailSender (Mailpit
 * locally); {@code brevo} uses Brevo's HTTP API (production host blocks SMTP). Best effort: a sending failure is
 * logged and never fails the run.
 */
@Component
public class ReconciliationAlerts {

  static final String BREVO_URL = "https://api.brevo.com/v3/smtp/email";
  private static final Logger log = LoggerFactory.getLogger(ReconciliationAlerts.class);

  private final AppProperties props;
  private final ObjectProvider<JavaMailSender> mailSender;
  private final RestClient http;
  private final AuditLog audit;

  public ReconciliationAlerts(AppProperties props, ObjectProvider<JavaMailSender> mailSender,
      RestClient.Builder http, AuditLog audit) {
    this.props = props;
    this.mailSender = mailSender;
    this.http = http.build();
    this.audit = audit;
  }

  /** Sends the alert if the run needs attention. Returns true when an email was sent. */
  public boolean sendIfNeeded(RunSummary run) {
    if (run.status() != Status.ISSUES && run.status() != Status.FAILED) {
      return false;
    }
    var alerts = props.alerts();
    String to = alerts == null ? null : alerts.adminEmail();
    if (to == null || to.isBlank()) {
      log.warn("Reconciliation run {} needs attention but app.alerts.admin-email is not set", run.id());
      return false;
    }
    String subject = subject(run);
    String body = body(run);
    String provider = alerts.provider() == null ? "smtp" : alerts.provider().strip().toLowerCase();
    try {
      if (provider.equals("brevo")) {
        sendBrevo(alerts.fromEmail(), to, subject, body);
      } else {
        sendSmtp(alerts.fromEmail(), to, subject, body);
      }
      audit.record(null, AuditLog.ActorType.SYSTEM, "RECONCILIATION_ALERT_SENT", RequestInfo.system(),
          Map.of("runId", run.id().toString(), "businessDate", run.businessDate().toString(),
              "provider", provider, "status", run.status().name(), "issueCount", run.issueCount()));
      return true;
    } catch (RuntimeException e) {
      log.error("Could not send reconciliation alert for run {} via {}", run.id(), provider, e);
      return false;
    }
  }

  static String subject(RunSummary run) {
    if (run.status() == Status.FAILED) {
      return "[Wallet] Reconciliation " + run.businessDate() + ": run FAILED";
    }
    return "[Wallet] Reconciliation " + run.businessDate() + ": " + run.issueCount() + " issue(s)";
  }

  String body(RunSummary run) {
    var text = new StringBuilder();
    text.append("Reconciliation for ").append(run.businessDate()).append(" (trigger ").append(run.trigger())
        .append(") finished with status ").append(run.status()).append(".\n\n");
    if (run.error() != null) {
      text.append("Error: ").append(run.error()).append("\n\n");
    }
    text.append("Issues: ").append(run.issueCount()).append('\n');
    run.issuesByKind().forEach((kind, n) -> text.append("  ").append(kind).append(": ").append(n).append('\n'));
    text.append("Matched bank entries: ").append(run.matchedCount()).append('\n');
    text.append("Ledger integrity: ").append(okText(run.ledgerOk())).append('\n');
    text.append("Bank balance check: ").append(okText(run.balanceOk())).append("\n\n");
    text.append("Open the run: ").append(link(run)).append('\n');
    return text.toString();
  }

  String link(RunSummary run) {
    String base = props.baseUrl() == null ? "" : props.baseUrl().replaceAll("/+$", "");
    return base + "/wallet/admin/reconciliation/runs/" + run.id();
  }

  private static String okText(Boolean ok) {
    return ok == null ? "not checked" : ok ? "OK" : "FAILED";
  }

  private void sendSmtp(String from, String to, String subject, String body) {
    JavaMailSender sender = mailSender.getIfAvailable();
    if (sender == null) {
      throw new IllegalStateException("no JavaMailSender configured (spring.mail.host)");
    }
    var message = new SimpleMailMessage();
    message.setFrom(from);
    message.setTo(to);
    message.setSubject(subject);
    message.setText(body);
    sender.send(message);
  }

  private void sendBrevo(String from, String to, String subject, String body) {
    String apiKey = props.alerts().brevoApiKey();
    if (apiKey == null || apiKey.isBlank()) {
      throw new IllegalStateException("app.alerts.brevo-api-key is not set");
    }
    http.post().uri(BREVO_URL)
        .header("api-key", apiKey)
        .contentType(MediaType.APPLICATION_JSON)
        .accept(MediaType.APPLICATION_JSON)
        .body(Map.of(
            "sender", Map.of("email", from),
            "to", List.of(Map.of("email", to)),
            "subject", subject,
            "textContent", body))
        .retrieve()
        .toBodilessEntity();
  }
}
