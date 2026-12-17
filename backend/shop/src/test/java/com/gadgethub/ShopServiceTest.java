// nexxo-fp: 6d37b4a9
package com.gadgethub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gadgethub.ShopService.ReturnState;
import com.gadgethub.ShopStore.CartLine;
import com.gadgethub.ShopStore.Order;
import com.gadgethub.WalletMerchantClient.IntentStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The shop on its own, with the wallet faked: the return page never trusts the redirect, only the wallet's answer
 * about the payment (status, amount and order reference must all match). The real wallet is in system-tests.
 */
class ShopServiceTest {

  private static final Instant NOW = Instant.parse("2026-12-17T10:00:00Z");

  private final ShopStore store = mock(ShopStore.class);
  private final WalletMerchantClient wallet = mock(WalletMerchantClient.class);
  private final ShopService shop = new ShopService(store, wallet,
      new ShopProperties("http://shop.test", "http://wallet.test", "sk_test"), Clock.fixed(NOW, ZoneOffset.UTC));

  private final UUID orderId = UUID.randomUUID();
  private final UUID paymentId = UUID.randomUUID();
  private final Order pending = new Order(orderId, "GH-ABCDEFGH", 9800, "PENDING", paymentId, NOW, null);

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
  void returnWithAnIdThatIsNotOursNeverCallsTheWallet() {
    when(store.byWalletPaymentId(any())).thenReturn(Optional.empty());
    assertThat(shop.handleReturn(UUID.randomUUID().toString()).state()).isEqualTo(ReturnState.NOT_COMPLETED);
    assertThat(shop.handleReturn("not-a-uuid").state()).isEqualTo(ReturnState.NOT_COMPLETED);
    assertThat(shop.handleReturn(null).state()).isEqualTo(ReturnState.NOT_COMPLETED);
    verify(wallet, never()).getIntent(any());
  }

  @Test
  void paidOnlyWhenTheWalletSaysSucceededForTheSameAmountAndOrder() {
    when(store.byWalletPaymentId(paymentId)).thenReturn(Optional.of(pending));
    when(store.byId(orderId)).thenReturn(Optional.of(pending));

    when(wallet.getIntent(paymentId)).thenReturn(new IntentStatus(paymentId, "SUCCEEDED", 100, "GH-ABCDEFGH"));
    assertThat(shop.handleReturn(paymentId.toString()).state()).isEqualTo(ReturnState.NOT_COMPLETED);
    when(wallet.getIntent(paymentId)).thenReturn(new IntentStatus(paymentId, "SUCCEEDED", 9800, "GH-OTHER"));
    assertThat(shop.handleReturn(paymentId.toString()).state()).isEqualTo(ReturnState.NOT_COMPLETED);
    verify(store, never()).markPaid(any(), any());

    when(wallet.getIntent(paymentId)).thenReturn(new IntentStatus(paymentId, "SUCCEEDED", 9800, "GH-ABCDEFGH"));
    assertThat(shop.handleReturn(paymentId.toString()).state()).isEqualTo(ReturnState.PAID);
    verify(store).markPaid(orderId, NOW);
  }

  @Test
  void walletDownMeansUnverifiedNotFailed() {
    when(store.byWalletPaymentId(paymentId)).thenReturn(Optional.of(pending));
    when(wallet.getIntent(paymentId)).thenThrow(new WalletMerchantClient.WalletUnavailableException("down", null));
    assertThat(shop.handleReturn(paymentId.toString()).state()).isEqualTo(ReturnState.UNVERIFIED);
  }
}
