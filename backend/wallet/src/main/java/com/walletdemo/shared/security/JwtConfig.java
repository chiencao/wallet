// nexxo-fp: 83073243
package com.walletdemo.shared.security;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import com.walletdemo.shared.config.AppProperties;
import com.walletdemo.shared.crypto.Hashing;
import com.walletdemo.shared.crypto.Keys;
import java.security.interfaces.ECPublicKey;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

/** Wallet JWT keys (ES256). Public key also published at /.well-known/jwks.json. */
@Configuration
public class JwtConfig {

  @Bean
  ECKey walletSigningKey(AppProperties props) {
    var jwt = props.security().jwt();
    ECPublicKey publicKey = Keys.ecPublicKey(jwt.publicKey(), "app.security.jwt.public-key");
    return new ECKey.Builder(Curve.P_256, publicKey)
        .privateKey(Keys.ecPrivateKey(jwt.privateKey(), "app.security.jwt.private-key"))
        .keyID(Hashing.sha256Hex(publicKey.getEncoded()).substring(0, 16))
        .build();
  }

  @Bean
  JwtEncoder walletJwtEncoder(ECKey walletSigningKey) {
    return new NimbusJwtEncoder(new ImmutableJWKSet<SecurityContext>(new JWKSet(walletSigningKey)));
  }

  @Bean
  JwtDecoder walletJwtDecoder(ECKey walletSigningKey, AppProperties props, RevokedTokens revokedTokens)
 {
    var processor = new DefaultJWTProcessor<SecurityContext>();
    processor.setJWSKeySelector(new JWSVerificationKeySelector<>(JWSAlgorithm.ES256,
        new ImmutableJWKSet<>(new JWKSet(walletSigningKey.toPublicJWK()))));
    NimbusJwtDecoder decoder = new NimbusJwtDecoder(processor);
    decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
        JwtValidators.createDefaultWithIssuer(props.security().jwt().issuer()),
        jwt -> revokedTokens.isRevoked(jwt.getId())
            ? OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "Token has been revoked", null))
            : OAuth2TokenValidatorResult.success()));
    return decoder;
  }
}
