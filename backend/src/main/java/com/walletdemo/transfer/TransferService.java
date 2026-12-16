// nexxo-fp: cb2ab388
package com.walletdemo.transfer;

import com.walletdemo.ledger.Account;
import com.walletdemo.ledger.AuditLog;
import com.walletdemo.ledger.JournalCommand;
import com.walletdemo.ledger.LedgerQueries;
import com.walletdemo.ledger.LedgerService;
import com.walletdemo.ledger.PostedEntry;
import com.walletdemo.shared.crypto.Hashing;
import com.walletdemo.shared.money.Money;
import com.walletdemo.shared.web.ApiException;
import com.walletdemo.shared.web.RequestInfo;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * P2P transfer (use cases 4–6): validates, resolves the recipient, then posts one TRANSFER journal entry through
 * {@link LedgerService} with the client's Idempotency-Key and a hash of the request body.
 *
 * <p>Audit: the ledger post and the TRANSFER audit event run in <b>one</b> transaction (LedgerService's
 * TransactionTemplate joins ours), so there is never money moved without its audit row, or the reverse. Replays write
 * no audit row (nothing changed). When two identical requests race, the loser's unique-key violation aborts our
 * transaction; we retry once in a fresh transaction, where the ledger finds the winner's entry and returns it as a
 * replay.
 */
@Service
public class TransferService {

  public static final int MEMO_MAX = 140;

  /** Request body as received. {@code amountMinor} stays a JSON node so 25.5 or "2550" are rejected, not coerced. */
  public record TransferRequest(String recipientEmail, JsonNode amountMinor, String memo) {}

  public record Result(TransactionQueries.Detail transaction, boolean replayed) {}

  private record Valid(String recipientEmail, long amountMinor, String memo) {}

  private final LedgerService ledger;
  private final LedgerQueries ledgerQueries;
  private final Recipients recipients;
  private final TransactionQueries transactions;
  private final AuditLog audit;
  private final TransactionTemplate tx;

  public TransferService(LedgerService ledger, LedgerQueries ledgerQueries, Recipients recipients,
      TransactionQueries transactions, AuditLog audit, PlatformTransactionManager transactionManager) {
    this.ledger = ledger;
    this.ledgerQueries = ledgerQueries;
    this.recipients = recipients;
    this.transactions = transactions;
    this.audit = audit;
    this.tx = new TransactionTemplate(transactionManager);
  }

  public Result transfer(UUID senderId, String idempotencyKeyHeader, TransferRequest body, RequestInfo request) {
    UUID idempotencyKey = parseIdempotencyKey(idempotencyKeyHeader);
    Valid valid = validate(body);
    Account senderWallet = WalletController.walletOf(ledgerQueries, senderId);
    Recipients.Recipient recipient = recipients.find(valid.recipientEmail())
        .orElseThrow(() -> ApiException.unprocessable("unknown-recipient", "Unknown recipient",
            "No wallet user has this email."));
    if (recipient.userId().equals(senderId)) {
      throw ApiException.unprocessable("self-transfer", "Cannot send to yourself",
          "Choose another recipient: you cannot send money to your own wallet.");
    }

    JournalCommand command = JournalCommand.transfer(senderId, idempotencyKey, requestHash(valid), valid.memo(),
        senderWallet.id(), recipient.walletId(), valid.amountMinor());
    PostedEntry entry = postWithAudit(command, senderId, recipient, request);

    // Built from the stored rows in both cases, so a replay returns byte-for-byte the same body.
    TransactionQueries.Detail detail = transactions.detail(entry.id(), senderWallet.id())
        .orElseThrow(() -> new IllegalStateException("posted entry not visible: " + entry.id()));
    return new Result(detail, entry.replayed());
  }

  private PostedEntry postWithAudit(JournalCommand command, UUID senderId, Recipients.Recipient recipient,
      RequestInfo request) {
    for (int attempt = 1; ; attempt++) {
      try {
        return tx.execute(status -> {
          PostedEntry entry = ledger.post(command);
          if (!entry.replayed()) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("journalEntryId", entry.id().toString());
            details.put("amountMinor", command.legs().getLast().amountMinor());
            details.put("recipientUserId", recipient.userId().toString());
            details.put("idempotencyKey", command.idempotencyKey().toString());
            audit.record(senderId, AuditLog.ActorType.USER, "TRANSFER", request, details);
          }
          return entry;
        });
      } catch (DataAccessException | TransactionException e) {
        if (attempt >= 2) {
          throw e;
        }
        // Most likely a concurrent identical request won the unique (initiated_by, idempotency_key): retry → replay.
      }
    }
  }

  /**
   * SHA-256 over a canonical form of the body: normalised email, amount, memo (null → empty), joined by newlines
   * (none of the fields may contain one after validation, so the encoding is unambiguous).
   */
  static String requestHash(Valid v) {
    return Hashing.sha256Hex(v.recipientEmail() + "\n" + v.amountMinor() + "\n" + (v.memo() == null ? "" : v.memo()));
  }

  static UUID parseIdempotencyKey(String header) {
    if (header == null || header.isBlank()) {
      throw ApiException.badRequest("missing-idempotency-key", "The Idempotency-Key header (a UUID) is required.");
    }
    try {
      UUID key = UUID.fromString(header.strip());
      if (!key.toString().equalsIgnoreCase(header.strip())) {
        throw new IllegalArgumentException(); // UUID.fromString accepts short forms like "1-1-1-1-1"
      }
      return key;
    } catch (IllegalArgumentException e) {
      throw ApiException.badRequest("invalid-idempotency-key", "The Idempotency-Key header must be a UUID.");
    }
  }

  private static Valid validate(TransferRequest body) {
    List<Map<String, String>> errors = new ArrayList<>();
    if (body == null) {
      throw invalid(List.of(Map.of("field", "body", "message", "A JSON body is required")));
    }
    String email = Recipients.normaliseEmail(body.recipientEmail());
    if (email.isEmpty()) {
      errors.add(Map.of("field", "recipientEmail", "message", "Recipient email is required"));
    } else if (email.length() > 254 || email.chars().anyMatch(Character::isWhitespace) || !email.contains("@")) {
      errors.add(Map.of("field", "recipientEmail", "message", "Enter a valid email"));
    }
    long amount = 0;
    JsonNode node = body.amountMinor();
    if (node == null || node.isNull()) {
      errors.add(Map.of("field", "amountMinor", "message", "Amount is required"));
    } else if (!node.isIntegralNumber() || !node.canConvertToLong()) {
      errors.add(Map.of("field", "amountMinor", "message", "Amount must be a whole number of cents"));
    } else {
      amount = node.longValue();
      try {
        Money.requireValidAmount(amount);
      } catch (IllegalArgumentException e) {
        errors.add(Map.of("field", "amountMinor", "message", e.getMessage()));
      }
    }
    String memo = body.memo() == null || body.memo().isBlank() ? null : body.memo().strip();
    if (memo != null && memo.length() > MEMO_MAX) {
      errors.add(Map.of("field", "memo", "message", "Memo is limited to " + MEMO_MAX + " characters"));
    } else if (memo != null && memo.chars().anyMatch(Character::isISOControl)) {
      errors.add(Map.of("field", "memo", "message", "Memo cannot contain control characters"));
    }
    if (!errors.isEmpty()) {
      throw invalid(errors);
    }
    return new Valid(email, amount, memo);
  }

  private static ApiException invalid(List<Map<String, String>> errors) {
    return new ApiException(HttpStatus.BAD_REQUEST, "validation", "Invalid request", "Some fields are invalid",
        errors);
  }
}
