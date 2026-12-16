// nexxo-fp: 9659719b
package com.walletdemo.shared.security;

import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Public verification key of the wallet's access tokens. */
@RestController
public class JwksController {

  private final ECKey key;

  public JwksController(ECKey walletSigningKey) {
    this.key = walletSigningKey;
  }

  @GetMapping("/.well-known/jwks.json")
  public Map<String, Object> jwks() {
    return new JWKSet(key.toPublicJWK()).toJSONObject();
  }
}
