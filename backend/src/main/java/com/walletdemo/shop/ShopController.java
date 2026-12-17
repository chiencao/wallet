// nexxo-fp: 19291309
package com.walletdemo.shop;

import com.walletdemo.shared.money.Money;
import com.walletdemo.shop.ShopService.ReturnResult;
import com.walletdemo.shop.ShopStore.Order;
import java.util.List;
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

  private final ShopService shop;

  public ShopController(ShopService shop) {
    this.shop = shop;
  }

  @GetMapping("/shop")
  public String index(Model model) {
    return renderIndex(model, null);
  }

  @PostMapping("/shop/checkout")
  public String checkout(Model model) {
    try {
      return "redirect:" + shop.checkout();
    } catch (WalletMerchantClient.WalletUnavailableException e) {
      log.warn("Checkout failed: wallet merchant API unavailable", e);
      return renderIndex(model, "We could not reach the wallet to start your payment. Please try again in a moment.");
    }
  }

  @GetMapping("/shop/return")
  public String returned(@RequestParam(required = false) String paymentId, Model model) {
    ReturnResult result = shop.handleReturn(paymentId);
    model.addAttribute("state", result.state().name());
    if (result.order() != null) {
      model.addAttribute("order", view(result.order()));
    }
    return "shop/return";
  }

  private String renderIndex(Model model, String error) {
    var cart = shop.cart();
    List<LineView> lines = cart.stream()
        .map(l -> new LineView(l.sku(), l.name(), l.quantity(), Money.formatUsd(l.unitPriceMinor()),
            Money.formatUsd(l.lineTotalMinor())))
        .toList();
    model.addAttribute("lines", lines);
    model.addAttribute("total", Money.formatUsd(ShopService.total(cart)));
    model.addAttribute("orders", shop.recentPaidOrders().stream().map(ShopController::view).toList());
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
