// nexxo-fp: f2558232
package com.walletdemo.payment;

import com.walletdemo.ledger.Account;
import com.walletdemo.ledger.AuditLog;
import com.walletdemo.ledger.AuditLog.ActorType;
import com.walletdemo.ledger.JournalCommand;
import com.walletdemo.ledger.LedgerErrors;
import com.walletdemo.ledger.LedgerQueries;
import com.walletdemo.ledger.LedgerService;
import com.walletdemo.ledger.PostedEntry;
import com.walletdemo.shared.config.AppProperties;
import com.walletdemo.shared.crypto.Hashing;
import com.walletdemo.shared.money.Money;
import com.walletdemo.shared.security.MerchantPrincipal;
import com.walletdemo.shared.web.ApiException;
import com.walletdemo.shared.web.RequestInfo;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Payment intents (docs/design.md §4 PAYMENT, §6): a merchant pushes an authorization request carrying the payment
 * (PAR, {@code oauth} package), which creates the intent; the customer approves it on the wallet's consent page; the
 * merchant redeems the code for a token and charges it, and the ledger moves the money customer → seller.
 *
 * <p>Confirm is atomic: the intent row is locked {@code FOR UPDATE}, then {@link LedgerService#post} runs inside the
 * same transaction (its TransactionTemplate uses PROPAGATION_REQUIRED, so it joins), then the intent is marked
 * SUCCEEDED. Posting and status change commit or roll back together, so there is no "money moved but intent still
 * CREATED" window after a crash. If such a state ever existed anyway (e.g. an entry posted by another path), the next
 * confirm repairs it: the ledger is idempotent on {@code payment_intent_id} and returns the existing entry, and the
 * intent is then marked SUCCEEDED. Concurrent confirms of one intent queue on the row lock; the later ones see
 * SUCCEEDED and return the same result. Lock order is always intent row, then accounts (ascending id, in the ledger).
 */
@Service
public class PaymentService {

  static final Duration INTENT_TTL = Duration.ofMinutes(15);

  private final PaymentIntents intents;
  private final LedgerService ledger;
  private final LedgerQueries ledgerQueries;
  private final AuditLog audit;
  private final AppProperties props;
  private final Clock clock;
  private final TransactionTemplate tx;

  public PaymentService(PaymentIntents intents, LedgerService ledger, LedgerQueries ledgerQueries, AuditLog audit,
      AppProperties props, Clock clock, PlatformTransactionManager transactionManager) {
    this.intents = intents;
    this.ledger = ledger;
    this.ledgerQueries = ledgerQueries;
    this.audit = audit;
    this.props = props;
    this.clock = clock;
    this.tx = new TransactionTemplate(transactionManager);
  }

  public record CreateIntent(Number amountMinor, String currency, String orderRef, String returnUrl) {}

  /** {@code created} is false when an earlier request with the same Idempotency-Key and body is replayed. */
  public record CreateResult(PaymentIntent intent, boolean created) {}

  /** What the consent page shows: the intent and the customer's balance. */
  public record Preview(PaymentIntent intent, long balanceMinor, String vaNumber) {}

  // ------------------------------------------------------------------------------------------------ merchant side

  public CreateResult create(MerchantPrincipal merchant, String idempotencyKeyHeader, CreateIntent request,
      RequestInfo requestInfo) {
    UUID key = parseIdempotencyKey(idempotencyKeyHeader);
    long amount = validAmount(request.amountMinor());
    if (!Money.CURRENCY.equals(request.currency())) {
      throw ApiException.badRequest("unsupported-currency", "Only USD is supported.");
    }
    String orderRef = request.orderRef() == null ? "" : request.orderRef().strip();
    if (orderRef.isEmpty() || orderRef.length() > 64) {
      throw ApiException.badRequest("invalid-order-ref", "orderRef is required (at most 64 characters).");
    }
    String returnUrl = request.returnUrl() == null ? "" : request.returnUrl().strip();
    String prefix = intents.allowedReturnUrlPrefix(merchant.merchantId())
        .orElseThrow(() -> ApiException.notFound("merchant-not-found", "Unknown merchant."));
    if (returnUrl.length() > 500 || !returnUrl.startsWith(prefix)) {
      throw ApiException.unprocessable("return-url-not-allowed", "Return URL not allowed",
          "returnUrl must start with the merchant's registered prefix " + prefix);
    }
    String hash = requestHash(amount, orderRef, returnUrl);

    return tx.execute(status -> {
      var existing = intents.findByIdempotencyKey(merchant.merchantId(), key);
      if (existing.isEmpty()) {
        UUID id = UUID.randomUUID();
        Instant now = clock.instant();
        if (intents.insert(id, merchant.merchantId(), orderRef, amount, returnUrl, key, hash, now.plus(INTENT_TTL),
            now)) {
          var details = new LinkedHashMap<String, Object>();
          details.put("paymentIntentId", id.toString());
          details.put("merchantId", merchant.merchantId().toString());
          details.put("orderRef", orderRef);
          details.put("amountMinor", amount);
          audit.record(merchant.sellerUserId(), ActorType.MERCHANT, "PAYMENT_INTENT_CREATED", requestInfo, details);
          return new CreateResult(intents.find(id).orElseThrow(), true);
        }
        // A concurrent request with the same key won the insert: fall through to the replay check.
        existing = intents.findByIdempotencyKey(merchant.merchantId(), key);
      }
      PaymentIntent intent = existing.orElseThrow();
      if (!intent.requestHash().equals(hash)) {
        throw LedgerErrors.idempotencyKeyReused();
      }
      return new CreateResult(intent, false);
    });
  }

  /** The merchant's own intent (else 404), with lazy expiry applied. */
  public PaymentIntent getForMerchant(MerchantPrincipal merchant, UUID id) {
    PaymentIntent intent = current(id);
    if (!intent.merchantId().equals(merchant.merchantId())) {
      throw notFound();
    }
    return intent;
  }

  public Instant now() {
    return clock.instant();
  }

  // ------------------------------------------------------------------------------------------------ customer side

  public PaymentIntent get(UUID id) {
    return current(id);
  }

  /** Consent page data for a signed-in customer. */
  public Preview preview(UUID intentId, UUID customerUserId) {
    PaymentIntent intent = current(intentId);
    Account wallet = ledgerQueries.walletOfUser(customerUserId).orElse(null);
    return new Preview(intent, wallet == null ? 0 : wallet.balanceMinor(), wallet == null ? null : wallet.vaNumber());
  }

  /**
   * Checks before the customer's approval turns into an authorization code, so the common failures show on the
   * wallet's page (with a top-up link) instead of after the redirect. {@link #confirm} checks again, under locks.
   */
  public void checkPayable(UUID intentId, UUID customerUserId) {
    Preview preview = preview(intentId, customerUserId);
    PaymentIntent intent = preview.intent();
    if (intent.isSucceeded()) {
      throw ApiException.conflict("payment-already-completed", "This payment was already completed.");
    }
    if (intent.isExpiredAt(clock.instant())) {
      throw expired();
    }
    if (customerUserId.equals(intent.sellerUserId())) {
      throw ownMerchant();
    }
    if (preview.balanceMinor() < intent.amountMinor()) {
      throw ApiException.unprocessable("insufficient-funds", "Not enough money",
          "Not enough money in your wallet. Top up at the bank, then approve again.");
    }
  }

  /**
   * Moves the money for an approved intent (the merchant's charge call). Idempotent: a repeat for the same customer
   * returns the succeeded intent.
   */
  public PaymentIntent confirm(UUID intentId, UUID customerUserId, RequestInfo requestInfo) {
    return tx.execute(status -> {
      PaymentIntent intent = intents.findForUpdate(intentId).orElseThrow(PaymentService::notFound);
      if (intent.isSucceeded()) {
        if (!customerUserId.equals(intent.customerUserId())) {
          throw ApiException.conflict("payment-already-completed", "This payment was already completed.");
        }
        return intent; // idempotent repeat
      }
      Instant now = clock.instant();
      if (intent.isExpiredAt(now)) {
        throw expired();
      }
      if (customerUserId.equals(intent.sellerUserId())) {
        throw ownMerchant();
      }
      Account customerWallet = ledgerQueries.walletOfUser(customerUserId)
          .orElseThrow(() -> ApiException.unprocessable("no-wallet", "No wallet", "This account has no wallet."));
      Account sellerWallet = ledgerQueries.walletOfUser(intent.sellerUserId())
          .orElseThrow(() -> new IllegalStateException("merchant seller has no wallet: " + intent.merchantId()));

      // Joins this transaction. Insufficient funds → 422 ApiException → everything rolls back, intent stays CREATED.
      PostedEntry entry = ledger.post(JournalCommand.payment(intent.id(), customerUserId, customerWallet.id(),
          sellerWallet.id(), intent.amountMinor(), memo(intent)));
      intents.markSucceeded(intent.id(), customerUserId, entry.id(), now);

      var details = new LinkedHashMap<String, Object>();
      details.put("paymentIntentId", intent.id().toString());
      details.put("journalEntryId", entry.id().toString());
      details.put("merchant", intent.merchantName());
      details.put("orderRef", intent.orderRef());
      details.put("amountMinor", intent.amountMinor());
      if (entry.replayed()) {
        details.put("recovered", true); // entry existed before the intent was marked: repaired here
      }
      audit.record(customerUserId, ActorType.USER, "PAYMENT", requestInfo, details);
      return intents.find(intent.id()).orElseThrow();
    });
  }

  // ------------------------------------------------------------------------------------------------ helpers

  private PaymentIntent current(UUID id) {
    PaymentIntent intent = intents.find(id).orElseThrow(PaymentService::notFound);
    Instant now = clock.instant();
    if (PaymentIntent.CREATED.equals(intent.status()) && intent.isExpiredAt(now)) {
      intents.expireIfDue(id, now);
      intent = intents.find(id).orElseThrow(PaymentService::notFound);
    }
    return intent;
  }

  static String memo(PaymentIntent intent) {
    String memo = intent.merchantName() + " order " + intent.orderRef();
    return memo.length() > 140 ? memo.substring(0, 140) : memo;
  }

  /** SHA-256 of the canonical body (fixed field order, one field per line). */
  static String requestHash(long amountMinor, String orderRef, String returnUrl) {
    return Hashing.sha256Hex(amountMinor + "\n" + Money.CURRENCY + "\n" + orderRef + "\n" + returnUrl);
  }

  private static UUID parseIdempotencyKey(String header) {
    if (header == null || header.isBlank()) {
      throw ApiException.badRequest("idempotency-key-required", "Header Idempotency-Key (UUID) is required.");
    }
    try {
      return UUID.fromString(header.strip());
    } catch (IllegalArgumentException e) {
      throw ApiException.badRequest("idempotency-key-invalid", "Idempotency-Key must be a UUID.");
    }
  }

  /** JSON integers only: a fractional number (e.g. 10.5) is rejected, never truncated. */
  private static long validAmount(Number amount) {
    if (!(amount instanceof Integer || amount instanceof Long || amount instanceof Short)) {
      throw ApiException.badRequest("invalid-amount", "amountMinor must be an integer number of cents.");
    }
    try {
      Money.requireValidAmount(amount.longValue());
    } catch (IllegalArgumentException e) {
      throw ApiException.badRequest("invalid-amount", e.getMessage());
    }
    return amount.longValue();
  }

  private static ApiException expired() {
    return ApiException.unprocessable("payment-expired", "Payment expired",
        "This payment has expired. Go back to the shop and check out again.");
  }

  private static ApiException ownMerchant() {
    return ApiException.unprocessable("cannot-pay-own-merchant", "Cannot pay yourself",
        "The merchant's own account cannot pay this order.");
  }

  private static ApiException notFound() {
    return ApiException.notFound("payment-not-found", "Payment not found.");
  }
}
