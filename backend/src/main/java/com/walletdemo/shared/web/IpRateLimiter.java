// nexxo-fp: 236b951d
package com.walletdemo.shared.web;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;

/**
 * Per-IP token bucket kept in memory (Caffeine, idle buckets expire). {@code capacity} attempts, refilled evenly over
 * one minute. In-memory means per instance: with N instances an IP gets N× the budget (documented trade-off; a shared
 * store such as Redis or Postgres would fix it). The per-account lockout is the hard limit on password guessing.
 */
public final class IpRateLimiter {

  private final int capacity;
  private final double tokensPerNano;
  private final Cache<String, Bucket> buckets = Caffeine.newBuilder()
      .expireAfterAccess(Duration.ofMinutes(5))
      .maximumSize(100_000)
      .build();

  public IpRateLimiter(int perMinute) {
    this.capacity = perMinute;
    this.tokensPerNano = perMinute / (double) Duration.ofMinutes(1).toNanos();
  }

  /** Takes one token. Returns 0 when allowed, otherwise the seconds to wait before the next attempt (≥ 1). */
  public long tryAcquire(String ip) {
    Bucket bucket = buckets.get(ip == null ? "unknown" : ip, k -> new Bucket(capacity, System.nanoTime()));
    synchronized (bucket) {
      long now = System.nanoTime();
      bucket.tokens = Math.min(capacity, bucket.tokens + (now - bucket.updatedNanos) * tokensPerNano);
      bucket.updatedNanos = now;
      if (bucket.tokens >= 1) {
        bucket.tokens -= 1;
        return 0;
      }
      double nanosToNext = (1 - bucket.tokens) / tokensPerNano;
      return Math.max(1, (long) Math.ceil(nanosToNext / 1_000_000_000d));
    }
  }

  private static final class Bucket {
    double tokens;
    long updatedNanos;

    Bucket(double tokens, long updatedNanos) {
      this.tokens = tokens;
      this.updatedNanos = updatedNanos;
    }
  }
}
