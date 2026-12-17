// nexxo-fp: e64997a6
package com.walletdemo.shop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

import com.walletdemo.TestcontainersConfiguration;
import com.walletdemo.shared.config.AppProperties;
import com.walletdemo.support.IntegrationTest;
import com.walletdemo.support.TestData;
import com.walletdemo.support.TestData.TestUser;
import java.time.Clock;
import java.util.UUID;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestClient;

/**
 * Use case 7 end to end over real HTTP: the shop's RestClient calls the wallet merchant API on the test server's
 * random port (the configured wallet base URL points at port 8080, so these tests build the shop service with the
 * actual port), the customer confirms through the pay page API, and the return page asks the wallet for the status.
 */
@IntegrationTest
class ShopCheckoutTest {

  @LocalServerPort int port;
  @Autowired MockMvc mvc;
  @Autowired TestData data;
  @Autowired JdbcClient jdbc;
  @Autowired ShopStore store;
  @Autowired AppProperties props;
  @Autowired Clock clock;
  @Autowired RestClient.Builder restClientBuilder;

  MockMvc shopMvc;

  @BeforeEach
  void shopWiredToThisServer() {
    shopMvc = shopMvc("http://localhost:" + port);
  }

  MockMvc shopMvc(String walletBaseUrl) {
    var client = new WalletMerchantClient(restClientBuilder, walletBaseUrl, TestcontainersConfiguration.MERCHANT_API_KEY);
    return MockMvcBuilders.standaloneSetup(new ShopController(new ShopService(store, client, props, clock))).build();
  }

  String orderStatus(UUID paymentId) {
    return jdbc.sql("SELECT status FROM shop.orders WHERE wallet_payment_id = :p").param("p", paymentId)
        .query(String.class).single();
  }

  @Test
  void shopPageShowsSeededCartTotalAndCsrfProtectedForm() throws Exception {
    mvc.perform(get("/shop"))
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
    mvc.perform(post("/shop/checkout")).andExpect(status().isForbidden());
  }

  @Test
  void checkoutPayReturnMarksOrderPaid() throws Exception {
    String location = shopMvc.perform(post("/shop/checkout"))
        .andExpect(status().is3xxRedirection())
        .andReturn().getResponse().getRedirectedUrl();
    assertThat(location).startsWith(props.baseUrl() + "/wallet/pay/");
    UUID paymentId = UUID.fromString(location.substring(location.lastIndexOf('/') + 1));
    assertThat(orderStatus(paymentId)).isEqualTo("PENDING");

    // Back before paying (e.g. "Cancel" on the pay page): not paid.
    shopMvc.perform(get("/shop/return").param("paymentId", paymentId.toString()))
        .andExpect(view().name("shop/return"))
        .andExpect(model().attribute("state", "NOT_COMPLETED"));
    assertThat(orderStatus(paymentId)).isEqualTo("PENDING");

    TestUser alice = data.user();
    data.fund(alice, 10_000);
    mvc.perform(post("/api/payments/{id}/confirm", paymentId).cookie(data.accessCookie(alice)).with(csrf()))
        .andExpect(status().isOk());

    shopMvc.perform(get("/shop/return").param("paymentId", paymentId.toString()))
        .andExpect(model().attribute("state", "PAID"));
    assertThat(orderStatus(paymentId)).isEqualTo("PAID");
    assertThat(data.balance(alice)).isEqualTo(200);

    // The real page (full app) renders the paid order; it is PAID in the shop DB, so no wallet call is needed.
    mvc.perform(get("/shop/return").param("paymentId", paymentId.toString()))
        .andExpect(status().isOk())
        .andExpect(content().string(Matchers.containsString("Order paid ✓")))
        .andExpect(content().string(Matchers.containsString("$98.00")));
    mvc.perform(get("/shop")).andExpect(content().string(Matchers.containsString("PAID")));
  }

  UUID checkout() throws Exception {
    String location = shopMvc.perform(post("/shop/checkout")).andReturn().getResponse().getRedirectedUrl();
    return UUID.fromString(location.substring(location.lastIndexOf('/') + 1));
  }

  String orderRef(UUID paymentId) {
    return jdbc.sql("SELECT order_ref FROM shop.orders WHERE wallet_payment_id = :p").param("p", paymentId)
        .query(String.class).single();
  }

  void backdateOrder(UUID paymentId, int minutes) {
    jdbc.sql("UPDATE shop.orders SET created_at = created_at - make_interval(mins => :m) WHERE wallet_payment_id = :p")
        .param("m", minutes).param("p", paymentId).update();
  }

  @Test
  void failedPaymentDoesNotShowUpInRecentOrders() throws Exception {
    UUID paymentId = checkout();
    TestUser broke = data.user(); // no money: confirm fails with insufficient funds, the payment stays open
    mvc.perform(post("/api/payments/{id}/confirm", paymentId).cookie(data.accessCookie(broke)).with(csrf()))
        .andExpect(status().isUnprocessableEntity());

    mvc.perform(get("/shop"))
        .andExpect(status().isOk())
        .andExpect(content().string(Matchers.not(Matchers.containsString(orderRef(paymentId)))));
    assertThat(orderStatus(paymentId)).isEqualTo("PENDING"); // still payable: top up and come back

    // Never paid within the payment window: the shop closes the order.
    backdateOrder(paymentId, 21);
    mvc.perform(get("/shop")).andExpect(status().isOk());
    assertThat(orderStatus(paymentId)).isEqualTo("EXPIRED");
  }

  @Test
  void paymentConfirmedJustBeforeTheShopGaveUpStillMarksTheOrderPaid() throws Exception {
    UUID paymentId = checkout();
    TestUser alice = data.user();
    data.fund(alice, 10_000);
    mvc.perform(post("/api/payments/{id}/confirm", paymentId).cookie(data.accessCookie(alice)).with(csrf()))
        .andExpect(status().isOk());

    backdateOrder(paymentId, 21); // customer lingered before the redirect; the sweep runs first
    mvc.perform(get("/shop")).andExpect(status().isOk());
    assertThat(orderStatus(paymentId)).isEqualTo("EXPIRED");

    shopMvc.perform(get("/shop/return").param("paymentId", paymentId.toString()))
        .andExpect(model().attribute("state", "PAID"));
    assertThat(orderStatus(paymentId)).isEqualTo("PAID");
    mvc.perform(get("/shop")).andExpect(content().string(Matchers.containsString(orderRef(paymentId))));
  }

  @Test
  void returnPageDoesNotTrustUnknownPaymentIds() throws Exception {
    mvc.perform(get("/shop/return").param("paymentId", UUID.randomUUID().toString()))
        .andExpect(status().isOk())
        .andExpect(content().string(Matchers.containsString("Payment not completed")));
    mvc.perform(get("/shop/return").param("paymentId", "not-a-uuid"))
        .andExpect(content().string(Matchers.containsString("Payment not completed")));
    mvc.perform(get("/shop/return")).andExpect(content().string(Matchers.containsString("Payment not completed")));
  }

  @Test
  void walletDownShowsFriendlyError() throws Exception {
    shopMvc("http://localhost:1").perform(post("/shop/checkout"))
        .andExpect(status().isOk())
        .andExpect(view().name("shop/index"))
        .andExpect(model().attribute("error", Matchers.containsString("could not reach the wallet")));
  }
}
