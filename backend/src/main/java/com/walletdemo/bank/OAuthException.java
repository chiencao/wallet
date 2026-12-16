// nexxo-fp: 2c53c102
package com.walletdemo.bank;

import org.springframework.http.HttpStatus;

/** An OAuth error, rendered as RFC 6749 §5.2 JSON {@code {error, error_description}} (or RFC 6750 for the API). */
class OAuthException extends RuntimeException {

  private final HttpStatus status;
  private final String error;

  OAuthException(HttpStatus status, String error, String description) {
    super(description);
    this.status = status;
    this.error = error;
  }

  static OAuthException invalidRequest(String description) {
    return new OAuthException(HttpStatus.BAD_REQUEST, "invalid_request", description);
  }

  static OAuthException invalidClient(String description) {
    return new OAuthException(HttpStatus.UNAUTHORIZED, "invalid_client", description);
  }

  static OAuthException invalidScope(String description) {
    return new OAuthException(HttpStatus.BAD_REQUEST, "invalid_scope", description);
  }

  static OAuthException unsupportedGrantType(String description) {
    return new OAuthException(HttpStatus.BAD_REQUEST, "unsupported_grant_type", description);
  }

  static OAuthException invalidToken(String description) {
    return new OAuthException(HttpStatus.UNAUTHORIZED, "invalid_token", description);
  }

  static OAuthException insufficientScope(String description) {
    return new OAuthException(HttpStatus.FORBIDDEN, "insufficient_scope", description);
  }

  HttpStatus status() {
    return status;
  }

  String error() {
    return error;
  }
}
