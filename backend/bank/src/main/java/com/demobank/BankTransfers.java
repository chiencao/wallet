// nexxo-fp: 995c35a6
package com.demobank;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The bank's own records ({@code bank.transfers}). Only the bank module reads or writes this schema. */
@Repository
public class BankTransfers {

  /** The bank's single business customer: the wallet company's pooled account. Every virtual account belongs to it. */
  public static final String POOLED_ACCOUNT = "WALLET-POOL-USD";

  private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);

  public enum Chaos { NONE, DROP, DUPLICATE }

  public enum WebhookStatus { PENDING, DELIVERED, FAILED, SUPPRESSED }

  public record Transfer(String reference, String vaNumber, long amountMinor, String currency, Instant createdAt,
      WebhookStatus webhookStatus, int webhookAttempts, Chaos chaos, String webhookLastAnswer) {}

  private static final RowMapper<Transfer> MAPPER = (rs, n) -> new Transfer(
      rs.getString("reference"), rs.getString("va_number"), rs.getLong("amount_minor"), rs.getString("currency"),
      rs.getTimestamp("created_at").toInstant(), WebhookStatus.valueOf(rs.getString("webhook_status")),
      rs.getInt("webhook_attempts"), Chaos.valueOf(rs.getString("chaos")), rs.getString("webhook_last_answer"));

  private static final String COLUMNS =
      "reference, va_number, amount_minor, currency, created_at, webhook_status, webhook_attempts, chaos,"
      + " webhook_last_answer";

  private final JdbcClient jdbc;
  private final Clock clock;

  public BankTransfers(JdbcClient jdbc, Clock clock) {
    this.jdbc = jdbc;
    this.clock = clock;
  }

  /** Records an incoming transfer with a new reference {@code BNK-YYYYMMDD-NNNNNN} (sender unknown). */
  public Transfer createIncoming(String vaNumber, long amountMinor, Chaos chaos) {
    return createIncoming(vaNumber, amountMinor, chaos, null);
  }

  /** {@code customerId}: the bank customer who sent it, or null for a guest. */
  public Transfer createIncoming(String vaNumber, long amountMinor, Chaos chaos, Integer customerId) {
    Instant now = clock.instant();
    long seq = jdbc.sql("SELECT nextval('bank.transfer_ref_seq')").query(Long.class).single();
    String reference = "BNK-" + DAY.format(now) + "-" + String.format("%06d", seq);
    WebhookStatus status = chaos == Chaos.DROP ? WebhookStatus.SUPPRESSED : WebhookStatus.PENDING;
    jdbc.sql("""
            INSERT INTO bank.transfers
              (reference, va_number, amount_minor, direction, created_at, webhook_status, chaos, customer_id)
            VALUES (:ref, :va, :amount, 'IN', :at, :status, :chaos, :customer)""")
        .param("customer", customerId, java.sql.Types.INTEGER)
        .param("ref", reference).param("va", vaNumber).param("amount", amountMinor)
        .param("at", Timestamp.from(now)).param("status", status.name()).param("chaos", chaos.name())
        .update();
    return new Transfer(reference, vaNumber, amountMinor, "USD", now, status, 0, chaos, null);
  }

  public Optional<Transfer> find(String reference) {
    return jdbc.sql("SELECT " + COLUMNS + " FROM bank.transfers WHERE reference = :ref")
        .param("ref", reference).query(MAPPER).optional();
  }

  public List<Transfer> latest(int limit) {
    return jdbc.sql("SELECT " + COLUMNS + " FROM bank.transfers ORDER BY created_at DESC, reference DESC LIMIT :n")
        .param("n", limit).query(MAPPER).list();
  }

  /** The latest transfers sent by {@code customerId} (null: by guests and the opening balances). */
  public List<Transfer> latestOf(Integer customerId, int limit) {
    return jdbc.sql("SELECT " + COLUMNS + """
             FROM bank.transfers WHERE customer_id IS NOT DISTINCT FROM :c
            ORDER BY created_at DESC, reference DESC LIMIT :n""")
        .param("c", customerId, java.sql.Types.INTEGER).param("n", limit).query(MAPPER).list();
  }

  public void markPending(String reference) {
    jdbc.sql("UPDATE bank.transfers SET webhook_status = 'PENDING' WHERE reference = :ref")
        .param("ref", reference).update();
  }

  public void recordDelivery(String reference, WebhookStatus status, int attempts, String lastAnswer) {
    jdbc.sql("""
            UPDATE bank.transfers SET webhook_status = :status, webhook_attempts = webhook_attempts + :n,
              webhook_last_answer = :answer
            WHERE reference = :ref""")
        .param("status", status.name()).param("n", attempts).param("ref", reference)
        .param("answer", lastAnswer == null || lastAnswer.length() <= 120 ? lastAnswer : lastAnswer.substring(0, 120))
        .update();
  }

  /** Incoming transfers of one UTC day, oldest first. */
  public List<Transfer> incomingOn(LocalDate day) {
    return jdbc.sql("SELECT " + COLUMNS + """
             FROM bank.transfers
            WHERE direction = 'IN' AND created_at >= :from AND created_at < :to
            ORDER BY created_at, reference""")
        .param("from", startOf(day)).param("to", startOf(day.plusDays(1)))
        .query(MAPPER).list();
  }

  /** Pooled account balance at the start of a UTC day (sum of all earlier incoming transfers). */
  public long balanceBefore(LocalDate day) {
    return jdbc.sql("""
            SELECT COALESCE(SUM(amount_minor), 0) FROM bank.transfers WHERE direction = 'IN' AND created_at < :from""")
        .param("from", startOf(day)).query(Long.class).single();
  }

  private static Timestamp startOf(LocalDate day) {
    return Timestamp.from(day.atStartOfDay(ZoneOffset.UTC).toInstant());
  }
}
