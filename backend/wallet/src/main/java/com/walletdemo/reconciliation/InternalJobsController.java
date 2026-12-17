// nexxo-fp: 8b6f9744
package com.walletdemo.reconciliation;

import com.walletdemo.reconciliation.ReconciliationModel.RunSummary;
import com.walletdemo.reconciliation.ReconciliationModel.Trigger;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * External scheduler entry point (GitHub Actions cron at 01:05 UTC; it also wakes a sleeping free host).
 * Authenticated by the cron token (ROLE_SCHEDULER, SecurityConfig).
 */
@RestController
class InternalJobsController {

  private final ReconciliationJob job;

  InternalJobsController(ReconciliationJob job) {
    this.job = job;
  }

  /** Reconciles {@code date} (ISO, default yesterday UTC) and returns the run; 409 while another run holds the lock. */
  @PostMapping("/internal/jobs/reconcile")
  RunSummary reconcile(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
    return job.runNow(date == null ? job.yesterday() : date, Trigger.EXTERNAL, null);
  }
}
