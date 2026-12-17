// nexxo-fp: 0dde2979
package com.walletdemo.shared.money;

import java.util.regex.Pattern;

/**
 * Money is a {@code long} number of cents (USD). This class parses and formats amounts with string logic only:
 * no float, double or BigDecimal arithmetic ever touches a stored amount.
 */
public final class Money {

  public static final String CURRENCY = "USD";
  /** Largest single amount the platform accepts: $10,000.00. */
  public static final long MAX_AMOUNT_MINOR = 1_000_000L;

  private static final Pattern AMOUNT = Pattern.compile("^(\\d{1,7})(?:\\.(\\d{1,2}))?$");

  private Money() {}

  /**
   * Parses "25", "25.5" or "25.50" into cents (2500, 2550, 2550). Rejects signs, more than 2 decimals, separators,
   * zero and amounts above {@link #MAX_AMOUNT_MINOR}.
   */
  public static long parseToMinor(String input) {
    if (input == null) {
      throw new IllegalArgumentException("Amount is required");
    }
    var matcher = AMOUNT.matcher(input.strip());
    if (!matcher.matches()) {
      throw new IllegalArgumentException("Enter an amount like 25 or 25.50");
    }
    long whole = Long.parseLong(matcher.group(1));
    String fraction = matcher.group(2) == null ? "0" : matcher.group(2);
    long cents = Long.parseLong(fraction.length() == 1 ? fraction + "0" : fraction);
    long minor = Math.addExact(Math.multiplyExact(whole, 100L), cents);
    requireValidAmount(minor);
    return minor;
  }

  public static void requireValidAmount(long minor) {
    if (minor <= 0) {
      throw new IllegalArgumentException("Amount must be greater than 0");
    }
    if (minor > MAX_AMOUNT_MINOR) {
      throw new IllegalArgumentException("Amount must not exceed $10,000.00");
    }
  }

  /** 2550 → "25.50", -2550 → "-25.50". */
  public static String format(long minor) {
    String sign = minor < 0 ? "-" : "";
    long abs = Math.abs(minor);
    return sign + (abs / 100) + "." + String.format("%02d", abs % 100);
  }

  /** 2550 → "$25.50". */
  public static String formatUsd(long minor) {
    String plain = format(minor);
    return plain.startsWith("-") ? "-$" + plain.substring(1) : "$" + plain;
  }
}
