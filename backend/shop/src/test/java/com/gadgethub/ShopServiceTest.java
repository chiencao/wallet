// nexxo-fp: 6d37b4a9
package com.gadgethub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gadgethub.ShopService.ReturnState;
import com.gadgethub.ShopStore.CartLine;
import com.gadgethub.ShopStore.Checkout;
import com.gadgethub.ShopStore.Order;
import com.gadgethub.WalletMerchantClient.Payment;
import com.gadgethub.WalletMerchantClient.PaymentRequest;
import com.gadgethub.WalletMerchantClient.Pushed;
import com.gadgethub.WalletMerchantClient.Token;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * The shop on its own, with the wallet faked. Checkout pushes the payment with a fresh state and PKCE challenge; the
 * return page never trusts the redirect: it finds the order by state, redeems the code with that order's verifier,
 * and marks it PAID only when the wallet's charge answer matches the order. The real wallet is in system-tests.
 */
class ShopServiceTest {

  private static final Instant NOW = Instant.parse("2026-12-17T10:00:00Z");
  private static final String ISS = "http://wallet.test";

  private final ShopStore store = mock(ShopStore.class);
  private final WalletMerchantClient wallet = mock(WalletMerchantClient.class);
  private final ShopService shop = new ShopService(store, wallet,
      new ShopProperties("http://shop.test", "http://wallet.internal", "http://wallet.test", "gadgethub", "sk_test"),
      Clock.fixed(NOW, ZoneOffset.UTC));

  private final UUID orderId = UUID.randomUUID();
  private final UUID paymentId = UUID.randomUUID();
  private final Order pending = new Order(orderId, "GH-ABCDEFGH", 9800, "PENDING", null, NOW, null);
  private final Checkout checkout = new Checkout(pending, "verifier-of-this-order");
  private final Token token = new Token("wat_x", "Bearer", 300, "payment",
      List.of(Map.of("type", "payment", "payment_id", paymentId.toString())));

  @Test
  void totalIsTheSumOfLineTotalsInCents() {
    assertThat(ShopService.total(List.of(new CartLine("HP-100", "Headphones", 5999, 1),
        new CartLine("USBC-1M", "Cable", 950, 2)))).isEqualTo(7899);
  }

  @Test
  void orderReferencesAreRandomAndReadable() {
    assertThat(ShopService.newOrderRef()).matches("GH-[A-HJ-NP-Z2-9]{8}").isNotEqualTo(ShopService.newOrderRef());
  }

  @Test
  void checkoutPushesTheChallengeOfTheVerifierItStoresAndSendsOnlyARequestUri() {
    when(store.cart()).thenReturn(List.of(new CartLine("HP-100", "Headphones", 5999, 1)));
    when(wallet.pushAuthorization(any(), any())).thenReturn(
        new Pushed("urn:ietf:params:oauth:request_uri:abc", 900, paymentId));
    var started = shop.checkout(null, null);
    assertThat(started.walletUrl()).isEqualTo("http://wallet.test/oauth2/authorize?client_id=gadgethub"
        + "&request_uri=urn%3Aietf%3Aparams%3Aoauth%3Arequest_uri%3Aabc");

    ArgumentCaptor<String> state = ArgumentCaptor.forClass(String.class);
    ArgumentCaptor<String> verifier = ArgumentCaptor.forClass(String.class);
    verify(store).createOrder(any(), anyString(), eq(5999L), state.capture(), verifier.capture(),
        org.mockito.ArgumentMatchers.isNull());
    ArgumentCaptor<PaymentRequest> pushed = ArgumentCaptor.forClass(PaymentRequest.class);
    verify(wallet).pushAuthorization(any(), pushed.capture());
    assertThat(verifier.getValue()).hasSize(43);
    assertThat(pushed.getValue().state()).isEqualTo(state.getValue());
    assertThat(pushed.getValue().codeChallenge()).isEqualTo(ShopService.codeChallenge(verifier.getValue()))
        .isNotEqualTo(verifier.getValue());
    assertThat(pushed.getValue().amountMinor()).isEqualTo(5999);
    assertThat(started.state()).isEqualTo(state.getValue()); // goes into the browser's cookie
    verify(store).setWalletPaymentId(any(), eq(paymentId)); // known from the start, for recovery
  }

