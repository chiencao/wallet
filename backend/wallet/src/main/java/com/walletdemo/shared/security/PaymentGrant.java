// nexxo-fp: 23677b8b
package com.walletdemo.shared.security;

import java.util.UUID;

/**
 * A merchant calling with an OAuth access token (scope {@code payment}): the customer {@code userId} approved
 * payment {@code paymentIntentId} for merchant {@code merchantId}.
 */
public record PaymentGrant(String clientId, UUID merchantId, UUID userId, UUID paymentIntentId) {}
