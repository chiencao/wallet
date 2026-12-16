// nexxo-fp: 6cc5993d
package com.walletdemo.bank;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.security.interfaces.ECPublicKey;
import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Client authentication with {@code private_key_jwt} (RFC 7523 §2.2, OpenID Connect Core §9): the client proves who
 * it is by signing a short-lived JWT with its private key; the bank checks it with the public key registered for that
 * client. No shared secret ever crosses the network.
 *
 * <p>Checks: ES256 signature by the registered key; {@code iss} = {@code sub} = client id; {@code aud} is this token
 * endpoint; {@code exp} in the future and at most 5 minutes after {@code iat}; {@code jti} never seen before (replay
 * protection, stored until the assertion expires); requested scopes ⊆ scopes allowed for the client.
 */
public class ClientAssertionVerifier {

  public static final String ASSERTION_TYPE = "urn:ietf:params:oauth:client-assertion-type:jwt-bearer";

  static final Duration MAX_LIFETIME = Duration.ofMinutes(5);
  static final Duration CLOCK_SKEW = Duration.ofSeconds(30);

  public record RegisteredClient(ECPublicKey publicKey, Set<String> scopes) {}

  public record VerifiedClient(String clientId, Set<String> scopes) {
    public String scopeString() {
      return String.join(" ", scopes);
    }
  }

  /** Remembers used assertion ids. Returns false if the jti was already used (insert-or-fail). */
  public interface JtiStore {
    boolean markUsed(String jti, Instant expiresAt);
  }

  private final Map<String, RegisteredClient> clients;
  private final Supplier<Set<String>> acceptedAudiences;
  private final JtiStore jtiStore;
  private final Clock clock;

  public ClientAssertionVerifier(Map<String, RegisteredClient> clients, Supplier<Set<String>> acceptedAudiences,
      JtiStore jtiStore, Clock clock) {
    this.clients = Map.copyOf(clients);
    this.acceptedAudiences = acceptedAudiences;
    this.jtiStore = jtiStore;
    this.clock = clock;
  }

  /**
   * Validates a token request (form parameters of {@code POST /bank/oauth/token}).
   *
   * @throws OAuthException with the RFC 6749 error code
   */
  public VerifiedClient verify(String grantType, String scope, String assertionType, String assertion) {
    if (!"client_credentials".equals(grantType)) {
      throw OAuthException.unsupportedGrantType("Only grant_type=client_credentials is supported");
    }
    if (!ASSERTION_TYPE.equals(assertionType) || assertion == null || assertion.isBlank()) {
      throw OAuthException.invalidClient("Client authentication must use private_key_jwt (" + ASSERTION_TYPE + ")");
    }

    SignedJWT jwt;
    JWTClaimsSet claims;
    try {
      jwt = SignedJWT.parse(assertion);
      claims = jwt.getJWTClaimsSet();
    } catch (ParseException e) {
      throw OAuthException.invalidClient("client_assertion is not a signed JWT");
    }
    if (!JWSAlgorithm.ES256.equals(jwt.getHeader().getAlgorithm())) {
      throw OAuthException.invalidClient("client_assertion must be signed with ES256");
    }

    String clientId = claims.getIssuer();
    RegisteredClient client = clientId == null ? null : clients.get(clientId);
    if (client == null) {
      throw OAuthException.invalidClient("Unknown client");
    }
    if (!clientId.equals(claims.getSubject())) {
      throw OAuthException.invalidClient("client_assertion sub must equal iss (the client id)");
    }
    try {
      if (!jwt.verify(new ECDSAVerifier(client.publicKey()))) {
        throw OAuthException.invalidClient("client_assertion signature is invalid");
      }
    } catch (JOSEException e) {
      throw OAuthException.invalidClient("client_assertion signature is invalid");
    }

    Set<String> audiences = acceptedAudiences.get();
    if (claims.getAudience() == null || claims.getAudience().stream().noneMatch(audiences::contains)) {
      throw OAuthException.invalidClient("client_assertion aud must be this token endpoint");
    }

    Instant now = clock.instant();
    if (claims.getExpirationTime() == null || claims.getIssueTime() == null) {
      throw OAuthException.invalidClient("client_assertion needs exp and iat");
    }
    Instant exp = claims.getExpirationTime().toInstant();
    Instant iat = claims.getIssueTime().toInstant();
    if (!exp.isAfter(now)) {
      throw OAuthException.invalidClient("client_assertion has expired");
    }
    if (iat.isAfter(now.plus(CLOCK_SKEW))) {
      throw OAuthException.invalidClient("client_assertion iat is in the future");
    }
    if (Duration.between(iat, exp).compareTo(MAX_LIFETIME) > 0) {
      throw OAuthException.invalidClient("client_assertion lifetime must not exceed 5 minutes");
    }
    String jti = claims.getJWTID();
    if (jti == null || jti.isBlank() || jti.length() > 128) {
      throw OAuthException.invalidClient("client_assertion needs a jti (max 128 characters)");
    }

    Set<String> granted = grantedScopes(scope, client.scopes());

    // Last: only a fully valid assertion consumes its jti.
    if (!jtiStore.markUsed(jti, exp)) {
      throw OAuthException.invalidClient("client_assertion has already been used");
    }
    return new VerifiedClient(clientId, granted);
  }

  static Set<String> grantedScopes(String requested, Set<String> allowed) {
    if (requested == null || requested.isBlank()) {
      return Collections.unmodifiableSet(new LinkedHashSet<>(allowed));
    }
    Set<String> wanted = new LinkedHashSet<>(Arrays.asList(requested.trim().split("\\s+")));
    if (!allowed.containsAll(wanted)) {
      throw OAuthException.invalidScope("Requested scope is not allowed for this client");
    }
    return Collections.unmodifiableSet(wanted);
  }
}
