// nexxo-fp: fc7e7a59
package com.walletdemo.bankintegration;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * Wallet → bank: reads the wallet's pooled account statement through the bank API
 * (OAuth 2.0 client credentials + private_key_jwt, docs/design.md §3). Implemented by the bankintegration module;
 * used by reconciliation. Contract frozen in Phase 0.
 */
public interface BankStatementClient {

  /** Statement of the pooled account for one UTC business day. Throws {@link BankUnavailableException} on failure. */
  BankStatement fetchStatement(LocalDate businessDate);

  record BankStatement(LocalDate date, long openingMinor, long closingMinor, List<Entry> entries) {}

  record Entry(String reference, String vaNumber, long amountMinor, Instant createdAt) {}

  class BankUnavailableException extends RuntimeException {
    public BankUnavailableException(String message, Throwable cause) {
      super(message, cause);
    }
  }
}
