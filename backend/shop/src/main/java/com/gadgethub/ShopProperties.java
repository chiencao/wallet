// nexxo-fp: abb6fb74
package com.gadgethub;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Typed view of {@code shop.*} (shop.yml). The shop's only secret is its OAuth client secret at the wallet.
 *
 * @param baseUrl public URL of the shop (its registered redirect URI at the wallet is {@code baseUrl + "/return"})
 * @param walletApiUrl how the shop's server reaches the wallet (inside Docker: http://wallet:8080)
 * @param walletPublicUrl the wallet as the customer's browser reaches it (sign-in and consent pages)
 * @param clientId the shop's OAuth client id at the wallet
 * @param clientSecret the shop's OAuth client secret (the wallet stores only its SHA-256)
 */
@ConfigurationProperties(prefix = "shop")
public record ShopProperties(String baseUrl, String walletApiUrl, String walletPublicUrl, String clientId,
    String clientSecret) {

  public String redirectUri() {
    return baseUrl + "/return";
  }
}
