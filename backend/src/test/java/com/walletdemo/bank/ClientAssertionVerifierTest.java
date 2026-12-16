// nexxo-fp: d9a0a629
package com.walletdemo.bank;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.walletdemo.shared.crypto.Keys;
import java.security.KeyPair;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** private_key_jwt client assertion checks (RFC 7523), without Spring or a database. */
class ClientAssertionVerifierTest {

  private static final String CLIENT = "wallet-app";
  private static final String AUD = "http://bank.test/bank/oauth/token";
  private static final Instant NOW = Instant.parse("2026-12-17T10:00:00Z");

  private final KeyPair clientKeys = Keys.generateEcKeyPair();
  private final Set<String> usedJtis = new HashSet<>();
  private final ClientAssertionVerifier verifier = new ClientAssertionVerifier(
      Map.of(CLIENT, new ClientAssertionVerifier.RegisteredClient((ECPublicKey) clientKeys.getPublic(),
          Set.of("statements:read"))),
      () -> Set.of(AUD), (jti, exp) -> usedJtis.add(jti), Clock.fixed(NOW, ZoneOffset.UTC));

  @Test
  void acceptsValidAssertionAndGrantsRequestedScope() {
    var client = verify(assertion(b -> { }), "statements:read");
    assertThat(client.clientId()).isEqualTo(CLIENT);
    assertThat(client.scopeString()).isEqualTo("statements:read");
  }

  @Test
  void noScopeRequestedGrantsAllowedScopes() {
    assertThat(verify(assertion(b -> { }), null).scopes()).containsExactly("statements:read");
  }

  @Test
  void rejectsSignatureFromAnotherKey() {
    String forged = sign(claims(b -> { }), (ECPrivateKey) Keys.generateEcKeyPair().getPrivate());
    assertError(() -> verify(forged, "statements:read"), "invalid_client", "signature");
  }

  @Test
  void rejectsTamperedPayload() {
    String[] parts = assertion(b -> { }).split("\\.");
    String otherPayload = assertion(b -> b.expirationTime(Date.from(NOW.plusSeconds(299)))).split("\\.")[1];
    assertError(() -> verify(parts[0] + "." + otherPayload + "." + parts[2], null), "invalid_client", "signature");
  }

  @Test
  void rejectsNonEs256Algorithm() throws Exception {
    var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims(b -> { }));
    jwt.sign(new MACSigner(new byte[32]));
    assertError(() -> verify(jwt.serialize(), null), "invalid_client", "ES256");
  }

  @Test
  void rejectsExpiredAssertion() {
    String expired = assertion(b -> b.issueTime(Date.from(NOW.minusSeconds(120)))
        .expirationTime(Date.from(NOW.minusSeconds(60))));
    assertError(() -> verify(expired, null), "invalid_client", "expired");
  }

  @Test
  void rejectsLifetimeOverFiveMinutes() {
    String longLived = assertion(b -> b.expirationTime(Date.from(NOW.plusSeconds(301))));
    assertError(() -> verify(longLived, null), "invalid_client", "5 minutes");
  }

  @Test
  void rejectsReusedJti() {
    String a = assertion(b -> b.jwtID("same-jti"));
    verify(a, null);
    assertError(() -> verify(a, null), "invalid_client", "already been used");
  }

  @Test
  void rejectsWrongAudience() {
    String other = assertion(b -> b.audience("http://evil.test/oauth/token"));
    assertError(() -> verify(other, null), "invalid_client", "aud");
  }

  @Test
  void rejectsUnknownClientAndSubMismatch() {
    assertError(() -> verify(assertion(b -> b.issuer("other").subject("other")), null), "invalid_client", "Unknown");
    assertError(() -> verify(assertion(b -> b.subject("other")), null), "invalid_client", "sub");
  }

  @Test
  void rejectsScopeNotAllowed() {
    assertError(() -> verify(assertion(b -> { }), "statements:read payments:write"), "invalid_scope", null);
  }

  @Test
  void failedCheckDoesNotConsumeJti() {
    String a = assertion(b -> b.jwtID("keep-me"));
    assertError(() -> verify(a, "payments:write"), "invalid_scope", null);
    assertThat(verify(a, "statements:read").clientId()).isEqualTo(CLIENT);
  }

  @Test
  void rejectsWrongGrantOrAssertionType() {
    assertError(() -> verifier.verify("password", null, ClientAssertionVerifier.ASSERTION_TYPE, assertion(b -> { })),
        "unsupported_grant_type", null);
    assertError(() -> verifier.verify("client_credentials", null, "secret", assertion(b -> { })),
        "invalid_client", null);
    assertError(() -> verifier.verify("client_credentials", null, ClientAssertionVerifier.ASSERTION_TYPE, "junk"),
        "invalid_client", null);
  }

  private ClientAssertionVerifier.VerifiedClient verify(String assertion, String scope) {
    return verifier.verify("client_credentials", scope, ClientAssertionVerifier.ASSERTION_TYPE, assertion);
  }

  private static void assertError(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String error,
      String messagePart) {
    OAuthException e = catchThrowableOfType(OAuthException.class, call);
    assertThat(e).as("expected OAuthException " + error).isNotNull();
    assertThat(e.error()).isEqualTo(error);
    if (messagePart != null) {
      assertThat(e.getMessage()).contains(messagePart);
    }
  }

  private String assertion(Consumer<JWTClaimsSet.Builder> change) {
    return sign(claims(change), (ECPrivateKey) clientKeys.getPrivate());
  }

  private static JWTClaimsSet claims(Consumer<JWTClaimsSet.Builder> change) {
    var b = new JWTClaimsSet.Builder().issuer(CLIENT).subject(CLIENT).audience(AUD)
        .issueTime(Date.from(NOW)).expirationTime(Date.from(NOW.plusSeconds(60)))
        .jwtID(UUID.randomUUID().toString());
    change.accept(b);
    return b.build();
  }

  private static String sign(JWTClaimsSet claims, ECPrivateKey key) {
    try {
      var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.ES256), claims);
      jwt.sign(new ECDSASigner(key));
      return jwt.serialize();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
