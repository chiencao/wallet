// nexxo-fp: ae96696c
package demo.systems;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

import com.gadgethub.ShopController;
import com.gadgethub.ShopProperties;
import com.gadgethub.ShopService;
import com.gadgethub.ShopStore;
import com.gadgethub.WalletMerchantClient;
import com.walletdemo.support.TestData.TestUser;
import java.time.Clock;
import java.util.UUID;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestClient;

/**
 * Use case 7 across two systems over real HTTP: the shop's server calls the wallet's merchant API with its API key, the
 * customer confirms on the wallet (pay page API), and the shop's return page asks the wallet for the status.
 */
class ShopCheckoutTest extends SystemTest {

  private final String walletUrl = Systems.url(systems.walletPort);

  /** The shop's controller with a wallet client pointing elsewhere (e.g. a wallet that is down). */
  MockMvc shopWithWalletAt(String walletBaseUrl) {
    var client = new WalletMerchantClient(shop.getBean(RestClient.Builder.class), walletBaseUrl,
        Systems.MERCHANT_API_KEY);
    var service = new ShopService(shop.getBean(ShopStore.class), client, shop.getBean(ShopProperties.class),
        Clock.systemUTC());
    return MockMvcBuilders.standaloneSetup(new ShopController(service)).build();
  }

  String orderStatus(UUID paymentId) {
    return shopDb.sql("SELECT status FROM shop.orders WHERE wallet_payment_id = :p").param("p", paymentId)
        .query(String.class).single();
  }

  @Test
  void shopPageShowsSeededCartTotalAndCsrfProtectedForm() throws Exception {
    shopMvc.perform(get("/"))
        .andExpect(status().isOk())
        .andExpect(content().string(Matchers.containsString("Gadget Hub")))
        .andExpect(content().string(Matchers.containsString("Wireless headphones")))
        .andExpect(content().string(Matchers.containsString("$19.00"))) // 2 x $9.50
        .andExpect(content().string(Matchers.containsString("$98.00")))
        .andExpect(content().string(Matchers.containsString("Pay with Wallet")))
        .andExpect(content().string(Matchers.containsString("name=\"_csrf\"")));
  }

  @Test
  void checkoutWithoutCsrfTokenIsRejected() throws Exception {
    shopMvc.perform(post("/checkout")).andExpect(status().isForbidden());
  }

  @Test
  void checkoutPayReturnMarksOrderPaid() throws Exception {
    String location = shopMvc.perform(post("/checkout").with(csrf()))
        .andExpect(status().is3xxRedirection())
        .andReturn().getResponse().getRedirectedUrl();
    assertThat(location).startsWith(walletUrl + "/wallet/pay/");
    UUID paymentId = UUID.fromString(location.substring(location.lastIndexOf('/') + 1));
    assertThat(orderStatus(paymentId)).isEqualTo("PENDING");

    // Back before paying (e.g. "Cancel" on the pay page): not paid.
    shopMvc.perform(get("/return").param("paymentId", paymentId.toString()))
        .andExpect(view().name("shop/return"))
        .andExpect(model().attribute("state", "NOT_COMPLETED"));
    assertThat(orderStatus(paymentId)).isEqualTo("PENDING");

    TestUser alice = data.user();
    data.fund(alice, 10_000);
    walletMvc.perform(post("/api/payments/{id}/confirm", paymentId).cookie(data.accessCookie(alice)).with(csrf()))
        .andExpect(status().isOk());

    shopMvc.perform(get("/return").param("paymentId", paymentId.toString()))
        .andExpect(model().attribute("state", "PAID"));
    assertThat(orderStatus(paymentId)).isEqualTo("PAID");
    assertThat(data.balance(alice)).isEqualTo(200);

    // The real page (full app) renders the paid order; it is PAID in the shop DB, so no wallet call is needed.
    shopMvc.perform(get("/return").param("paymentId", paymentId.toString()))
        .andExpect(status().isOk())
        .andExpect(content().string(Matchers.containsString("Order paid ✓")))
        .andExpect(content().string(Matchers.containsString("$98.00")));
    shopMvc.perform(get("/")).andExpect(content().string(Matchers.containsString("PAID")));
  }

  UUID checkout() throws Exception {
    String location = shopMvc.perform(post("/checkout").with(csrf())).andReturn().getResponse().getRedirectedUrl();
    return UUID.fromString(location.substring(location.lastIndexOf('/') + 1));
  }

  String orderRef(UUID paymentId) {
    return shopDb.sql("SELECT order_ref FROM shop.orders WHERE wallet_payment_id = :p").param("p", paymentId)
        .query(String.class).single();
  }

  void backdateOrder(UUID paymentId, int minutes) {
    shopDb.sql("UPDATE shop.orders SET created_at = created_at - make_interval(mins => :m) WHERE wallet_payment_id = :p")
        .param("m", minutes).param("p", paymentId).update();
  }

  @Test
  void failedPaymentDoesNotShowUpInRecentOrders() throws Exception {
    UUID paymentId = checkout();
    TestUser broke = data.user(); // no money: confirm fails with insufficient funds, the payment stays open
    walletMvc.perform(post("/api/payments/{id}/confirm", paymentId).cookie(data.accessCookie(broke)).with(csrf()))
        .andExpect(status().isUnprocessableEntity());

    shopMvc.perform(get("/"))
        .andExpect(status().isOk())
        .andExpect(content().string(Matchers.not(Matchers.containsString(orderRef(paymentId)))));
    assertThat(orderStatus(paymentId)).isEqualTo("PENDING"); // still payable: top up and come back

    // Never paid within the payment window: the shop closes the order.
    backdateOrder(paymentId, 21);
    shopMvc.perform(get("/")).andExpect(status().isOk());
    assertThat(orderStatus(paymentId)).isEqualTo("EXPIRED");
  }

  @Test
  void paymentConfirmedJustBeforeTheShopGaveUpStillMarksTheOrderPaid() throws Exception {
    UUID paymentId = checkout();
    TestUser alice = data.user();
    data.fund(alice, 10_000);
    walletMvc.perform(post("/api/payments/{id}/confirm", paymentId).cookie(data.accessCookie(alice)).with(csrf()))
        .andExpect(status().isOk());

    backdateOrder(paymentId, 21); // customer lingered before the redirect; the sweep runs first
    shopMvc.perform(get("/")).andExpect(status().isOk());
    assertThat(orderStatus(paymentId)).isEqualTo("EXPIRED");

    shopMvc.perform(get("/return").param("paymentId", paymentId.toString()))
        .andExpect(model().attribute("state", "PAID"));
    assertThat(orderStatus(paymentId)).isEqualTo("PAID");
    shopMvc.perform(get("/")).andExpect(content().string(Matchers.containsString(orderRef(paymentId))));
  }

  @Test
  void returnPageDoesNotTrustUnknownPaymentIds() throws Exception {
    shopMvc.perform(get("/return").param("paymentId", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andExpect(content().string(Matchers.containsString("Payment not completed")));
    shopMvc.perform(get("/return").param("paymentId", "not-a-uuid"))
        .andExpect(content().string(Matchers.containsString("Payment not completed")));
    shopMvc.perform(get("/return")).andExpect(content().string(Matchers.containsString("Payment not completed")));
  }

  @Test
  void walletDownShowsFriendlyError() throws Exception {
    shopWithWalletAt("http://localhost:1").perform(post("/checkout").with(csrf()))
        .andExpect(status().isOk())
        .andExpect(view().name("shop/index"))
        .andExpect(model().attribute("error", Matchers.containsString("could not reach the wallet")));
  }
}
