// nexxo-fp: 0d504e76
package com.walletdemo.ledger;

import com.walletdemo.shared.web.ApiException;

/** Ledger business errors (422 problem+json). */
public final class LedgerErrors {

  private LedgerErrors() {}

  public static ApiException insufficientFunds() {
    return ApiException.unprocessable("insufficient-funds", "Insufficient funds",
        "Your balance is too low for this amount.");
  }

  public static ApiException idempotencyKeyReused() {
    return ApiException.unprocessable("idempotency-key-reused", "Idempotency key reused",
        "This Idempotency-Key was already used with a different request.");
  }
}
