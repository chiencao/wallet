// nexxo-fp: 64154dbe
package com.walletdemo.shared.crypto;

import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/**
 * EC P-256 keys from configuration. Keys are configured as base64 DER (PKCS#8 private, X.509 public), one line each,
 * so they fit in env vars. docker/gen-secrets.sh generates them.
 */
public final class Keys {

  private Keys() {}

  public static ECPrivateKey ecPrivateKey(String base64Der, String name) {
    try {
      byte[] der = Base64.getDecoder().decode(require(base64Der, name).strip());
      return (ECPrivateKey) KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(der));
    } catch (IllegalStateException e) {
      throw e;
    } catch (Exception e) {
      throw new IllegalStateException("Invalid EC private key in " + name, e);
    }
  }

  public static ECPublicKey ecPublicKey(String base64Der, String name) {
    try {
      byte[] der = Base64.getDecoder().decode(require(base64Der, name).strip());
      return (ECPublicKey) KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(der));
    } catch (IllegalStateException e) {
      throw e;
    } catch (Exception e) {
      throw new IllegalStateException("Invalid EC public key in " + name, e);
    }
  }

  /** New P-256 key pair (tests and tooling only). */
  public static KeyPair generateEcKeyPair() {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
      generator.initialize(new ECGenParameterSpec("secp256r1"));
      return generator.generateKeyPair();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  public static String toBase64(java.security.Key key) {
    return Base64.getEncoder().encodeToString(key.getEncoded());
  }

  private static String require(String value, String name) {
    if (value == null || value.isBlank()) {
      throw new IllegalStateException("Missing configuration " + name
          + " (run via docker compose, or set it as an env var: see docs/design.md §2)");
    }
    return value;
  }
}
