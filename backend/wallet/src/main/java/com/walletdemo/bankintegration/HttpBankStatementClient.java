// nexxo-fp: d469ab30
package com.walletdemo.bankintegration;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.walletdemo.shared.config.AppProperties;
import com.walletdemo.shared.crypto.Keys;
import java.net.http.HttpClient;
import java.security.interfaces.ECPrivateKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;

/**
 * Wallet → bank API client (docs/design.md §3): OAuth 2.0 client credentials grant, authenticated with
 * {@code private_key_jwt} (RFC 7523). The wallet signs a 60-second client assertion with its own private key; the bank
 * checks it against the registered public key and returns a 5-minute access token, cached here until 30 s before it
 * expires. No shared secret crosses the network.
 */
@Component
public class HttpBankStatementClient implements BankStatementClient {

  static final String SCOPE = "statements:read";
  static final String ASSERTION_TYPE = "urn:ietf:params:oauth:client-assertion-type:jwt-bearer";
  static final Duration ASSERTION_TTL = Duration.ofSeconds(60);
  static final Duration REFRESH_MARGIN = Duration.ofSeconds(30);

  private final RestClient http;
  private final Supplier<String> baseUrl;
  private final String clientId;
  private final String pooledAccount;
  private final ECPrivateKey clientKey;
  private final Clock clock;

  private record CachedToken(String value, Instant expiresAt) {}

  private CachedToken token;

  public HttpBankStatementClient(AppProperties props, Environment env, Clock clock,
      RestClient.Builder restClientBuilder) {
    var bank = props.bank();
    var requestFactory = new JdkClientHttpRequestFactory(
        HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
    // Long enough for a free-tier bank to wake up (Render holds the request while the service starts, ~1 min).
    requestFactory.setReadTimeout(Duration.ofSeconds(75));
    this.http = restClientBuilder.clone().requestFactory(requestFactory).build();
    // Resolved per call: lets tests point the URL at the random server port (${local.server.port}).
    this.baseUrl = () -> stripSlash(env.resolvePlaceholders(bank.baseUrl()));
    this.clientId = bank.clientId();
    this.pooledAccount = bank.pooledAccount();
    this.clientKey = Keys.ecPrivateKey(bank.clientPrivateKey(), "app.bank.client-private-key");
    this.clock = clock;
  }

  @Override
  public BankStatement fetchStatement(LocalDate businessDate) {
    try {
      StatementResponse s = http.get()
          .uri(baseUrl.get() + "/api/v1/accounts/{account}/statement?date={date}", pooledAccount, businessDate)
          .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken())
          .accept(MediaType.APPLICATION_JSON)
          .retrieve()
          .body(StatementResponse.class);
      if (s == null || s.entries() == null) {
        throw new IllegalStateException("empty statement response");
      }
      return new BankStatement(LocalDate.parse(s.date()), s.openingMinor(), s.closingMinor(), s.entries().stream()
          .map(e -> new Entry(e.reference(), e.vaNumber(), e.amountMinor(), Instant.parse(e.createdAt())))
          .toList());
    } catch (RuntimeException e) {
      clearToken(); // next call starts with a fresh token (it may have been the problem)
      throw new BankUnavailableException("Bank statement for " + businessDate + " is unavailable: " + e.getMessage(),
          e);
    }
  }

  private synchronized String accessToken() {
    Instant now = clock.instant();
    if (token != null && now.isBefore(token.expiresAt().minus(REFRESH_MARGIN))) {
      return token.value();
    }
    var form = new LinkedMultiValueMap<String, String>();
    form.add("grant_type", "client_credentials");
    form.add("scope", SCOPE);
    form.add("client_assertion_type", ASSERTION_TYPE);
    form.add("client_assertion", clientAssertion(now));
    TokenResponse response = http.post().uri(baseUrl.get() + "/oauth/token")
        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
        .body(form)
        .retrieve()
        .body(TokenResponse.class);
    if (response == null || response.access_token() == null) {
      throw new IllegalStateException("token endpoint returned no access_token");
    }
    token = new CachedToken(response.access_token(), now.plusSeconds(response.expires_in()));
    return token.value();
  }

  private synchronized void clearToken() {
    token = null;
  }

  /** RFC 7523 §3: iss = sub = client id, aud = token endpoint URL, short exp, unique jti. */
  String clientAssertion(Instant now) {
    JWTClaimsSet claims = new JWTClaimsSet.Builder()
        .issuer(clientId).subject(clientId).audience(baseUrl.get() + "/oauth/token")
        .issueTime(Date.from(now)).expirationTime(Date.from(now.plus(ASSERTION_TTL)))
        .jwtID(UUID.randomUUID().toString())
        .build();
    try {
      SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.ES256), claims);
      jwt.sign(new ECDSASigner(clientKey));
      return jwt.serialize();
    } catch (JOSEException e) {
      throw new IllegalStateException("Cannot sign client assertion", e);
    }
  }

  private static String stripSlash(String url) {
    return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
  }

  /** Field names as in RFC 6749 §5.1. */
  record TokenResponse(String access_token, String token_type, long expires_in, String scope) {}

  record StatementResponse(String date, long openingMinor, long closingMinor, List<StatementEntry> entries) {}

  record StatementEntry(String reference, String vaNumber, long amountMinor, String createdAt) {}
}
