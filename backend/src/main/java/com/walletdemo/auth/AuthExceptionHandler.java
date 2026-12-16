// nexxo-fp: cf08ee96
package com.walletdemo.auth;

import com.walletdemo.shared.web.GlobalExceptionHandler;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Missing or malformed JSON body on the auth endpoints → 400 problem (the shared handler would answer 500).
 * TODO(lead): move into GlobalExceptionHandler for every module; then delete this class.
 */
@RestControllerAdvice(assignableTypes = AuthController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
class AuthExceptionHandler {

  @ExceptionHandler(HttpMessageNotReadableException.class)
  ProblemDetail unreadableBody(HttpMessageNotReadableException e) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Request body is missing or not valid JSON.");
    problem.setType(GlobalExceptionHandler.type("invalid-request"));
    problem.setTitle("Invalid request");
    return problem;
  }
}
