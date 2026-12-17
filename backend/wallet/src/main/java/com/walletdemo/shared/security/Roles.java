// nexxo-fp: e977a405
package com.walletdemo.shared.security;

/** Roles. Wallet users carry USER or ADMIN in the JWT {@code roles} claim; machines get MERCHANT / SCHEDULER. */
public final class Roles {

  public static final String USER = "USER";
  public static final String ADMIN = "ADMIN";
  public static final String MERCHANT = "MERCHANT";
  public static final String SCHEDULER = "SCHEDULER";

  private Roles() {}
}
