// nexxo-fp: 4c234bfb
package com.walletdemo.reconciliation;

import com.walletdemo.reconciliation.ReconciliationModel.RunSummary;
import com.walletdemo.reconciliation.ReconciliationModel.Trigger;
import com.walletdemo.shared.web.ApiException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import net.javacrumbs.shedlock.core.DefaultLockingTaskExecutor;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.LockingTaskExecutor;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The three triggers of reconciliation (docs/design.md §7), all under the same ShedLock lock so only one instance
 * reconciles at a time: the in-app daily schedule, the external cron ({@code /internal/jobs/reconcile}) and the admin
 * "Run now".
 */
@Component
public class ReconciliationJob {

  public static final String LOCK_NAME = "daily-reconciliation";
  private static final Duration LOCK_AT_MOST = Duration.ofMinutes(10);

  private final ReconciliationService service;
  private final LockingTaskExecutor locks;
  private final Clock clock;

  public ReconciliationJob(ReconciliationService service, LockProvider lockProvider, Clock clock) {
    this.service = service;
    this.locks = new DefaultLockingTaskExecutor(lockProvider);
    this.clock = clock;
  }

  /**
   * 01:00 UTC every day, for yesterday. lockAtLeastFor keeps the lock 30 s so another pod whose clock is a little
   * behind does not start the same job right after this one finishes.
   */
  @Scheduled(cron = "0 0 1 * * *", zone = "UTC")
  @SchedulerLock(name = LOCK_NAME, lockAtMostFor = "10m", lockAtLeastFor = "30s")
  public void scheduledRun() {
    service.run(yesterday(), Trigger.SCHEDULED, null);
  }

  /**
   * Runs now under the lock (no minimum hold, so an admin can re-run right after a run).
   *
   * @throws ApiException 409 reconciliation-running when another run holds the lock
   */
  public RunSummary runNow(LocalDate businessDate, Trigger trigger, UUID actorOrNull) {
    if (businessDate.isAfter(LocalDate.now(clock))) {
      throw ApiException.badRequest("invalid-business-date", "The business date cannot be in the future.");
    }
    LockingTaskExecutor.TaskResult<RunSummary> result;
    try {
      result = locks.executeWithLock(() -> service.run(businessDate, trigger, actorOrNull),
          new LockConfiguration(Instant.now(), LOCK_NAME, LOCK_AT_MOST, Duration.ZERO));
    } catch (RuntimeException | Error e) {
      throw e;
    } catch (Throwable t) {
      throw new IllegalStateException(t);
    }
    if (!result.wasExecuted()) {
      throw new ApiException(HttpStatus.CONFLICT, "reconciliation-running", "Reconciliation running",
          "A reconciliation run is in progress. Try again in a moment.");
    }
    return result.getResult();
  }

  /** Yesterday in UTC (the clock bean is UTC). */
  public LocalDate yesterday() {
    return LocalDate.now(clock.withZone(java.time.ZoneOffset.UTC)).minusDays(1);
  }
}
