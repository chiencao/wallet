// nexxo-fp: aab77fc6
package com.walletdemo.oauth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PkceTest {

  /** RFC 7636 Appendix B. */
  private static final String VERIFIER = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
  private static final String CHALLENGE = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM";

  @Test
  void matchesTheRfcExample() {
    assertThat(Pkce.challenge(VERIFIER)).isEqualTo(CHALLENGE);
    assertThat(Pkce.verify(VERIFIER, CHALLENGE)).isTrue();
    assertThat(Pkce.isValidChallenge(CHALLENGE)).isTrue();
  }

  @Test
  void rejectsWrongOrMalformedVerifiers() {
    assertThat(Pkce.verify(VERIFIER.replace('d', 'e'), CHALLENGE)).isFalse();
    assertThat(Pkce.verify("too-short", Pkce.challenge("too-short"))).isFalse(); // < 43 characters
    assertThat(Pkce.verify(VERIFIER + "!", CHALLENGE)).isFalse(); // not an allowed character
    assertThat(Pkce.verify(null, CHALLENGE)).isFalse();
    assertThat(Pkce.verify(CHALLENGE, CHALLENGE)).isFalse(); // the "plain" method is not accepted
    assertThat(Pkce.isValidChallenge("plain-value")).isFalse();
  }
}
