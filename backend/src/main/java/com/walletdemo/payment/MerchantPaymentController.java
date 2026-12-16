// nexxo-fp: 072cdc21
package com.walletdemo.payment;

import com.walletdemo.payment.PaymentService.CreateIntent;
import com.walletdemo.shared.security.MerchantPrincipal;
import com.walletdemo.shared.web.RequestInfo;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Merchant API (docs/design.md §6), authenticated by MerchantApiKeyFilter ({@code Bearer sk_...}). */
@RestController
@RequestMapping("/api/merchant/v1/payment-intents")
class MerchantPaymentController {

  record CreatedIntent(UUID id, String status, String checkoutUrl) {}

  record IntentStatus(UUID id, String status, long amountMinor, String orderRef) {}

  private final PaymentService payments;

  MerchantPaymentController(PaymentService payments) {
    this.payments = payments;
  }

  /** 201 on first call; 200 with the same intent when the Idempotency-Key and body are replayed. */
  @PostMapping
  ResponseEntity<CreatedIntent> create(@AuthenticationPrincipal MerchantPrincipal merchant,
      @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
      @RequestBody CreateIntent body, HttpServletRequest request) {
    var result = payments.create(merchant, idempotencyKey, body, RequestInfo.of(request));
    PaymentIntent intent = result.intent();
    return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
        .body(new CreatedIntent(intent.id(), intent.effectiveStatus(payments.now()), payments.checkoutUrl(intent)));
  }

  @GetMapping("/{id}")
  IntentStatus get(@AuthenticationPrincipal MerchantPrincipal merchant, @PathVariable UUID id) {
    PaymentIntent intent = payments.getForMerchant(merchant, id);
    return new IntentStatus(intent.id(), intent.effectiveStatus(payments.now()), intent.amountMinor(),
        intent.orderRef());
  }
}
