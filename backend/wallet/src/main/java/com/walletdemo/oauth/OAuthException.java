// nexxo-fp: 8908e078
package com.walletdemo.oauth;

import org.springframework.http.HttpStatus;

/**
 * An error of the token or PAR endpoint, answered as RFC 6749 §5.2 JSON: {@code {"error", "error_description"}}.
 */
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

  static OAuthException invalidGrant(String description) {
    return new OAuthException(HttpStatus.BAD_REQUEST, "invalid_grant", description);
  }

  static OAuthException invalidClient() {
    return new OAuthException(HttpStatus.UNAUTHORIZED, "invalid_client", "Client authentication failed.");
  }

  HttpStatus status() {
    return status;
  }

  String error() {
    return error;
  }
}
