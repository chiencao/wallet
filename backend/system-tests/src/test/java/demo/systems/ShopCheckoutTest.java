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
import com.jayway.jsonpath.JsonPath;
import com.walletdemo.auth.SsoSessions;
import com.walletdemo.support.TestData.TestUser;
import jakarta.servlet.http.Cookie;
import java.net.URI;
import java.time.Clock;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Use case 7 across two systems over real HTTP, "Pay with Wallet" as OAuth (authorization code + PKCE): the shop's
 * server pushes the payment to the wallet (PAR), the customer approves it on the wallet, the shop's return page
 * redeems the code with its verifier and charges with the token. The test plays the customer's browser.
 */
class ShopCheckoutTest extends SystemTest {

  private final String walletUrl = Systems.url(systems.walletPort);

  /** The shop's controller with a wallet client pointing elsewhere (e.g. a wallet that is down). */
  MockMvc shopWithWalletAt(String walletBaseUrl) {
    ShopProperties props = shop.getBean(ShopProperties.class);
    var client = new WalletMerchantClient(shop.getBean(RestClient.Builder.class), props, walletBaseUrl);
    var service = new ShopService(shop.getBean(ShopStore.class), client, props, Clock.systemUTC());
    return MockMvcBuilders.standaloneSetup(new ShopController(service, shop.getBean(com.gadgethub.ShopCustomers.class), props)).build();
  }

  /** One checkout as the browser sees it: the wallet URL the shop sent it to, and the order behind it. */
  record Checkout(String authorizeUrl, String orderRef, String state, Cookie browser) {}

  Checkout checkout() throws Exception {
    var response = shopMvc.perform(post("/checkout").with(csrf()))
        .andExpect(status().is3xxRedirection())
        .andReturn().getResponse();
    String location = response.getRedirectedUrl();
    Cookie browser = response.getCookie(ShopController.CHECKOUT_COOKIE); // the checkout's state, in this browser
    assertThat(browser).isNotNull();
    assertThat(browser.isHttpOnly()).isTrue();
    var order = shopDb.sql("SELECT order_ref, oauth_state FROM shop.orders ORDER BY created_at DESC LIMIT 1")
        .query((rs, n) -> new String[] {rs.getString(1), rs.getString(2)}).single();
    return new Checkout(location, order[0], order[1], browser);
  }

  /** A customer signed in at the wallet (sign-in session cookie), with {@code cents} in the wallet. */
  Cookie signedInCustomer(TestUser user, long cents) {
    if (cents > 0) {
      data.fund(user, cents);
    }
    return new Cookie(SsoSessions.COOKIE, wallet.getBean(SsoSessions.class).start(user.id()));
  }

  /** Browser at the wallet's authorize URL → consent page; returns the request id. */
  String openConsent(Checkout checkout, Cookie sso) throws Exception {
    String consent = walletMvc.perform(get(URI.create(checkout.authorizeUrl())).cookie(sso))
        .andReturn().getResponse().getRedirectedUrl();
    assertThat(consent).startsWith("/wallet/consent?req=");
    return consent.substring("/wallet/consent?req=".length());
  }

  /** The customer answers on the consent page; returns the redirect back to the shop. */
  String answer(String requestId, String decision, Cookie sso) throws Exception {
    var response = walletMvc.perform(post("/oauth2/requests/{id}/{d}", requestId, decision).cookie(sso).with(csrf()))
        .andExpect(status().isOk()).andReturn().getResponse();
    return JsonPath.read(response.getContentAsString(), "$.redirectUrl");
  }

  String orderStatus(String orderRef) {
    return shopDb.sql("SELECT status FROM shop.orders WHERE order_ref = :r").param("r", orderRef)
        .query(String.class).single();
  }

