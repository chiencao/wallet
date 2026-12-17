// nexxo-fp: 353d9855
package com.demobank;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Typed view of {@code bank.*} (application.yml). The bank holds only its own secrets: its token-signing key pair,
 * the webhook secret it shares with the wallet, and the <em>public</em> keys of its registered API clients.
 *
 * @param baseUrl public URL (browser, links)
 * @param internalBaseUrl URL other systems use to reach the bank (Docker network name, or the public URL in production)
 */
@ConfigurationProperties(prefix = "bank")
public record BankProperties(
    String baseUrl,
    String internalBaseUrl,
    String walletWebhookUrl,
    String webhookSecret,
    String tokenSigningPrivateKey,
    String tokenSigningPublicKey,
    Map<String, Client> clients) {

  public record Client(String publicKey, String scopes) {}
}
