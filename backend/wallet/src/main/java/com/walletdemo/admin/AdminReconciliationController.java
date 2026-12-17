// nexxo-fp: d59b4d4f
package com.walletdemo.admin;

import com.walletdemo.admin.ReconciliationItemResolver.Action;
import com.walletdemo.ledger.LedgerQueries;
import com.walletdemo.reconciliation.ReconciliationJob;
import com.walletdemo.reconciliation.ReconciliationModel.Item;
import com.walletdemo.reconciliation.ReconciliationModel.RunDetail;
import com.walletdemo.reconciliation.ReconciliationModel.RunSummary;
import com.walletdemo.reconciliation.ReconciliationModel.Trigger;
import com.walletdemo.reconciliation.ReconciliationRuns;
import com.walletdemo.reconciliation.RunCursor;
import com.walletdemo.shared.security.CurrentUser;
import com.walletdemo.shared.web.ApiException;
import com.walletdemo.shared.web.RequestInfo;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Admin reconciliation dashboard API (ROLE_ADMIN via SecurityConfig, docs/design.md §6). */
@RestController
@RequestMapping("/api/admin/reconciliation")
class AdminReconciliationController {

  private static final int PAGE_SIZE = 20;

  private final ReconciliationRuns runs;
  private final ReconciliationJob job;
  private final ReconciliationItemResolver resolver;
  private final LedgerQueries ledger;

  AdminReconciliationController(ReconciliationRuns runs, ReconciliationJob job, ReconciliationItemResolver resolver,
      LedgerQueries ledger) {
    this.runs = runs;
    this.job = job;
    this.resolver = resolver;
    this.ledger = ledger;
  }

  /**
   * Dashboard tiles. {@code settlementBalanceMinor} is live (−BANK_SETTLEMENT = what the bank should hold now);
   * {@code bankClosingMinor} is the closing balance from the last run's statement.
   */
  record Summary(RunSummary lastRun, int openIssues, Boolean ledgerOk, Boolean balanceOk, long settlementBalanceMinor,
      Long bankClosingMinor, LocalDate bankClosingDate) {}

  @GetMapping("/summary")
  Summary summary() {
    RunSummary last = runs.lastRun().orElse(null);
    return new Summary(last, runs.openIssueCount(),
        last == null ? null : last.ledgerOk(),
        last == null ? null : last.balanceOk(),
        -ledger.bankSettlement().balanceMinor(),
        last == null ? null : last.bankClosingMinor(),
        last == null || last.bankClosingMinor() == null ? null : last.businessDate());
  }

  @GetMapping("/runs")
  ReconciliationRuns.Page list(@RequestParam(required = false) String cursor) {
    if (cursor == null || cursor.isBlank()) {
      return runs.runs(null, null, PAGE_SIZE);
    }
    RunCursor c = RunCursor.decode(cursor);
    return runs.runs(c.startedAt(), c.id(), PAGE_SIZE);
  }

  @GetMapping("/runs/{id}")
  RunDetail detail(@PathVariable UUID id) {
    return runs.detail(id).orElseThrow(() -> ApiException.notFound("run-not-found", "Reconciliation run not found."));
  }

  record RunRequest(@NotNull LocalDate businessDate) {}

  /** "Run now": runs synchronously under the single-instance lock; 409 reconciliation-running if one is running. */
  @PostMapping("/runs")
  @ResponseStatus(HttpStatus.ACCEPTED)
  RunSummary runNow(@Valid @RequestBody RunRequest body, Authentication auth) {
    return job.runNow(body.businessDate(), Trigger.MANUAL, CurrentUser.id(auth));
  }

  record ResolveRequest(@NotBlank String action, @NotBlank @Size(max = 500) String note) {}

  private static Action parseAction(String action) {
    try {
      return Action.valueOf(action.strip());
    } catch (IllegalArgumentException e) {
      throw ApiException.badRequest("invalid-action", "action must be POST_MISSING_DEPOSIT or MARK_RESOLVED.");
    }
  }

  @PostMapping("/items/{id}/resolve")
  Item resolve(@PathVariable long id, @Valid @RequestBody ResolveRequest body, Authentication auth,
      HttpServletRequest request) {
    return resolver.resolve(id, parseAction(body.action()), body.note().strip(), CurrentUser.id(auth),
        RequestInfo.of(request));
  }
}
