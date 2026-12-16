// nexxo-fp: c06473db
package com.walletdemo.admin;

import com.walletdemo.admin.TransactionInvestigation.SearchResponse;
import com.walletdemo.admin.TransactionInvestigation.Timeline;
import com.walletdemo.shared.web.ApiException;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Admin transaction investigation (read-only; ROLE_ADMIN via SecurityConfig, docs/design.md §6). */
@RestController
@RequestMapping("/api/admin/transactions")
class AdminTransactionsController {

  private final TransactionInvestigation investigation;

  AdminTransactionsController(TransactionInvestigation investigation) {
    this.investigation = investigation;
  }

  /**
   * Matches journal entry id, user email/name, bank reference, payment intent id, order ref; filters by UTC date
   * range (inclusive) and exact amount in cents. At most 50 results, newest first.
   */
  @GetMapping("/search")
  SearchResponse search(@RequestParam(required = false) String q,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
      @RequestParam(required = false) Long amountMinor) {
    if (q != null && q.length() > 200) {
      throw ApiException.badRequest("invalid-query", "The search text is limited to 200 characters.");
    }
    return investigation.search(q, from, to, amountMinor);
  }

  @GetMapping("/{id}/timeline")
  Timeline timeline(@PathVariable UUID id) {
    return investigation.timeline(id)
        .orElseThrow(() -> ApiException.notFound("transaction-not-found", "Transaction not found."));
  }
}
