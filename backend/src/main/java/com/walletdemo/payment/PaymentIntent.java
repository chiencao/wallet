// nexxo-fp: be65d777
package com.walletdemo.payment;

import java.time.Instant;
import java.util.UUID;

/** One row of {@code wallet.payment_intents}, joined with its merchant. */
public record PaymentIntent(
    UUID id,
    UUID merchantId,
    String merchantName,
    UUID sellerUserId,
    String orderRef,
    long amountMinor,
    String currency,
    String status,
    String returnUrl,
    UUID idempotencyKey,
    String requestHash,
    UUID customerUserId,
    UUID journalEntryId,
    Instant expiresAt,
    Instant createdAt) {

  public static final String CREATED = "CREATED";
  public static final String SUCCEEDED = "SUCCEEDED";
  public static final String EXPIRED = "EXPIRED";

  public boolean isSucceeded() {
    return SUCCEEDED.equals(status);
  }

  /** CREATED past {@code expires_at} counts as EXPIRED even before the row is updated (lazy expiry). */
  public boolean isExpiredAt(Instant now) {
    return EXPIRED.equals(status) || (CREATED.equals(status) && !now.isBefore(expiresAt));
  }

  public String effectiveStatus(Instant now) {
    return isExpiredAt(now) ? EXPIRED : status;
  }

  /** Where the wallet sends the customer back after paying: the merchant's return URL + {@code paymentId}. */
  public String redirectUrl() {
    return returnUrl + (returnUrl.contains("?") ? "&" : "?") + "paymentId=" + id;
  }
}
