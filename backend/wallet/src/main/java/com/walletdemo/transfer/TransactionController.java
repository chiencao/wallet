// nexxo-fp: 66196c1a
package com.walletdemo.transfer;

import com.walletdemo.ledger.LedgerQueries;
import com.walletdemo.shared.security.CurrentUser;
import com.walletdemo.shared.web.ApiException;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** History and detail of the signed-in user's own wallet. Entries the user is not a party to are 404 (not 403). */
@RestController
public class TransactionController {

  private final LedgerQueries ledgerQueries;
  private final TransactionQueries transactions;

  public TransactionController(LedgerQueries ledgerQueries, TransactionQueries transactions) {
    this.ledgerQueries = ledgerQueries;
    this.transactions = transactions;
  }

  @GetMapping("/api/transactions")
  TransactionQueries.Page history(Authentication auth, @RequestParam(required = false) String cursor,
      @RequestParam(required = false) String limit) {
    int size = parseLimit(limit);
    UUID walletId = WalletController.walletOf(ledgerQueries, CurrentUser.id(auth)).id();
    return transactions.history(walletId, cursor, size);
  }

  @GetMapping("/api/transactions/{id}")
  TransactionQueries.Detail detail(Authentication auth, @PathVariable String id) {
    UUID entryId = parseUuid(id);
    UUID walletId = WalletController.walletOf(ledgerQueries, CurrentUser.id(auth)).id();
    return transactions.detail(entryId, walletId)
        .orElseThrow(TransactionController::notFound);
  }

  /** Parsed by hand: a type-mismatch from Spring would not render as our problem+json. */
  private static int parseLimit(String limit) {
    if (limit == null || limit.isBlank()) {
      return TransactionQueries.DEFAULT_LIMIT;
    }
    try {
      int size = Integer.parseInt(limit.strip());
      if (size >= 1 && size <= TransactionQueries.MAX_LIMIT) {
        return size;
      }
    } catch (NumberFormatException ignored) {
      // fall through
    }
    throw ApiException.badRequest("invalid-limit", "limit must be between 1 and " + TransactionQueries.MAX_LIMIT);
  }

  private static UUID parseUuid(String id) {
    try {
      return UUID.fromString(id);
    } catch (IllegalArgumentException e) {
      throw notFound();
    }
  }

  private static ApiException notFound() {
    return ApiException.notFound("transaction-not-found", "No such transaction in your wallet.");
  }
}
