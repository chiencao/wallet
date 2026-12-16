// nexxo-fp: 373959cd
package com.walletdemo.bank;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The bank's machine API: OAuth 2.0 token endpoint (client credentials + private_key_jwt) and the pooled account
 * statement. Spring Security lets these paths through ({@code permitAll}, no CSRF): this class authenticates callers.
 */
@RestController
class BankApiController {

  static final String STATEMENTS_READ = "statements:read";

  private final ClientAssertionVerifier assertions;
  private final BankAccessTokens tokens;
  private final BankTransfers transfers;

  BankApiController(ClientAssertionVerifier assertions, BankAccessTokens tokens, BankTransfers transfers) {
    this.assertions = assertions;
    this.tokens = tokens;
    this.transfers = transfers;
  }

  @PostMapping(path = BankOAuthConfig.TOKEN_PATH, consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
  ResponseEntity<Map<String, Object>> token(
      @RequestParam(name = "grant_type", required = false) String grantType,
      @RequestParam(name = "scope", required = false) String scope,
      @RequestParam(name = "client_assertion_type", required = false) String assertionType,
      @RequestParam(name = "client_assertion", required = false) String assertion) {
    var client = assertions.verify(grantType, scope, assertionType, assertion);
    var issued = tokens.issue(client.clientId(), client.scopeString());
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("access_token", issued.token());
    body.put("token_type", "Bearer");
    body.put("expires_in", issued.expiresInSeconds());
    body.put("scope", client.scopeString());
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body); // RFC 6749 §5.1
  }

  @GetMapping("/bank/api/v1/accounts/{pooledAccount}/statement")
  ResponseEntity<Map<String, Object>> statement(@PathVariable String pooledAccount,
      @RequestParam(required = false) String date,
      @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
    String token = authorization != null && authorization.regionMatches(true, 0, "Bearer ", 0, 7)
        ? authorization.substring(7).trim() : null;
    tokens.verify(token, STATEMENTS_READ);

    if (!BankTransfers.POOLED_ACCOUNT.equals(pooledAccount)) {
      return ResponseEntity.status(HttpStatus.NOT_FOUND)
          .body(Map.of("error", "not_found", "error_description", "Unknown account"));
    }
    LocalDate day;
    try {
      day = LocalDate.parse(date == null ? "" : date);
    } catch (DateTimeParseException e) {
      return ResponseEntity.badRequest()
          .body(Map.of("error", "invalid_request", "error_description", "date must be YYYY-MM-DD"));
    }

    long opening = transfers.balanceBefore(day);
    List<Map<String, Object>> entries = transfers.incomingOn(day).stream().map(t -> {
      Map<String, Object> e = new LinkedHashMap<>();
      e.put("reference", t.reference());
      e.put("vaNumber", t.vaNumber());
      e.put("amountMinor", t.amountMinor());
      e.put("createdAt", t.createdAt().toString());
      return e;
    }).toList();
    long closing = opening;
    for (var e : entries) {
      closing = Math.addExact(closing, (long) e.get("amountMinor"));
    }
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("date", day.toString());
    body.put("openingMinor", opening);
    body.put("closingMinor", closing);
    body.put("entries", entries);
    return ResponseEntity.ok(body);
  }

  /** RFC 6749 §5.2 error body; for the API also RFC 6750 {@code WWW-Authenticate}. */
  @ExceptionHandler(OAuthException.class)
  ResponseEntity<Map<String, String>> oauthError(OAuthException e) {
    var response = ResponseEntity.status(e.status()).cacheControl(CacheControl.noStore());
    if ("invalid_token".equals(e.error())) {
      response.header(HttpHeaders.WWW_AUTHENTICATE, "Bearer error=\"invalid_token\"");
    } else if ("insufficient_scope".equals(e.error())) {
      response.header(HttpHeaders.WWW_AUTHENTICATE,
          "Bearer error=\"insufficient_scope\", scope=\"" + STATEMENTS_READ + "\"");
    }
    return response.body(Map.of("error", e.error(), "error_description", e.getMessage()));
  }
}
