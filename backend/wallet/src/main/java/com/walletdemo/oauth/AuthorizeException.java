// nexxo-fp: d9a233bd
package com.walletdemo.oauth;

/**
 * An error at {@code /oauth2/authorize}. When the client or redirect URI cannot be trusted ({@code redirectUri} null)
 * the user sees the error; otherwise it goes back to the client as {@code ?error=...&state=...} (RFC 6749 §4.1.2.1).
 */
class AuthorizeException extends RuntimeException {

  private final String error;
  private final String redirectUri;
  private final String state;

  AuthorizeException(String error, String description, String redirectUri, String state) {
    super(description);
    this.error = error;
    this.redirectUri = redirectUri;
    this.state = state;
  }

  static AuthorizeException shown(String error, String description) {
    return new AuthorizeException(error, description, null, null);
  }

  String error() {
    return error;
  }

  String redirectUri() {
    return redirectUri;
  }

  String state() {
    return state;
  }
}
