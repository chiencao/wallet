// nexxo-fp: abb6fb74
package com.gadgethub;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Typed view of {@code shop.*} (application.yml). The shop's only secret is its merchant API key for the wallet.
 *
 * @param baseUrl public URL of the shop (the wallet sends the customer back to {@code baseUrl + "/return"})
 * @param walletApiUrl how the shop's server reaches the wallet's merchant API (inside Docker: http://wallet:8080)
 */
@ConfigurationProperties(prefix = "shop")
public record ShopProperties(String baseUrl, String walletApiUrl, String merchantApiKey) {}
