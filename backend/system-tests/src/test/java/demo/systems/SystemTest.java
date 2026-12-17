// nexxo-fp: d0e2716d
package demo.systems;

import com.walletdemo.support.TestData;
import java.time.Duration;
import java.util.function.BooleanSupplier;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Base class for cross-system tests: MockMvc and a database client per system, plus the wallet's test data helpers.
 * The databases are shared by all tests in the run: never assume they are empty.
 */
public abstract class SystemTest {

  protected final Systems systems = Systems.get();
  protected final ConfigurableApplicationContext wallet = systems.wallet;
  protected final ConfigurableApplicationContext bank = systems.bank;
  protected final ConfigurableApplicationContext shop = systems.shop;
  protected final MockMvc walletMvc = Systems.mvc(wallet);
  protected final MockMvc bankMvc = Systems.mvc(bank);
  protected final MockMvc shopMvc = Systems.mvc(shop);
  protected final JdbcClient walletDb = Systems.jdbc(wallet);
  protected final JdbcClient bankDb = Systems.jdbc(bank);
  protected final JdbcClient shopDb = Systems.jdbc(shop);
  protected final TestData data = systems.data;

  /** Waits for asynchronous work (webhook delivery) to reach a state. */
  protected static void await(String what, BooleanSupplier condition) {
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
