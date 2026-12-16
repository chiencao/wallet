// nexxo-fp: 57f077dc
package com.walletdemo.transfer;

import com.walletdemo.ledger.Account;
import com.walletdemo.ledger.LedgerQueries;
import com.walletdemo.shared.security.CurrentUser;
import com.walletdemo.shared.web.ApiException;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The signed-in user's wallet and the recipient lookup used by the "Send" form (USER role, URL rule). */
@RestController
public class WalletController {

  public record WalletView(UUID accountId, String vaNumber, String currency, long balanceMinor) {}

  /** Only what the sender needs to confirm the right person: no id, no full email. */
  public record RecipientView(String displayName, String emailMasked) {}

  private final LedgerQueries ledgerQueries;
  private final Recipients recipients;

  public WalletController(LedgerQueries ledgerQueries, Recipients recipients) {
    this.ledgerQueries = ledgerQueries;
    this.recipients = recipients;
  }

  @GetMapping("/api/wallet")
  WalletView wallet(Authentication auth) {
    Account wallet = walletOf(ledgerQueries, CurrentUser.id(auth));
    return new WalletView(wallet.id(), wallet.vaNumber(), wallet.currency(), wallet.balanceMinor());
  }

  @GetMapping("/api/recipients")
  RecipientView recipient(@RequestParam String email) {
    return recipients.find(email)
        .map(r -> new RecipientView(r.displayName(), r.emailMasked()))
        .orElseThrow(() -> ApiException.notFound("recipient-not-found", "No wallet user has this email."));
  }

  static Account walletOf(LedgerQueries ledgerQueries, UUID userId) {
    return ledgerQueries.walletOfUser(userId)
        .orElseThrow(() -> ApiException.notFound("wallet-not-found", "You do not have a wallet."));
  }
}
