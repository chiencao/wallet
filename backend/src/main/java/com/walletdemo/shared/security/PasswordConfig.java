// nexxo-fp: 040a5ee0
package com.walletdemo.shared.security;

import com.walletdemo.shared.web.ApiException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * Argon2id with OWASP-recommended minimum parameters: m = 19 MiB, t = 2, p = 1, 16-byte salt, 32-byte hash.
 *
 * <p>Each hash holds ~19 MiB of heap, so at most {@link #MAX_CONCURRENT_HASHES} run at once: on a 512 MB instance a
 * burst of logins/sign-ups would otherwise exhaust memory (found by the independent review). Callers that cannot get a
 * slot within {@link #WAIT_SECONDS} get 503 "busy" instead of piling up.
 */
@Configuration
public class PasswordConfig {

  static final int MAX_CONCURRENT_HASHES = 4;
  static final long WAIT_SECONDS = 5;

  @Bean
  public PasswordEncoder passwordEncoder() {
    return new BoundedPasswordEncoder(new Argon2PasswordEncoder(16, 32, 1, 19 * 1024, 2), MAX_CONCURRENT_HASHES);
  }

  /** Limits how many expensive hash operations run concurrently. */
  static final class BoundedPasswordEncoder implements PasswordEncoder {

    private final PasswordEncoder delegate;
    private final Semaphore slots;

    BoundedPasswordEncoder(PasswordEncoder delegate, int permits) {
      this.delegate = delegate;
      this.slots = new Semaphore(permits, true);
    }

    @Override
    public String encode(CharSequence rawPassword) {
      acquire();
      try {
        return delegate.encode(rawPassword);
      } finally {
        slots.release();
      }
    }

    @Override
    public boolean matches(CharSequence rawPassword, String encodedPassword) {
      acquire();
      try {
        return delegate.matches(rawPassword, encodedPassword);
      } finally {
        slots.release();
      }
    }

    @Override
    public boolean upgradeEncoding(String encodedPassword) {
      return delegate.upgradeEncoding(encodedPassword);
    }

    private void acquire() {
      try {
        if (!slots.tryAcquire(WAIT_SECONDS, TimeUnit.SECONDS)) {
          throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "busy", "Service busy",
              "Too many sign-in requests right now. Please try again in a moment.");
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("interrupted while waiting for a password-hash slot", e);
      }
    }
  }
}
