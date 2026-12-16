// nexxo-fp: ea67db75
package com.walletdemo.shared.security;

import com.walletdemo.shared.config.AppProperties;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Component;

/** Issues wallet access tokens: JWT, ES256, 15 minutes, claims iss/sub/roles/jti/iat/exp (+ email, name). */
@Component
public class AccessTokens {

  public record Issued(String token, String jti, Instant expiresAt) {}

  private final JwtEncoder encoder;
  private final AppProperties props;
  private final Clock clock;

  public AccessTokens(JwtEncoder walletJwtEncoder, AppProperties props, Clock clock) {
    this.encoder = walletJwtEncoder;
    this.props = props;
    this.clock = clock;
  }

  public Issued issue(UUID userId, String email, String displayName, String role) {
    Instant now = clock.instant();
    Instant exp = now.plus(props.security().jwt().accessTtl());
    String jti = UUID.randomUUID().toString();
    JwtClaimsSet claims = JwtClaimsSet.builder()
        .issuer(props.security().jwt().issuer())
        .subject(userId.toString())
        .id(jti)
        .issuedAt(now)
        .expiresAt(exp)
        .claim("roles", List.of(role))
        .claim("email", email)
        .claim("name", displayName)
        .build();
    JwsHeader header = JwsHeader.with(SignatureAlgorithm.ES256).build();
    String token = encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    return new Issued(token, jti, exp);
  }
}
