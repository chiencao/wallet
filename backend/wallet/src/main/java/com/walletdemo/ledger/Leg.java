// nexxo-fp: 2b7931e7
package com.walletdemo.ledger;

import java.util.UUID;

/** One side of a journal entry: negative = money leaves the account, positive = money enters. */
public record Leg(UUID accountId, long amountMinor) {

  public static Leg debit(UUID accountId, long amountMinor) {
    return new Leg(accountId, -amountMinor);
  }

  public static Leg credit(UUID accountId, long amountMinor) {
    return new Leg(accountId, amountMinor);
  }
}
