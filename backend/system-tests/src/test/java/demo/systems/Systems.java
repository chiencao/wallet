// nexxo-fp: 3bab028a
package demo.systems;

import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

import com.demobank.BankApplication;
import com.gadgethub.ShopApplication;
import com.walletdemo.WalletPlatformApplication;
import com.walletdemo.shared.crypto.Hashing;
import com.walletdemo.shared.crypto.Keys;
import com.walletdemo.support.TestData;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

/**
 * The three systems, started once per test JVM: one Postgres container holding three databases (the same init script
 * as docker compose: each system has its own login and cannot connect to the others' databases), then the bank, the
 * wallet and the shop, each in its own Spring context on its own port with only its own secrets. They call each other
 * over real HTTP on localhost, exactly as configured in production (only the URLs differ).
 */
public final class Systems {

  static final String WEBHOOK_SECRET = "whsec_" + Hashing.randomToken(24);  // bank and wallet both hold it
  static final String SHOP_CLIENT_SECRET = "sk_test_" + Hashing.randomToken(24); // shop holds it; wallet its hash
  static final String CRON_TOKEN = "cron_" + Hashing.randomToken(24);

  private static Systems instance;

  final PostgreSQLContainer postgres;
  final int walletPort;
  final int bankPort;
  final int shopPort;
  final ConfigurableApplicationContext wallet;
  final ConfigurableApplicationContext bank;
  final ConfigurableApplicationContext shop;
  final TestData data;

  static synchronized Systems get() {
    if (instance == null) {
      instance = new Systems();
      Runtime.getRuntime().addShutdownHook(new Thread(instance::stop));
    }
    return instance;
  }

  private Systems() {
    postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"))
        .withCopyFileToContainer(MountableFile.forHostPath(Path.of("..", "..", "docker", "postgres-init.sql")),
            "/docker-entrypoint-initdb.d/init.sql");
    postgres.start();
    int[] ports = freePorts(3);
    walletPort = ports[0];
    bankPort = ports[1];
    shopPort = ports[2];

    KeyPair walletClientKey = Keys.generateEcKeyPair(); // wallet's key for private_key_jwt; bank gets the public half
    KeyPair bankTokenKey = Keys.generateEcKeyPair();
    KeyPair walletJwtKey = Keys.generateEcKeyPair();

    bank = BankApplication.app().run(args(Map.of(
        "server.port", bankPort,
        "spring.datasource.url", jdbcUrl("bank"),
        "spring.datasource.username", "bank",
        "spring.datasource.password", "bank",
        "bank.base-url", url(bankPort),
        "bank.wallet-webhook-url", url(walletPort) + "/api/webhooks/bank",
        "bank.webhook-secret", WEBHOOK_SECRET,
        "bank.token-signing-private-key", Keys.toBase64(bankTokenKey.getPrivate()),
        "bank.token-signing-public-key", Keys.toBase64(bankTokenKey.getPublic()),
        "bank.clients.wallet-app.public-key", Keys.toBase64(walletClientKey.getPublic()))));

    Map<String, Object> walletProps = new LinkedHashMap<>();
    walletProps.put("server.port", walletPort);
    walletProps.put("spring.datasource.url", jdbcUrl("wallet"));
    walletProps.put("spring.datasource.username", "wallet");
    walletProps.put("spring.datasource.password", "wallet");
    walletProps.put("app.base-url", url(walletPort));
    walletProps.put("app.security.jwt.private-key", Keys.toBase64(walletJwtKey.getPrivate()));
    walletProps.put("app.security.jwt.public-key", Keys.toBase64(walletJwtKey.getPublic()));
    walletProps.put("app.security.cookie-secure", false);
    walletProps.put("app.security.cron-token", CRON_TOKEN);
    walletProps.put("app.bank.base-url", url(bankPort));
    walletProps.put("app.bank.public-url", url(bankPort));
    walletProps.put("app.bank.client-private-key", Keys.toBase64(walletClientKey.getPrivate()));
    walletProps.put("app.bank.webhook-secret", WEBHOOK_SECRET);
    walletProps.put("app.seed-merchant.client-secret-sha256", Hashing.sha256Hex(SHOP_CLIENT_SECRET));
    walletProps.put("app.seed-merchant.return-url-prefix", url(shopPort) + "/");
    walletProps.put("app.alerts.provider", "smtp");
    walletProps.put("spring.mail.host", "localhost");
    walletProps.put("spring.mail.port", 1); // nothing listens: alerts are best-effort and logged
    wallet = WalletPlatformApplication.app().run(args(walletProps));

    shop = ShopApplication.app().run(args(Map.of(
        "server.port", shopPort,
        "spring.datasource.url", jdbcUrl("shop"),
        "spring.datasource.username", "shop",
        "spring.datasource.password", "shop",
        "shop.base-url", url(shopPort),
        "shop.wallet-api-url", url(walletPort),
        "shop.wallet-public-url", url(walletPort),
        "shop.client-secret", SHOP_CLIENT_SECRET)));

    data = wallet.getAutowireCapableBeanFactory().createBean(TestData.class);
  }

  static String url(int port) {
    return "http://localhost:" + port;
  }

  String jdbcUrl(String database) {
    return "jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432) + "/" + database;
  }

  static MockMvc mvc(ConfigurableApplicationContext context) {
    return MockMvcBuilders.webAppContextSetup((WebApplicationContext) context).apply(springSecurity()).build();
  }

  static JdbcClient jdbc(ConfigurableApplicationContext context) {
    return JdbcClient.create(context.getBean(DataSource.class));
  }

  private void stop() {
    for (var context : List.of(shop, wallet, bank)) {
      context.close();
    }
    postgres.stop();
  }

  private static String[] args(Map<String, ?> properties) {
    List<String> args = new ArrayList<>();
    args.add("--spring.main.banner-mode=off");
    properties.forEach((k, v) -> args.add("--" + k + "=" + v));
    return args.toArray(String[]::new);
  }

  private static int[] freePorts(int n) {
    List<ServerSocket> sockets = new ArrayList<>();
    try {
      for (int i = 0; i < n; i++) {
        sockets.add(new ServerSocket(0));
      }
      return sockets.stream().mapToInt(ServerSocket::getLocalPort).toArray();
    } catch (IOException e) {
      throw new IllegalStateException(e);
    } finally {
      for (var s : sockets) {
        try {
          s.close();
        } catch (IOException ignored) {
          // best effort
        }
      }
    }
  }
}
