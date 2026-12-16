// nexxo-fp: a258d973
package com.walletdemo.ledger;

import java.util.UUID;

public record Account(UUID id, UUID userId, String type, String vaNumber, String currency, long balanceMinor) {

  public static final String USER_WALLET = "USER_WALLET";
  public static final String BANK_SETTLEMENT = "BANK_SETTLEMENT";

  public boolean isUserWallet() {
    return USER_WALLET.equals(type);
  }
}
