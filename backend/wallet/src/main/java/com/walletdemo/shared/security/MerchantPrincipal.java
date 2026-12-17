// nexxo-fp: 4840bd73
package com.walletdemo.shared.security;

import java.util.UUID;

/** Authenticated merchant (shop backend) calling /api/merchant/**. */
public record MerchantPrincipal(UUID merchantId, String name, UUID sellerUserId) {}
