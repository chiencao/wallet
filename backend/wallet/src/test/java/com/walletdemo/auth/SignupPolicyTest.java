// nexxo-fp: bb08a3f3
package com.walletdemo.auth;

import com.walletdemo.shared.web.IpRateLimiter;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Unit tests: sign-up rules and the per-IP token bucket. */
class SignupPolicyTest {

  @Test
  void acceptsAValidSignup() {
    assertThat(SignupPolicy.validate("ana@example.com", "Ana", "plum-orbit-lantern-42")).isEmpty();
  }

  @Test
  void noCompositionRulesLongPassphraseIsFine() {
    assertThat(SignupPolicy.validate("ana@example.com", "Ana", "correct horse battery")).isEmpty();
  }

  @Test
  void normalisesEmail() {
    assertThat(SignupPolicy.normaliseEmail("  Ana.B@Example.COM ")).isEqualTo("ana.b@example.com");
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "ana", "ana@", "@example.com", "ana@example", "ana b@example.com", "ana@@example.com"})
  void rejectsBadEmails(String email) {
    assertThat(SignupPolicy.validate(email, "Ana", "plum-orbit-lantern-42"))
        .anySatisfy(e -> assertThat(e).containsEntry("field", "email"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"password1234", "PASSWORD1234", "123456789012", "qwertyuiop12", "iloveyou1234"})
  void rejectsCommonPasswords(String password) {
    assertThat(SignupPolicy.validate("ana@example.com", "Ana", password))
        .anySatisfy(e -> assertThat(e).containsEntry("field", "password"));
  }

  @Test
  void rejectsPasswordEqualToEmailOrName() {
    assertThat(SignupPolicy.validate("ana.long@example.com", "Ana", "ana.long@example.com")).hasSize(1);
    assertThat(SignupPolicy.validate("ana@example.com", "Anastasia Longname", "anastasia longname")).hasSize(1);
  }

  @Test
  void lengthIsCountedInCharactersNotBytes() {
    assertThat(SignupPolicy.validate("ana@example.com", "Ana", "ééééééééééé")).hasSize(1); // 11
    assertThat(SignupPolicy.validate("ana@example.com", "Ana", "éééééééééééé")).isEmpty(); // 12
  }

  @Test
  void rateLimiterAllowsCapacityThenAsksToWait() {
    IpRateLimiter limiter = new IpRateLimiter(3);
    assertThat(limiter.tryAcquire("1.2.3.4")).isZero();
    assertThat(limiter.tryAcquire("1.2.3.4")).isZero();
    assertThat(limiter.tryAcquire("1.2.3.4")).isZero();
    assertThat(limiter.tryAcquire("1.2.3.4")).isBetween(1L, 20L);
    assertThat(limiter.tryAcquire("5.6.7.8")).isZero();
  }
}
