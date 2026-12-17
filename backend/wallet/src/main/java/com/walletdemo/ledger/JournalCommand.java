// nexxo-fp: c95c7019
package com.walletdemo.ledger;

import java.util.List;
import java.util.UUID;

/**
 * A request to post one journal entry. Exactly one idempotency anchor is normally set:
 * {@code idempotencyKey} + {@code requestHash} (client retries, scoped to {@code initiatedBy}),
 * {@code externalRef} (bank reference) or {@code paymentIntentId} (one payment per intent).
 */
public record JournalCommand(
    JournalType type,
    UUID initiatedBy,
    UUID idempotencyKey,
    String requestHash,
    String externalRef,
    UUID paymentIntentId,
    String memo,
    List<Leg> legs) {

  public static JournalCommand transfer(UUID initiatedBy, UUID idempotencyKey, String requestHash, String memo,
      UUID fromAccount, UUID toAccount, long amountMinor) {
    return new JournalCommand(JournalType.TRANSFER, initiatedBy, idempotencyKey, requestHash, null, null, memo,
        List.of(Leg.debit(fromAccount, amountMinor), Leg.credit(toAccount, amountMinor)));
  }

  public static JournalCommand bankDeposit(String bankReference, UUID settlementAccount, UUID walletAccount,
      long amountMinor, UUID initiatedBy, String memo) {
    return new JournalCommand(JournalType.BANK_DEPOSIT, initiatedBy, null, null, bankReference, null, memo,
        List.of(Leg.debit(settlementAccount, amountMinor), Leg.credit(walletAccount, amountMinor)));
  }

  public static JournalCommand payment(UUID paymentIntentId, UUID customerUserId, UUID customerAccount,
      UUID sellerAccount, long amountMinor, String memo) {
    return new JournalCommand(JournalType.PAYMENT, customerUserId, null, null, null, paymentIntentId, memo,
        List.of(Leg.debit(customerAccount, amountMinor), Leg.credit(sellerAccount, amountMinor)));
  }
}
