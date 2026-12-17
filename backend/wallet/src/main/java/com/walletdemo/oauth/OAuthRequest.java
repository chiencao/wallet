// nexxo-fp: b0b4a5ee
package com.walletdemo.oauth;

import java.time.Instant;
import java.util.UUID;

/** One row of {@code wallet.oauth_requests}: an authorization request until its code is redeemed. */
record OAuthRequest(UUID id, String clientId, String redirectUri, String scope, String state, String codeChallenge,
    UUID paymentIntentId, String status, UUID userId, Instant codeExpiresAt, Instant codeUsedAt, Instant expiresAt) {

  static final String PENDING = "PENDING";
  static final String APPROVED = "APPROVED";
  static final String DENIED = "DENIED";

  boolean isOpenAt(Instant now) {
    return PENDING.equals(status) && now.isBefore(expiresAt);
  }
}