  @Test
  void pkceChallengeMatchesTheRfcExample() {
    assertThat(ShopService.codeChallenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
        .isEqualTo("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM");
  }

  @Test
  void returnWithAStateThatIsNotOursNeverCallsTheWallet() {
    when(store.checkoutByState(any())).thenReturn(Optional.empty());
    assertThat(shop.handleReturn("code", "not-ours", null, ISS, "not-ours").state())
        .isEqualTo(ReturnState.NOT_COMPLETED);
    assertThat(shop.handleReturn("code", null, null, ISS, null).state()).isEqualTo(ReturnState.NOT_COMPLETED);
    verify(wallet, never()).redeemCode(any(), any());
  }

  @Test
  void declinedAtTheWalletIsCancelled() {
    when(store.checkoutByState("s")).thenReturn(Optional.of(checkout));
    assertThat(shop.handleReturn(null, "s", "access_denied", ISS, "s").state()).isEqualTo(ReturnState.CANCELLED);
    verify(wallet, never()).redeemCode(any(), any());
  }

  @Test
  void paidOnlyWhenTheChargeSucceededForTheSameAmountAndOrder() {
    when(store.checkoutByState("s")).thenReturn(Optional.of(checkout));
    when(store.byId(orderId)).thenReturn(Optional.of(pending));
    when(wallet.redeemCode("code", "verifier-of-this-order")).thenReturn(token);

    when(wallet.charge("wat_x")).thenReturn(new Payment(paymentId, "SUCCEEDED", 100, "USD", "GH-ABCDEFGH"));
    assertThat(shop.handleReturn("code", "s", null, ISS, "s").state()).isEqualTo(ReturnState.NOT_COMPLETED);
    when(wallet.charge("wat_x")).thenReturn(new Payment(paymentId, "SUCCEEDED", 9800, "USD", "GH-OTHER"));
    assertThat(shop.handleReturn("code", "s", null, ISS, "s").state()).isEqualTo(ReturnState.NOT_COMPLETED);
    verify(store, never()).markPaid(any(), any());

    when(wallet.charge("wat_x")).thenReturn(new Payment(paymentId, "SUCCEEDED", 9800, "USD", "GH-ABCDEFGH"));
    assertThat(shop.handleReturn("code", "s", null, ISS, "s").state()).isEqualTo(ReturnState.PAID);
    verify(store).markPaid(orderId, NOW);
  }

  @Test
  void notEnoughMoneyAtChargeTimeIsShownAsSuch() {
    when(store.checkoutByState("s")).thenReturn(Optional.of(checkout));
    when(wallet.redeemCode(any(), any())).thenReturn(token);
    when(wallet.charge(any())).thenThrow(new WalletMerchantClient.WalletRejectedException("insufficient-funds", "x"));
    assertThat(shop.handleReturn("code", "s", null, ISS, "s").state()).isEqualTo(ReturnState.NO_FUNDS);
  }

  @Test
  void aLostOrRevokedTokenIsRecoveredWithTheClientCredentials() {
    // Review finding: two returns at once, or a lost token response, left an approved payment uncharged.
    Order withPayment = new Order(orderId, "GH-ABCDEFGH", 9800, "PENDING", paymentId, NOW, null);
    when(store.checkoutByState("s")).thenReturn(Optional.of(new Checkout(withPayment, "verifier-of-this-order")));
    when(store.byId(orderId)).thenReturn(Optional.of(withPayment));
    when(wallet.redeemCode(any(), any())).thenThrow(new WalletMerchantClient.WalletRejectedException("invalid_grant",
        "x"));
    when(wallet.chargeApproved(paymentId)).thenReturn(new Payment(paymentId, "SUCCEEDED", 9800, "USD", "GH-ABCDEFGH"));
    assertThat(shop.handleReturn("code", "s", null, ISS, "s").state()).isEqualTo(ReturnState.PAID);

    when(wallet.chargeApproved(paymentId)).thenThrow(new WalletMerchantClient.WalletRejectedException(
        "payment-not-approved", "x"));
    assertThat(shop.handleReturn("code", "s", null, ISS, "s").state()).isEqualTo(ReturnState.NOT_COMPLETED);
  }

  @Test
  void aReturnInAnotherBrowserOrFromAnotherIssuerIsNotRedeemed() {
    when(store.checkoutByState("s")).thenReturn(Optional.of(checkout));
    // The victim's browser has no checkout cookie (or another one): the attacker's order is not paid with it.
    assertThat(shop.handleReturn("code", "s", null, ISS, null).state()).isEqualTo(ReturnState.NOT_COMPLETED);
    assertThat(shop.handleReturn("code", "s", null, ISS, "other").state()).isEqualTo(ReturnState.NOT_COMPLETED);
    // An answer naming another authorization server (RFC 9207).
    assertThat(shop.handleReturn("code", "s", null, "https://evil.example", "s").state())
        .isEqualTo(ReturnState.NOT_COMPLETED);
    verify(wallet, never()).redeemCode(any(), any());
  }

  @Test
  void aTokenForAnotherPaymentIsNeverCharged() {
    Order withPayment = new Order(orderId, "GH-ABCDEFGH", 9800, "PENDING", paymentId, NOW, null);
    when(store.checkoutByState("s")).thenReturn(Optional.of(new Checkout(withPayment, "verifier-of-this-order")));
    when(wallet.redeemCode(any(), any())).thenReturn(new Token("wat_y", "Bearer", 300, "payment",
        List.of(Map.of("type", "payment", "payment_id", UUID.randomUUID().toString()))));
    assertThat(shop.handleReturn("code", "s", null, ISS, "s").state()).isEqualTo(ReturnState.NOT_COMPLETED);
    verify(wallet, never()).charge(any());
  }

  @Test
  void walletDownMeansUnverifiedNotFailed() {
    when(store.checkoutByState("s")).thenReturn(Optional.of(checkout));
    when(wallet.redeemCode(any(), any())).thenThrow(new WalletMerchantClient.WalletUnavailableException("down", null));
    assertThat(shop.handleReturn("code", "s", null, ISS, "s").state()).isEqualTo(ReturnState.UNVERIFIED);
  }
}
