// nexxo-fp: 33cf3c4f
package com.walletdemo.bank;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.walletdemo.shared.crypto.Keys;
import java.security.KeyPair;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/** The bank's own access tokens: issued by the token endpoint, checked by the statement API. */
class BankAccessTokensTest {

  private static final Instant NOW = Instant.parse("2026-12-17T10:00:00Z");
  private final KeyPair bankKeys = Keys.generateEcKeyPair();

  private BankAccessTokens at(Instant now) {
    return new BankAccessTokens((ECPrivateKey) bankKeys.getPrivate(), (ECPublicKey) bankKeys.getPublic(),
        Clock.fixed(now, ZoneOffset.UTC));
  }

  @Test
  void issuedTokenVerifiesWithScope() {
    var issued = at(NOW).issue("wallet-app", "statements:read");
    assertThat(issued.expiresInSeconds()).isEqualTo(300);
    assertThat(at(NOW.plusSeconds(299)).verify(issued.token(), "statements:read")).isEqualTo("wallet-app");
  }

  @Test
  void expiredTokenIsRejected() {
    var issued = at(NOW).issue("wallet-app", "statements:read");
    assertThat(error(at(NOW.plusSeconds(300)), issued.token(), "statements:read").error()).isEqualTo("invalid_token");
  }

  @Test
  void missingScopeIsForbidden() {
    var issued = at(NOW).issue("wallet-app", "other:scope");
    var e = error(at(NOW), issued.token(), "statements:read");
    assertThat(e.error()).isEqualTo("insufficient_scope");
    assertThat(e.status().value()).isEqualTo(403);
  }

  @Test
  void tokenFromAnotherKeyOrGarbageIsRejected() {
    var otherKeys = Keys.generateEcKeyPair();
    var other = new BankAccessTokens((ECPrivateKey) otherKeys.getPrivate(), (ECPublicKey) otherKeys.getPublic(),
        Clock.fixed(NOW, ZoneOffset.UTC));
    String foreign = other.issue("wallet-app", "statements:read").token();
    assertThat(error(at(NOW), foreign, "statements:read").error()).isEqualTo("invalid_token");
    assertThat(error(at(NOW), "not-a-jwt", "statements:read").error()).isEqualTo("invalid_token");
    assertThat(error(at(NOW), null, "statements:read").error()).isEqualTo("invalid_token");
  }

  private static OAuthException error(BankAccessTokens tokens, String token, String scope) {
    OAuthException e = catchThrowableOfType(OAuthException.class, () -> tokens.verify(token, scope));
    assertThat(e).isNotNull();
    return e;
  }
}
