// nexxo-fp: 393cf8e0
package com.walletdemo.payment;

import com.walletdemo.oauth.AuthorizationService;
import com.walletdemo.shared.security.MerchantPrincipal;
import com.walletdemo.shared.security.PaymentGrant;
import com.walletdemo.shared.web.RequestInfo;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Merchant API (docs/design.md §6). The merchant creates a payment by pushing an authorization request
 * ({@code POST /oauth2/par}); after the customer approved it and the code was redeemed, the merchant charges it here
 * with the access token. Status lookups use the merchant's client credentials (HTTP Basic).
 */
@RestController
@RequestMapping("/api/merchant/v1")
class MerchantPaymentController {

  record PaymentStatus(UUID id, String status, long amountMinor, String currency, String orderRef) {

    static PaymentStatus of(PaymentIntent intent, java.time.Instant now) {
      return new PaymentStatus(intent.id(), intent.effectiveStatus(now), intent.amountMinor(), intent.currency(),
          intent.orderRef());
    }
  }

  private final PaymentService payments;
  private final AuthorizationService authorization;

  MerchantPaymentController(PaymentService payments, AuthorizationService authorization) {
    this.payments = payments;
    this.authorization = authorization;
  }

  /**
   * Moves the money of the payment the token was issued for (scope {@code payment}). Repeating it is safe: the
   * second call returns the same SUCCEEDED payment. Not enough money → 422 {@code insufficient-funds}.
   */
  @PostMapping("/charges")
  PaymentStatus charge(@AuthenticationPrincipal PaymentGrant grant, HttpServletRequest request) {
    PaymentIntent intent = payments.confirm(grant.paymentIntentId(), grant.userId(), RequestInfo.of(request));
    return PaymentStatus.of(intent, payments.now());
  }

  /**
   * Recovery path with the client credentials: charges a payment the customer already approved, when the merchant
   * lost its token (see {@link AuthorizationService#approvingCustomer}). Idempotent like {@link #charge}.
   */
  @PostMapping("/payment-intents/{id}/charge")
  PaymentStatus chargeApproved(@AuthenticationPrincipal MerchantPrincipal merchant, @PathVariable UUID id,
      HttpServletRequest request) {
    UUID customer = authorization.approvingCustomer(merchant.merchantId(), id);
    return PaymentStatus.of(payments.confirm(id, customer, RequestInfo.of(request)), payments.now());
  }

  @GetMapping("/payment-intents/{id}")
  PaymentStatus get(@AuthenticationPrincipal MerchantPrincipal merchant, @PathVariable UUID id) {
    return PaymentStatus.of(payments.getForMerchant(merchant, id), payments.now());
  }
}
