// nexxo-fp: b0ac98e7
package com.walletdemo.payment;

import com.walletdemo.payment.PaymentService.ConfirmResult;
import com.walletdemo.shared.security.CurrentUser;
import com.walletdemo.shared.web.RequestInfo;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Pay page API for the wallet SPA ({@code /wallet/pay/{id}}); requires a signed-in USER (JWT cookie + CSRF). */
@RestController
@RequestMapping("/api/payments")
class PaymentController {

  /** {@code merchantReturnUrl}: back to the merchant's site (its return page shows the order status). */
  record PaymentView(UUID id, String merchantName, long amountMinor, String orderRef, String status,
      Instant expiresAt, String merchantReturnUrl) {}

  private final PaymentService payments;

  PaymentController(PaymentService payments) {
    this.payments = payments;
  }

  @GetMapping("/{id}")
  PaymentView get(@PathVariable UUID id) {
    PaymentIntent intent = payments.getForCustomer(id);
    return new PaymentView(intent.id(), intent.merchantName(), intent.amountMinor(), intent.orderRef(),
        intent.effectiveStatus(payments.now()), intent.expiresAt(), intent.redirectUrl());
  }

  @PostMapping("/{id}/confirm")
  ConfirmResult confirm(@PathVariable UUID id, Authentication authentication, HttpServletRequest request) {
    return payments.confirm(id, CurrentUser.id(authentication), RequestInfo.of(request));
  }
}
