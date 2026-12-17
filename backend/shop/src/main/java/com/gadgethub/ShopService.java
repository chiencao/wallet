// nexxo-fp: 1f88598a
package com.gadgethub;

import com.gadgethub.ShopStore.CartLine;
import com.gadgethub.ShopStore.Order;
import com.gadgethub.ShopStore.Checkout;
import com.gadgethub.WalletMerchantClient.Payment;
import com.gadgethub.WalletMerchantClient.PaymentRequest;
import com.gadgethub.WalletMerchantClient.Pushed;
import com.gadgethub.WalletMerchantClient.Token;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Gadget Hub checkout, "Pay with Wallet" as an OAuth client (authorization code + PKCE): create an order with a random
 * state and PKCE verifier, push the payment to the wallet (PAR), send the customer to the wallet to sign in and
 * approve; on return, match the order by state, redeem the code with the verifier and charge with the token. The
 * redirect itself proves nothing: the order is PAID only when the wallet's charge answer matches it.
 */
@Service
public class ShopService {

  public enum ReturnState { PAID, NOT_COMPLETED, CANCELLED, NO_FUNDS, UNVERIFIED }

  public record ReturnResult(ReturnState state, Order order) {}

  private static final String REF_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
  private static final SecureRandom RANDOM = new SecureRandom();

  /**
   * After this, an unpaid order is closed as EXPIRED. The wallet's payment link lives 15 minutes from its creation
   * (just after the order's); the extra 5 minutes is a margin. A payment the wallet confirmed anyway still turns the
   * order PAID on the return page, which always asks the wallet.
   */
  static final Duration PAYMENT_WINDOW = Duration.ofMinutes(20);

  private final ShopStore store;
  private final WalletMerchantClient wallet;
  private final ShopProperties props;
  private final Clock clock;

  public ShopService(ShopStore store, WalletMerchantClient wallet, ShopProperties props, Clock clock) {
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

  /**
   * The shop page lists paid orders only: an unfinished checkout (customer cancelled, or not enough money and never
   * came back) is not an order the customer placed. Unfinished checkouts older than the payment window are closed as
   * EXPIRED here, so the table does not fill with stale PENDING rows.
   */
  public List<Order> recentPaidOrders(Integer customerId) {
    store.expirePendingCreatedBefore(clock.instant().minus(PAYMENT_WINDOW));
    return store.recentPaid(customerId, 5);
  }

  /** A started checkout: the wallet URL the browser goes to, and the state the browser keeps in a cookie. */
  public record Started(String walletUrl, String state) {}

  /**
   * Creates a PENDING order, pushes its payment to the wallet and returns where the browser goes.
   *
   * @throws WalletMerchantClient.WalletUnavailableException when the wallet call fails (order stays PENDING)
   */
  public Started checkout(Integer customerId, String loginHint) {
    long total = total(store.cart());
    UUID orderId = UUID.randomUUID();
    String orderRef = newOrderRef();
    String state = randomToken();
    String verifier = randomToken(); // 43 characters: RFC 7636 code_verifier
    store.createOrder(orderId, orderRef, total, state, verifier, customerId);
    // The order id doubles as the Idempotency-Key: retrying this order's call cannot create a second payment.
    Pushed pushed = wallet.pushAuthorization(orderId,
        new PaymentRequest(state, codeChallenge(verifier), total, orderRef, loginHint));
    store.setWalletPaymentId(orderId, pushed.payment_id()); // known from the start: recovery needs it
    return new Started(props.walletPublicUrl() + "/oauth2/authorize?client_id=" + enc(props.clientId())
        + "&request_uri=" + enc(pushed.request_uri()), state);
  }

  /**
   * The wallet sent the customer back with {@code code} (approved) or {@code error} (declined), our {@code state} and
   * its {@code iss}. {@code browserState}: the state this browser kept in its cookie at checkout. A return to another
   * browser than the one that checked out is not redeemed (someone sent a victim the link to the attacker's own
   * checkout), and an answer from another issuer is ignored (RFC 9207).
   */
  public ReturnResult handleReturn(String code, String state, String error, String iss, String browserState) {
    Optional<Checkout> found = state == null || !state.equals(browserState)
        ? Optional.empty() : store.checkoutByState(state);
    if (found.isEmpty() || !props.walletPublicUrl().equals(iss)) {
      return new ReturnResult(ReturnState.NOT_COMPLETED, null); // not our checkout here: do not call the wallet
    }
    Order order = found.get().order();
    if ("PAID".equals(order.status())) {
      return new ReturnResult(ReturnState.PAID, order);
    }
    if (error != null || code == null) {
      return new ReturnResult(ReturnState.CANCELLED, order);
    }
    try {
      Token token = wallet.redeemCode(code, found.get().codeVerifier());
      if (order.walletPaymentId() != null && !order.walletPaymentId().equals(token.paymentId())) {
        return new ReturnResult(ReturnState.NOT_COMPLETED, order); // a token for another payment: never charge it
      }
      return settle(order, wallet.charge(token.access_token()));
    } catch (WalletMerchantClient.WalletRejectedException e) {
      if ("insufficient-funds".equals(e.code())) {
        return new ReturnResult(ReturnState.NO_FUNDS, order);
      }
      // The token step failed (page reloaded, two returns at once, a lost token response): the customer's approval
      // still stands, so charge it with the client credentials.
      return recover(order);
    } catch (WalletMerchantClient.WalletUnavailableException e) {
      return new ReturnResult(ReturnState.UNVERIFIED, order);
    }
  }

  private ReturnResult recover(Order order) {
    if (order.walletPaymentId() == null) {
      return new ReturnResult(ReturnState.NOT_COMPLETED, order);
    }
    try {
      return settle(order, wallet.chargeApproved(order.walletPaymentId()));
    } catch (WalletMerchantClient.WalletRejectedException e) {
      return new ReturnResult("insufficient-funds".equals(e.code()) ? ReturnState.NO_FUNDS : ReturnState.NOT_COMPLETED,
          order);
    } catch (WalletMerchantClient.WalletUnavailableException e) {
      return new ReturnResult(ReturnState.UNVERIFIED, order);
    }
  }

  /** PAID only when the wallet says SUCCEEDED for exactly this order's amount and reference. */
  private ReturnResult settle(Order order, Payment payment) {
    boolean matches = payment.amountMinor() == order.totalMinor() && order.orderRef().equals(payment.orderRef());
    if ("SUCCEEDED".equals(payment.status()) && matches) {
      store.markPaid(order.id(), clock.instant());
      return new ReturnResult(ReturnState.PAID, store.byId(order.id()).orElseThrow());
    }
    if ("EXPIRED".equals(payment.status())) {
      store.markExpired(order.id());
    }
    return new ReturnResult(ReturnState.NOT_COMPLETED, store.byId(order.id()).orElseThrow());
  }

  static String randomToken() {
    byte[] bytes = new byte[32];
    RANDOM.nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  /** PKCE S256: BASE64URL(SHA-256(verifier)). */
  static String codeChallenge(String verifier) {
    try {
      byte[] hash = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
      return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String enc(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }

  static String newOrderRef() {
    var ref = new StringBuilder("GH-");
    for (int i = 0; i < 8; i++) {
      ref.append(REF_ALPHABET.charAt(RANDOM.nextInt(REF_ALPHABET.length())));
    }
    return ref.toString();
  }
}
