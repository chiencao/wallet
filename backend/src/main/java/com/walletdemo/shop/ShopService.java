// nexxo-fp: 2c8e5cb6
package com.walletdemo.shop;

import com.walletdemo.shared.config.AppProperties;
import com.walletdemo.shop.ShopStore.CartLine;
import com.walletdemo.shop.ShopStore.Order;
import com.walletdemo.shop.WalletMerchantClient.CreateIntentRequest;
import com.walletdemo.shop.WalletMerchantClient.IntentStatus;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Gadget Hub checkout: create an order, ask the wallet for a payment intent over HTTP, send the customer to the
 * wallet pay page; on return, never trust the redirect: ask the wallet for the intent status.
 */
@Service
public class ShopService {

  public enum ReturnState { PAID, NOT_COMPLETED, UNVERIFIED }

  public record ReturnResult(ReturnState state, Order order) {}

  private static final String REF_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
  private static final SecureRandom RANDOM = new SecureRandom();

  private final ShopStore store;
  private final WalletMerchantClient wallet;
  private final AppProperties props;
  private final Clock clock;

  public ShopService(ShopStore store, WalletMerchantClient wallet, AppProperties props, Clock clock) {
    this.store = store;
    this.wallet = wallet;
    this.props = props;
    this.clock = clock;
  }

  public List<CartLine> cart() {
    return store.cart();
  }

  public static long total(List<CartLine> cart) {
    long total = 0;
    for (CartLine line : cart) {
      total = Math.addExact(total, line.lineTotalMinor());
    }
    return total;
  }

  public List<Order> recentOrders() {
    return store.recent(5);
  }

  /**
   * Creates a PENDING order and its wallet payment intent; returns the wallet checkout URL.
   *
   * @throws WalletMerchantClient.WalletUnavailableException when the wallet call fails (order stays PENDING)
   */
  public String checkout() {
    long total = total(store.cart());
    UUID orderId = UUID.randomUUID();
    String orderRef = newOrderRef();
    store.createOrder(orderId, orderRef, total);
    // The order id doubles as the Idempotency-Key: retrying this order's call cannot create a second intent.
    var intent = wallet.createIntent(orderId,
        new CreateIntentRequest(total, "USD", orderRef, props.baseUrl() + "/shop/return"));
    store.setWalletPaymentId(orderId, intent.id());
    return intent.checkoutUrl();
  }

  public ReturnResult handleReturn(String paymentIdParam) {
    Optional<Order> found = parseUuid(paymentIdParam).flatMap(store::byWalletPaymentId);
    if (found.isEmpty()) {
      return new ReturnResult(ReturnState.NOT_COMPLETED, null); // not one of our orders: do not call the wallet
    }
    Order order = found.get();
    if ("PAID".equals(order.status())) {
      return new ReturnResult(ReturnState.PAID, order);
    }
    IntentStatus intent;
    try {
      intent = wallet.getIntent(order.walletPaymentId());
    } catch (WalletMerchantClient.WalletUnavailableException e) {
      return new ReturnResult(ReturnState.UNVERIFIED, order);
    }
    boolean matches = intent.amountMinor() == order.totalMinor() && order.orderRef().equals(intent.orderRef());
    if ("SUCCEEDED".equals(intent.status()) && matches) {
      store.markPaid(order.id(), clock.instant());
      return new ReturnResult(ReturnState.PAID, store.byId(order.id()).orElseThrow());
    }
    if ("EXPIRED".equals(intent.status())) {
      store.markExpired(order.id());
    }
    return new ReturnResult(ReturnState.NOT_COMPLETED, store.byId(order.id()).orElseThrow());
  }

  private static Optional<UUID> parseUuid(String value) {
    try {
      return value == null ? Optional.empty() : Optional.of(UUID.fromString(value.strip()));
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }
  }

  static String newOrderRef() {
    var ref = new StringBuilder("GH-");
    for (int i = 0; i < 8; i++) {
      ref.append(REF_ALPHABET.charAt(RANDOM.nextInt(REF_ALPHABET.length())));
    }
    return ref.toString();
  }
}
