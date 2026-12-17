// nexxo-fp: 7e1b44f9
package com.walletdemo.oauth;

import java.util.UUID;

/**
 * A registered OAuth client. {@code wallet-web} is the wallet's own web app (from configuration, no secret: its
 * codes are redeemed inside the wallet backend only). A merchant client comes from {@code wallet.merchants}
 * ({@code client_secret_hash} = SHA-256 of its secret) and must use pushed authorization requests.
 */
record OAuthClient(String clientId, String name, String redirectUri, String secretHash, UUID merchantId,
    UUID sellerUserId) {

  static final String WEB_CLIENT_ID = "wallet-web";
  static final String WEB_SCOPE = "wallet";
  static final String PAYMENT_SCOPE = "payment";

  boolean isWeb() {
    return merchantId == null;
  }

  String scope() {
    return isWeb() ? WEB_SCOPE : PAYMENT_SCOPE;
  }
}
