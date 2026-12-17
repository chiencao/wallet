// nexxo-fp: b5cb0d7a
package com.gadgethub;

import com.gadgethub.support.Money;
import com.gadgethub.ShopService.ReturnResult;
import com.gadgethub.ShopStore.Order;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.web.bind.annotation.CookieValue;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** Gadget Hub pages (public, Thymeleaf; the checkout form carries the CSRF token). */
@Controller
public class ShopController {

  private static final Logger log = LoggerFactory.getLogger(ShopController.class);

  /** Display rows: amounts already formatted (Money.formatUsd, no floating point). */
  public record LineView(String sku, String name, int quantity, String unitPrice, String lineTotal) {}

  public record OrderView(String orderRef, String total, String status, String createdAt, String paidAt) {}

  /** HttpOnly cookie with the checkout's OAuth state, sent only to /return. */
  public static final String CHECKOUT_COOKIE = "gadgethub_checkout";

  /** Which demo customer this browser shops as (no login: a simulator). Own name: cookies on localhost ignore ports. */
  public static final String CUSTOMER_COOKIE = "SHOP-CUSTOMER";

  private final ShopService shop;
  private final ShopCustomers customers;
  private final String walletUrl;
  private final boolean secureCookies;

  public ShopController(ShopService shop, ShopCustomers customers, ShopProperties props) {
    this.shop = shop;
    this.customers = customers;
    this.walletUrl = props.walletPublicUrl();
    this.secureCookies = props.baseUrl().startsWith("https://");
  }

  @GetMapping("/")
  public String index(@CookieValue(name = CUSTOMER_COOKIE, required = false) String customerId, Model model) {
    return renderIndex(model, customerId, null);
  }

  /** "Shopping as": remembers the chosen demo customer (empty = Guest) in a cookie. */
  @PostMapping("/customer")
  public String switchCustomer(@RequestParam(defaultValue = "") String id, HttpServletResponse response) {
    String value = customers.find(id).map(c -> Integer.toString(c.id())).orElse("");
    response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(CUSTOMER_COOKIE, value).httpOnly(true)
        .secure(secureCookies).sameSite("Lax").path("/").maxAge(value.isEmpty() ? Duration.ZERO : Duration.ofDays(30))
        .build().toString());
    return "redirect:/";
  }

  @PostMapping("/checkout")
  public String checkout(@CookieValue(name = CUSTOMER_COOKIE, required = false) String customerId, Model model,
      HttpServletResponse response) {
    try {
      var customer = customers.find(customerId);
      // The customer's email goes to the wallet only as a hint for its sign-in page (OIDC login_hint).
      var started = shop.checkout(customer.map(ShopCustomers.Customer::id).orElse(null),
          customer.map(ShopCustomers.Customer::email).orElse(null));
      // The browser that checked out keeps the state: only that browser's return is redeemed (RFC 9700 §4.7).
      response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(CHECKOUT_COOKIE, started.state())
          .httpOnly(true).secure(secureCookies).sameSite("Lax").path("/return").maxAge(Duration.ofMinutes(30))
          .build().toString());
      return "redirect:" + started.walletUrl();
    } catch (WalletMerchantClient.WalletUnavailableException e) {
      log.warn("Checkout failed: wallet merchant API unavailable", e);
      return renderIndex(model, customerId, "We could not reach the wallet to start your payment. Please try again in a moment.");
    }
  }

  /** The wallet's redirect back: {@code code} or {@code error}, our {@code state} and its {@code iss}. */
  @GetMapping("/return")
  public String returned(@RequestParam(required = false) String code, @RequestParam(required = false) String state,
      @RequestParam(required = false) String error, @RequestParam(required = false) String iss,
      @CookieValue(name = CHECKOUT_COOKIE, required = false) String browserState, Model model) {
    ReturnResult result = shop.handleReturn(code, state, error, iss, browserState);
    model.addAttribute("state", result.state().name());
    model.addAttribute("walletUrl", walletUrl);
    if (result.order() != null) {
      model.addAttribute("order", view(result.order()));
    }
    return "shop/return";
  }

  private String renderIndex(Model model, String customerCookie, String error) {
    var customer = customers.find(customerCookie);
    model.addAttribute("customers", customers.all());
    model.addAttribute("customer", customer.orElse(null));
    var cart = shop.cart();
    List<LineView> lines = cart.stream()
        .map(l -> new LineView(l.sku(), l.name(), l.quantity(), Money.formatUsd(l.unitPriceMinor()),
            Money.formatUsd(l.lineTotalMinor())))
        .toList();
    model.addAttribute("lines", lines);
    model.addAttribute("total", Money.formatUsd(ShopService.total(cart)));
    model.addAttribute("orders", shop.recentPaidOrders(customer.map(ShopCustomers.Customer::id).orElse(null)).stream().map(ShopController::view).toList());
    model.addAttribute("error", error);
    return "shop/index";
  }

  private static OrderView view(Order o) {
    return new OrderView(o.orderRef(), Money.formatUsd(o.totalMinor()), o.status(), minutes(o.createdAt()),
        o.paidAt() == null ? null : minutes(o.paidAt()));
  }

  private static String minutes(java.time.Instant t) {
    return t.toString().substring(0, 16).replace('T', ' ') + " UTC";
  }
}
