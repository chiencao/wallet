// nexxo-fp: c9cbce5a
package com.walletdemo.transfer;

import com.walletdemo.shared.security.CurrentUser;
import com.walletdemo.shared.web.GlobalExceptionHandler;
import com.walletdemo.shared.web.RequestInfo;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /api/transfers}: 201 with the transaction when money moved, 200 with the same body when the
 * Idempotency-Key was already used with the same body (no money moved this time).
 */
@RestController
public class TransferController {

  private final TransferService transfers;

  public TransferController(TransferService transfers) {
    this.transfers = transfers;
  }

  @PostMapping("/api/transfers")
  ResponseEntity<TransactionQueries.Detail> transfer(Authentication auth,
      @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
      @RequestBody(required = false) TransferService.TransferRequest body, HttpServletRequest request) {
    TransferService.Result result = transfers.transfer(CurrentUser.id(auth), idempotencyKey, body,
        RequestInfo.of(request));
    return ResponseEntity.status(result.replayed() ? HttpStatus.OK : HttpStatus.CREATED).body(result.transaction());
  }

  /** Malformed JSON is a client error (400), not an internal one. */
  @ExceptionHandler(HttpMessageNotReadableException.class)
  ProblemDetail unreadable(HttpMessageNotReadableException e) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "The body is not valid JSON.");
    problem.setType(GlobalExceptionHandler.type("invalid-json"));
    problem.setTitle("Invalid request");
    return problem;
  }
}
