// nexxo-fp: 0e682dcc
package com.walletdemo.bankintegration;

import com.walletdemo.shared.web.RequestInfo;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /api/webhooks/bank}. The body is read as the raw String, because the HMAC covers the exact bytes sent:
 * parsing first and re-serializing would break verification. Spring Security lets the path through; the signature is
 * the authentication.
 */
@RestController
class BankWebhookController {

  private final BankWebhookService service;

  BankWebhookController(BankWebhookService service) {
    this.service = service;
  }

  @PostMapping("/api/webhooks/bank")
  ResponseEntity<Map<String, String>> receive(@RequestBody(required = false) String rawBody,
      @RequestHeader(name = WebhookSignature.HEADER, required = false) String signature,
      HttpServletRequest request) {
    var outcome = service.handle(rawBody, signature, RequestInfo.of(request));
    HttpStatus status = outcome == BankWebhookService.Outcome.UNKNOWN_ACCOUNT ? HttpStatus.ACCEPTED : HttpStatus.OK;
    return ResponseEntity.status(status).body(Map.of("status", outcome.name()));
  }
}
