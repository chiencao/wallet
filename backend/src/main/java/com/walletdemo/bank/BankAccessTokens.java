// nexxo-fp: e9211a8a
package com.walletdemo.bank;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.UUID;

/**
 * The bank's own access tokens: ES256 JWTs signed with the bank's key, {@code aud = "bank-api"}, 5 minutes,
 * {@code scope} claim. Issued by the token endpoint, verified by the bank API.
 */
public class BankAccessTokens {

  public static final String ISSUER = "demo-bank";
  public static final String AUDIENCE = "bank-api";
  public static final Duration TTL = Duration.ofMinutes(5);

  public record Issued(String token, long expiresInSeconds) {}

  private final ECPrivateKey signingKey;
  private final ECPublicKey verificationKey;
  private final Clock clock;

  public BankAccessTokens(ECPrivateKey signingKey, ECPublicKey verificationKey, Clock clock) {
    this.signingKey = signingKey;
    this.verificationKey = verificationKey;
    this.clock = clock;
  }

  public Issued issue(String clientId, String scope) {
    Instant now = clock.instant();
    JWTClaimsSet claims = new JWTClaimsSet.Builder()
        .issuer(ISSUER).subject(clientId).audience(AUDIENCE)
        .issueTime(Date.from(now)).expirationTime(Date.from(now.plus(TTL)))
        .jwtID(UUID.randomUUID().toString())
        .claim("scope", scope)
        .build();
    try {
      SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.ES256), claims);
      jwt.sign(new ECDSASigner(signingKey));
      return new Issued(jwt.serialize(), TTL.toSeconds());
    } catch (JOSEException e) {
      throw new IllegalStateException("Cannot sign bank access token", e);
    }
  }

  /**
   * Verifies a bearer token for the bank API and that it carries {@code requiredScope}.
   *
   * @throws OAuthException invalid_token (401) or insufficient_scope (403)
   */
  public String verify(String bearerToken, String requiredScope) {
    if (bearerToken == null || bearerToken.isBlank()) {
      throw OAuthException.invalidToken("Bearer token required");
    }
    JWTClaimsSet claims;
    try {
      SignedJWT jwt = SignedJWT.parse(bearerToken);
      if (!JWSAlgorithm.ES256.equals(jwt.getHeader().getAlgorithm())
          || !jwt.verify(new ECDSAVerifier(verificationKey))) {
        throw OAuthException.invalidToken("Token signature is invalid");
      }
      claims = jwt.getJWTClaimsSet();
    } catch (ParseException | JOSEException e) {
      throw OAuthException.invalidToken("Token is malformed");
    }
    if (!ISSUER.equals(claims.getIssuer())) {
      throw OAuthException.invalidToken("Token issuer is wrong");
    }
    if (claims.getAudience() == null || !claims.getAudience().contains(AUDIENCE)) {
      throw OAuthException.invalidToken("Token audience is wrong");
    }
    Date exp = claims.getExpirationTime();
    if (exp == null || !exp.toInstant().isAfter(clock.instant())) {
      throw OAuthException.invalidToken("Token has expired");
    }
    Object scope = claims.getClaim("scope");
    List<String> scopes = scope instanceof String s ? Arrays.asList(s.split(" ")) : List.of();
    if (!scopes.contains(requiredScope)) {
      throw OAuthException.insufficientScope("Token lacks scope " + requiredScope);
    }
    return claims.getSubject();
  }
}