  void backdateOrder(String orderRef, int minutes) {
    shopDb.sql("UPDATE shop.orders SET created_at = created_at - make_interval(mins => :m) WHERE order_ref = :r")
        .param("m", minutes).param("r", orderRef).update();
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
  void checkoutApproveReturnMarksOrderPaid() throws Exception {
    Checkout checkout = checkout();
    // The browser carries only a reference to the pushed request: no amount it could change.
    assertThat(checkout.authorizeUrl()).startsWith(walletUrl + "/oauth2/authorize?client_id=gadgethub&request_uri=")
        .doesNotContain("amount", "9800");
    assertThat(orderStatus(checkout.orderRef())).isEqualTo("PENDING");

    TestUser alice = data.user();
    Cookie sso = signedInCustomer(alice, 10_000);
    String requestId = openConsent(checkout, sso);
    walletMvc.perform(get("/oauth2/requests/{id}", requestId).cookie(sso))
        .andExpect(status().isOk())
        .andExpect(content().string(Matchers.containsString("\"amountMinor\":9800")))
        .andExpect(content().string(Matchers.containsString(checkout.orderRef())));

    String back = answer(requestId, "approve", sso);
    assertThat(back).startsWith(Systems.url(systems.shopPort) + "/return?code=")
        .contains("state=" + checkout.state());
    assertThat(data.balance(alice)).isEqualTo(10_000); // approving moves nothing; the shop's charge does

    // The shop's return page redeems the code (+ PKCE verifier) and charges, server to server.
    shopMvc.perform(get(URI.create(back)).cookie(checkout.browser()))
        .andExpect(model().attribute("state", "PAID"));
    assertThat(orderStatus(checkout.orderRef())).isEqualTo("PAID");
    assertThat(data.balance(alice)).isEqualTo(200);

    // Reloading the return page (the code is spent) still shows the paid order, without charging again.
    shopMvc.perform(get(URI.create(back)).cookie(checkout.browser()))
        .andExpect(status().isOk())
        .andExpect(content().string(Matchers.containsString("Order paid ✓")))
        .andExpect(content().string(Matchers.containsString("$98.00")));
    assertThat(data.balance(alice)).isEqualTo(200);
    shopMvc.perform(get("/")).andExpect(content().string(Matchers.containsString(checkout.orderRef())));
  }

  @Test
  void aStolenCodeIsUselessWithoutTheShopsVerifier() throws Exception {
    Checkout checkout = checkout();
    TestUser alice = data.user();
    Cookie sso = signedInCustomer(alice, 10_000);
    String back = answer(openConsent(checkout, sso), "approve", sso);
    String code = UriComponentsBuilder.fromUriString(back).build().getQueryParams().getFirst("code");

    // Someone who intercepted the redirect tries the code with the shop's credentials but a guessed verifier.
    String body = "grant_type=authorization_code&code=" + code + "&redirect_uri="
        + java.net.URLEncoder.encode(shop.getBean(ShopProperties.class).redirectUri(), "UTF-8")
        + "&code_verifier=" + com.walletdemo.shared.crypto.Hashing.randomToken(32);
    walletMvc.perform(post("/oauth2/token").contentType("application/x-www-form-urlencoded").content(body)
            .header("Authorization", "Basic " + java.util.Base64.getEncoder().encodeToString(
                ("gadgethub:" + Systems.SHOP_CLIENT_SECRET).getBytes())))
        .andExpect(status().isBadRequest());
    assertThat(data.balance(alice)).isEqualTo(10_000);

    // The real shop, with its verifier, completes the payment.
    shopMvc.perform(get(URI.create(back)).cookie(checkout.browser())).andExpect(model().attribute("state", "PAID"));
  }

  @Test
  void declinedPaymentShowsCancelledAndTakesNoMoney() throws Exception {
    Checkout checkout = checkout();
    TestUser alice = data.user();
    Cookie sso = signedInCustomer(alice, 10_000);
    String back = answer(openConsent(checkout, sso), "deny", sso);
    assertThat(back).contains("error=access_denied");

    shopMvc.perform(get(URI.create(back)).cookie(checkout.browser()))
        .andExpect(status().isOk())
        .andExpect(content().string(Matchers.containsString("Payment cancelled")));
    assertThat(orderStatus(checkout.orderRef())).isEqualTo("PENDING");
    assertThat(data.balance(alice)).isEqualTo(10_000);
  }

  @Test
  void notEnoughMoneyIsShownOnTheWalletAndTheOrderNeverListed() throws Exception {
    Checkout checkout = checkout();
    TestUser broke = data.user();
    Cookie sso = signedInCustomer(broke, 0);
    String requestId = openConsent(checkout, sso);
    walletMvc.perform(post("/oauth2/requests/{id}/approve", requestId).cookie(sso).with(csrf()))
        .andExpect(status().isUnprocessableContent())
        .andExpect(content().string(Matchers.containsString("insufficient-funds")));

    shopMvc.perform(get("/"))
        .andExpect(status().isOk())
        .andExpect(content().string(Matchers.not(Matchers.containsString(checkout.orderRef()))));
    assertThat(orderStatus(checkout.orderRef())).isEqualTo("PENDING"); // still payable: top up and approve

    // Never paid within the payment window: the shop closes the order.
    backdateOrder(checkout.orderRef(), 21);
    shopMvc.perform(get("/")).andExpect(status().isOk());
    assertThat(orderStatus(checkout.orderRef())).isEqualTo("EXPIRED");
  }

  @Test
  void paymentApprovedJustBeforeTheShopGaveUpStillMarksTheOrderPaid() throws Exception {
    Checkout checkout = checkout();
    TestUser alice = data.user();
    Cookie sso = signedInCustomer(alice, 10_000);
    String back = answer(openConsent(checkout, sso), "approve", sso);

    backdateOrder(checkout.orderRef(), 21); // customer lingered before the redirect; the sweep runs first
    shopMvc.perform(get("/")).andExpect(status().isOk());
    assertThat(orderStatus(checkout.orderRef())).isEqualTo("EXPIRED");

    shopMvc.perform(get(URI.create(back)).cookie(checkout.browser())).andExpect(model().attribute("state", "PAID"));
    assertThat(orderStatus(checkout.orderRef())).isEqualTo("PAID");
  }

  @Test
  void anApprovalReturnedToAnotherBrowserIsNotRedeemed() throws Exception {
    // An attacker starts a checkout and sends the victim the wallet link; the victim approves. The victim's browser
    // has no checkout cookie, so the shop does not redeem the code: no money moves.
    Checkout attackers = checkout();
    TestUser victim = data.user();
    Cookie sso = signedInCustomer(victim, 10_000);
    String back = answer(openConsent(attackers, sso), "approve", sso);
    shopMvc.perform(get(URI.create(back)))
        .andExpect(model().attribute("state", "NOT_COMPLETED"));
    assertThat(orderStatus(attackers.orderRef())).isEqualTo("PENDING");
    assertThat(data.balance(victim)).isEqualTo(10_000);
  }

  @Test
  void anApprovedPaymentSurvivesALostToken() throws Exception {
    // Review finding: the code was redeemed but the shop never got the token (lost response, or a second return
    // presented the code again and revoked it). Simulated by redeeming the code before the shop's return page does.
    Checkout checkout = checkout();
    TestUser alice = data.user();
    Cookie sso = signedInCustomer(alice, 10_000);
    String back = answer(openConsent(checkout, sso), "approve", sso);
    String code = UriComponentsBuilder.fromUriString(back).build().getQueryParams().getFirst("code");
    String verifier = shopDb.sql("SELECT code_verifier FROM shop.orders WHERE order_ref = :r")
        .param("r", checkout.orderRef()).query(String.class).single();
    walletMvc.perform(post("/oauth2/token").contentType("application/x-www-form-urlencoded")
            .header("Authorization", "Basic " + java.util.Base64.getEncoder().encodeToString(
                ("gadgethub:" + Systems.SHOP_CLIENT_SECRET).getBytes()))
            .param("grant_type", "authorization_code").param("code", code).param("code_verifier", verifier)
            .param("redirect_uri", shop.getBean(ShopProperties.class).redirectUri()))
        .andExpect(status().isOk()); // this token is "lost"

    shopMvc.perform(get(URI.create(back)).cookie(checkout.browser()))
        .andExpect(model().attribute("state", "PAID")); // code spent → recovery charge with client credentials
    assertThat(orderStatus(checkout.orderRef())).isEqualTo("PAID");
    assertThat(data.balance(alice)).isEqualTo(200);
  }

  @Test
  void returnPageDoesNotTrustUnknownStates() throws Exception {
    shopMvc.perform(get("/return").param("code", "made-up").param("state", "not-ours"))
        .andExpect(status().isOk())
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
