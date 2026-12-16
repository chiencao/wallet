// nexxo-fp: 873bd1b3
package com.walletdemo.bankintegration;

import com.walletdemo.support.IntegrationTest;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.time.Duration;
import java.util.function.BooleanSupplier;
import org.springframework.test.context.TestPropertySource;

/**
 * {@link IntegrationTest} where the bank and the wallet really call each other over HTTP, on the random port of the
 * test server. The URLs hold a {@code ${local.server.port}} placeholder: the bank and wallet clients resolve their URL
 * per call (the port is known only once the server has started). Every class using this annotation shares one Spring
 * context (a second one next to the plain {@code @IntegrationTest} context, with its own Postgres container).
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@IntegrationTest
@TestPropertySource(properties = {
    "app.bank.base-url=http://localhost:${local.server.port}/bank",
    "app.bank-sim.wallet-webhook-url=http://localhost:${local.server.port}/api/webhooks/bank"})
public @interface BankHttpTest {

  /** Waits for asynchronous work (webhook delivery) to reach a state. */
  final class Await {
    private Await() {}

    public static void until(String what, BooleanSupplier condition) {
      long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
      while (!condition.getAsBoolean()) {
        if (System.nanoTime() > deadline) {
          throw new AssertionError("Timed out waiting for: " + what);
        }
        try {
          Thread.sleep(100);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new AssertionError(e);
        }
      }
    }
  }
}
