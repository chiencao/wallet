// nexxo-fp: ab15ac39
package com.walletdemo.oauth;

import static com.walletdemo.TestcontainersConfiguration.shopBasicAuth;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.walletdemo.auth.SsoSessions;
import com.walletdemo.shared.config.AppProperties;
import com.walletdemo.shared.crypto.Hashing;
import com.walletdemo.support.IntegrationTest;
import com.walletdemo.support.TestData;
import com.walletdemo.support.TestData.TestUser;
import jakarta.servlet.http.Cookie;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * "Pay with Wallet" (use cases 7 and 8, docs/design.md §3, §6): the shop pushes the payment (PAR), the customer
 * approves it at the wallet, the shop redeems the code with its PKCE verifier and charges with the token. The test
 * plays the shop's server and the customer's browser.
 */
@IntegrationTest
class PaymentAuthorizationTest {

  private static final long AMOUNT = 2_599;

  @Autowired MockMvc mvc;
  @Autowired TestData data;
  @Autowired JdbcClient jdbc;
  @Autowired AppProperties props;
  @Autowired SsoSessions ssoSessions;

  private String redirectUri;
  private TestUser customer;
  private Cookie sso;

  @BeforeEach
  void setUp() {
    redirectUri = props.seedMerchant().returnUrlPrefix() + "return";
    customer = data.user();
    data.fund(customer, 10_000);
    sso = new Cookie(SsoSessions.COOKIE, ssoSessions.start(customer.id())); // already signed in at the wallet
  }

  /** The shop's side of one checkout. */
  record Checkout(String state, String verifier, String requestId) {}

  @Test
  void approvedPaymentIsChargedOnceAndOnlyForTheApprovedAmount() throws Exception {
    long sellerBefore = sellerBalance();
    Checkout checkout = push(AMOUNT, "GH-HAPPY-" + suffix());

    // Browser at /oauth2/authorize with the request_uri: signed in already → consent page.
    var authorize = mvc.perform(get("/oauth2/authorize").param("client_id", "gadgethub")
        .param("request_uri", AuthorizationService.REQUEST_URI_PREFIX + checkout.requestId()).cookie(sso))
        .andReturn().getResponse();
    assertThat(authorize.getRedirectedUrl()).isEqualTo("/wallet/consent?req=" + checkout.requestId());

    mvc.perform(get("/oauth2/requests/" + checkout.requestId()).cookie(sso))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.clientName").value("Gadget Hub"))
        .andExpect(jsonPath("$.payment.amountMinor").value(AMOUNT))
        .andExpect(jsonPath("$.balanceMinor").value(10_000))
        .andExpect(jsonPath("$.signedInEmail").value(customer.email()));
    assertThat(data.balance(customer)).isEqualTo(10_000); // nothing moves on the consent page

    String code = approve(checkout);
    var token = token(code, checkout.verifier()).andExpect(status().isOk())
        .andExpect(jsonPath("$.token_type").value("Bearer"))
        .andExpect(jsonPath("$.authorization_details[0].amount_minor").value(AMOUNT))
        .andReturn().getResponse();
    assertThat(token.getHeader("Cache-Control")).contains("no-store");
    String accessToken = JsonPath.read(token.getContentAsString(), "$.access_token");
    String paymentId = JsonPath.read(token.getContentAsString(), "$.authorization_details[0].payment_id");

    charge(accessToken).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUCCEEDED"))
        .andExpect(jsonPath("$.amountMinor").value(AMOUNT));
    charge(accessToken).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUCCEEDED")); // replay
    assertThat(data.balance(customer)).isEqualTo(10_000 - AMOUNT);
    assertThat(sellerBalance()).isEqualTo(sellerBefore + AMOUNT);

    mvc.perform(get("/api/merchant/v1/payment-intents/" + paymentId).header("Authorization", shopBasicAuth()))
        .andExpect(jsonPath("$.status").value("SUCCEEDED"));
  }

  @Test
  void codeNeedsTheRightVerifierAndRedirectUri() throws Exception {
    Checkout checkout = push(AMOUNT, "GH-PKCE-" + suffix());
    String code = approve(checkout);
    token(code, Hashing.randomToken(32)).andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error").value("invalid_grant"));
    mvc.perform(tokenRequest(code, checkout.verifier()).param("redirect_uri", "https://evil.example/return"))
        .andExpect(status().isBadRequest());
    token(code, checkout.verifier()).andExpect(status().isOk()); // the real shop still gets its token
  }

  @Test
  void aReplayedCodeIsRefusedAndRevokesTheTokenItGave() throws Exception {
    Checkout checkout = push(AMOUNT, "GH-REPLAY-" + suffix());
    String code = approve(checkout);
    String accessToken = JsonPath.read(token(code, checkout.verifier()).andReturn().getResponse()
        .getContentAsString(), "$.access_token");

    token(code, checkout.verifier()).andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error").value("invalid_grant"));
    charge(accessToken).andExpect(status().isUnauthorized());
    assertThat(data.balance(customer)).isEqualTo(10_000);
  }

  @Test
  void expiredCodeIsRefused() throws Exception {
    Checkout checkout = push(AMOUNT, "GH-EXP-" + suffix());
    String code = approve(checkout);
    jdbc.sql("UPDATE wallet.oauth_requests SET code_expires_at = now() - interval '1 second' WHERE id = :id::uuid")
        .param("id", checkout.requestId()).update();
    token(code, checkout.verifier()).andExpect(status().isBadRequest());
  }

  @Test
  void clientMustAuthenticate() throws Exception {
    mvc.perform(post("/oauth2/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .header("Authorization", "Basic Z2FkZ2V0aHViOndyb25n").param("grant_type", "authorization_code")
            .param("code", "x"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error").value("invalid_client"));
    mvc.perform(post("/oauth2/par").contentType(MediaType.APPLICATION_FORM_URLENCODED).param("client_id", "gadgethub"))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void pushedRequestIsValidatedAndIdempotent() throws Exception {
    String state = Hashing.randomToken(16);
    String challenge = Pkce.challenge(Hashing.randomToken(32));
    UUID key = UUID.randomUUID();
    String orderRef = "GH-IDEM-" + suffix();
    var first = mvc.perform(par(key, state, challenge, AMOUNT, orderRef)).andExpect(status().isCreated())
        .andReturn().getResponse().getContentAsString();
    var again = mvc.perform(par(key, state, challenge, AMOUNT, orderRef)).andExpect(status().isCreated())
        .andReturn().getResponse().getContentAsString();
    assertThat((String) JsonPath.read(again, "$.request_uri")).isEqualTo(JsonPath.read(first, "$.request_uri"));
    assertThat((String) JsonPath.read(first, "$.payment_id")).isNotBlank();
    // Same key, other amount, state or PKCE challenge: refused with an OAuth error, not a silently stale request.
    mvc.perform(par(key, state, challenge, AMOUNT + 1, orderRef)).andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error").value("invalid_request"));
    mvc.perform(par(key, "other-state", challenge, AMOUNT, orderRef)).andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error").value("invalid_request"));
    mvc.perform(par(key, state, Pkce.challenge(Hashing.randomToken(32)), AMOUNT, orderRef))
        .andExpect(status().isBadRequest());
    // Bad payment details are OAuth errors too.
    mvc.perform(par(UUID.randomUUID(), state, challenge, AMOUNT, orderRef, "authorization_details",
        "[{\"type\":\"payment\",\"amount_minor\":100,\"currency\":\"EUR\",\"order_ref\":\"X\"}]"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error").value("invalid_authorization_details"));
    // A client_id in the body that is not the authenticated client.
    mvc.perform(par(UUID.randomUUID(), state, challenge, AMOUNT, orderRef, "client_id", "someone-else"))
        .andExpect(status().isUnauthorized());

    mvc.perform(par(UUID.randomUUID(), state, challenge, AMOUNT, orderRef, "redirect_uri",
        "https://evil.example/return")).andExpect(status().isBadRequest());
    mvc.perform(par(UUID.randomUUID(), state, challenge, AMOUNT, orderRef, "code_challenge_method", "plain"))
        .andExpect(status().isBadRequest());
    mvc.perform(par(UUID.randomUUID(), state, "short", AMOUNT, orderRef)).andExpect(status().isBadRequest());
    mvc.perform(par(UUID.randomUUID(), state, challenge, AMOUNT, orderRef, "authorization_details",
        "[{\"type\":\"payment\",\"amount_minor\":10.5,\"currency\":\"USD\",\"order_ref\":\"X\"}]"))
        .andExpect(status().isBadRequest());
  }

  @Test
  void approvalNeedsEnoughMoneyAndLeavesTheRequestOpen() throws Exception {
    TestUser poor = data.user();
    Cookie poorSso = new Cookie(SsoSessions.COOKIE, ssoSessions.start(poor.id()));
    Checkout checkout = push(AMOUNT, "GH-POOR-" + suffix());
    mvc.perform(post("/oauth2/requests/" + checkout.requestId() + "/approve").with(csrf()).cookie(poorSso))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.type").value("/problems/insufficient-funds"));
    // After a top-up the same request can still be approved.
    data.fund(poor, AMOUNT);
    mvc.perform(post("/oauth2/requests/" + checkout.requestId() + "/approve").with(csrf()).cookie(poorSso))
        .andExpect(status().isOk());
  }

  @Test
  void declineSendsTheCustomerBackWithAccessDenied() throws Exception {
    Checkout checkout = push(AMOUNT, "GH-DENY-" + suffix());
    var deny = mvc.perform(post("/oauth2/requests/" + checkout.requestId() + "/deny").with(csrf()).cookie(sso))
        .andExpect(status().isOk()).andReturn().getResponse();
    String redirect = JsonPath.read(deny.getContentAsString(), "$.redirectUrl");
    assertThat(redirect).startsWith(redirectUri + "?error=access_denied").contains("state=" + checkout.state());
    // Answered: it cannot be approved any more.
    mvc.perform(post("/oauth2/requests/" + checkout.requestId() + "/approve").with(csrf()).cookie(sso))
        .andExpect(status().isBadRequest());
  }

  @Test
  void consentPagesNeedTheSignInSessionAndCsrf() throws Exception {
    Checkout checkout = push(AMOUNT, "GH-AUTH-" + suffix());
    mvc.perform(get("/oauth2/requests/" + checkout.requestId())).andExpect(status().isUnauthorized());
    mvc.perform(post("/oauth2/requests/" + checkout.requestId() + "/approve").cookie(sso))
        .andExpect(status().isForbidden()); // no CSRF token
    // Without a session the authorize step sends the browser to sign in first.
    var authorize = mvc.perform(get("/oauth2/authorize").param("client_id", "gadgethub")
        .param("request_uri", AuthorizationService.REQUEST_URI_PREFIX + checkout.requestId()))
        .andReturn().getResponse();
    assertThat(authorize.getRedirectedUrl()).isEqualTo("/wallet/signin?req=" + checkout.requestId());
  }

  @Test
  void theSellerCannotPayItsOwnShop() throws Exception {
    Checkout checkout = push(AMOUNT, "GH-SELF-" + suffix());
    UUID seller = UUID.fromString("00000000-0000-0000-0000-000000000004");
    Cookie sellerSso = new Cookie(SsoSessions.COOKIE, ssoSessions.start(seller));
    mvc.perform(post("/oauth2/requests/" + checkout.requestId() + "/approve").with(csrf()).cookie(sellerSso))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.type").value("/problems/cannot-pay-own-merchant"));
  }

  @Test
  void aLostTokenDoesNotLoseTheApprovedPayment() throws Exception {
    // Review finding: the shop presented the code twice (two returns at once), so its token was revoked; or the
    // token response never arrived. The customer approved, so the shop recovers with its client credentials.
    Checkout checkout = push(AMOUNT, "GH-LOST-" + suffix());
    String code = approve(checkout);
    String first = token(code, checkout.verifier()).andReturn().getResponse().getContentAsString();
    String accessToken = JsonPath.read(first, "$.access_token");
    String paymentId = JsonPath.read(first, "$.authorization_details[0].payment_id");
    token(code, checkout.verifier()).andExpect(status().isBadRequest()); // replay revokes accessToken
    charge(accessToken).andExpect(status().isUnauthorized());

    mvc.perform(post("/api/merchant/v1/payment-intents/" + paymentId + "/charge")
            .header("Authorization", shopBasicAuth()))
        .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUCCEEDED"));
    mvc.perform(post("/api/merchant/v1/payment-intents/" + paymentId + "/charge")
            .header("Authorization", shopBasicAuth()))
        .andExpect(status().isOk()); // repeat: same payment, charged once
    assertThat(data.balance(customer)).isEqualTo(10_000 - AMOUNT);
  }

  @Test
  void theRecoveryChargeNeedsTheCustomersApprovalAndTheRightMerchant() throws Exception {
    Checkout open = push(AMOUNT, "GH-OPEN-" + suffix());
    String paymentId = paymentIdOf(open);
    mvc.perform(post("/api/merchant/v1/payment-intents/" + paymentId + "/charge")
            .header("Authorization", shopBasicAuth()))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.type").value("/problems/payment-not-approved"));
    approve(open);
    // Another merchant cannot charge (or even see) Gadget Hub's approved payment.
    mvc.perform(post("/api/merchant/v1/payment-intents/" + paymentId + "/charge")
            .header("Authorization", otherMerchantBasicAuth()))
        .andExpect(status().isNotFound());
    assertThat(data.balance(customer)).isEqualTo(10_000);
  }

  @Test
  void codesAndRequestsAreBoundToTheirClient() throws Exception {
    String other = otherMerchantBasicAuth(); // registers the second merchant
    Checkout checkout = push(AMOUNT, "GH-BIND-" + suffix());
    // Another merchant's browser link with Gadget Hub's request_uri.
    mvc.perform(get("/oauth2/authorize").param("client_id", OTHER_CLIENT)
            .param("request_uri", AuthorizationService.REQUEST_URI_PREFIX + checkout.requestId()).cookie(sso))
        .andExpect(status().isBadRequest());
    String code = approve(checkout);
    // Gadget Hub's code (and verifier) redeemed by another merchant.
    mvc.perform(post("/oauth2/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .header("Authorization", other).param("grant_type", "authorization_code")
            .param("code", code).param("code_verifier", checkout.verifier()).param("redirect_uri", redirectUri))
        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("invalid_grant"));
    // It did not burn the code for the rightful client.
    token(code, checkout.verifier()).andExpect(status().isOk());
  }

  @Test
  void approvingAPaymentNeedsARecentSignIn() throws Exception {
    Checkout checkout = push(AMOUNT, "GH-STEPUP-" + suffix());
    jdbc.sql("UPDATE wallet.sso_sessions SET created_at = now() - interval '16 minutes' WHERE token_hash = :h")
        .param("h", Hashing.sha256Hex(sso.getValue())).update();
    // Still signed in (the session lives 12 h), but the password is older than 15 minutes.
    var authorize = mvc.perform(get("/oauth2/authorize").param("client_id", "gadgethub")
        .param("request_uri", AuthorizationService.REQUEST_URI_PREFIX + checkout.requestId()).cookie(sso))
        .andReturn().getResponse();
    assertThat(authorize.getRedirectedUrl()).isEqualTo("/wallet/signin?req=" + checkout.requestId());
    mvc.perform(post("/oauth2/requests/" + checkout.requestId() + "/approve").with(csrf()).cookie(sso))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.type").value("/problems/reauthentication-required"));
  }

  @Test
  void theMerchantsLoginHintPrefillsTheSignInPage() throws Exception {
    String state = Hashing.randomToken(16);
    var pushed = mvc.perform(par(UUID.randomUUID(), state, Pkce.challenge(Hashing.randomToken(32)), AMOUNT,
            "GH-HINT-" + suffix(), "login_hint", " Bob@Demo.Local "))
        .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    String requestId = JsonPath.<String>read(pushed, "$.request_uri")
        .substring(AuthorizationService.REQUEST_URI_PREFIX.length());
    // Public (the sign-in page comes before sign-in), only a suggestion.
    mvc.perform(get("/oauth2/requests/" + requestId + "/login-hint"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.loginHint").value("bob@demo.local"));

    // Not an email: ignored, never an error.
    var noHint = mvc.perform(par(UUID.randomUUID(), state, Pkce.challenge(Hashing.randomToken(32)), AMOUNT,
            "GH-HINT2-" + suffix(), "login_hint", "<script>"))
        .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    String otherId = JsonPath.<String>read(noHint, "$.request_uri")
        .substring(AuthorizationService.REQUEST_URI_PREFIX.length());
    mvc.perform(get("/oauth2/requests/" + otherId + "/login-hint")).andExpect(jsonPath("$.loginHint").doesNotExist());
  }

  @Test
  void anExpiredTokenCannotCharge() throws Exception {
    Checkout checkout = push(AMOUNT, "GH-TOKEXP-" + suffix());
    String accessToken = JsonPath.read(token(approve(checkout), checkout.verifier()).andReturn().getResponse()
        .getContentAsString(), "$.access_token");
    jdbc.sql("UPDATE wallet.oauth_access_tokens SET expires_at = now() - interval '1 second' WHERE token_hash = :h")
        .param("h", Hashing.sha256Hex(accessToken)).update();
    charge(accessToken).andExpect(status().isUnauthorized());
    assertThat(data.balance(customer)).isEqualTo(10_000);
  }

  // ------------------------------------------------------------------ a second merchant (client binding)

  private static final String OTHER_CLIENT = "other-shop";
  private static final String OTHER_SECRET = "sk_other_" + UUID.randomUUID();

  private String otherMerchantBasicAuth() {
    jdbc.sql("""
            INSERT INTO wallet.merchants (id, name, seller_user_id, client_secret_hash, allowed_return_url_prefix,
              client_id, redirect_uri)
            VALUES (gen_random_uuid(), 'Other Shop', :seller, :hash, 'http://other.test/', :client,
              'http://other.test/return')
            ON CONFLICT (client_id) DO NOTHING""")
        .param("seller", data.user().id()).param("hash", Hashing.sha256Hex(OTHER_SECRET)).param("client", OTHER_CLIENT)
        .update();
    return "Basic " + java.util.Base64.getEncoder().encodeToString((OTHER_CLIENT + ":" + OTHER_SECRET).getBytes());
  }

  private String paymentIdOf(Checkout checkout) {
    return jdbc.sql("SELECT payment_intent_id FROM wallet.oauth_requests WHERE id = :id::uuid")
        .param("id", checkout.requestId()).query(UUID.class).single().toString();
  }

  // ------------------------------------------------------------------ the shop's calls

  private Checkout push(long amount, String orderRef) throws Exception {
    String state = Hashing.randomToken(16);
    String verifier = Hashing.randomToken(32);
    var response = mvc.perform(par(UUID.randomUUID(), state, Pkce.challenge(verifier), amount, orderRef))
        .andExpect(status().isCreated()).andReturn().getResponse();
    String requestUri = JsonPath.read(response.getContentAsString(), "$.request_uri");
    assertThat(requestUri).startsWith(AuthorizationService.REQUEST_URI_PREFIX);
    return new Checkout(state, verifier, requestUri.substring(AuthorizationService.REQUEST_URI_PREFIX.length()));
  }

  private MockHttpServletRequestBuilder par(UUID key, String state, String challenge, long amount, String orderRef,
      String... overrides) {
    var form = new java.util.LinkedHashMap<String, String>();
    form.put("response_type", "code");
    form.put("client_id", "gadgethub");
    form.put("redirect_uri", redirectUri);
    form.put("scope", "payment");
    form.put("state", state);
    form.put("code_challenge", challenge);
    form.put("code_challenge_method", "S256");
    form.put("authorization_details", "[{\"type\":\"payment\",\"amount_minor\":" + amount
        + ",\"currency\":\"USD\",\"order_ref\":\"" + orderRef + "\"}]");
    for (int i = 0; i < overrides.length; i += 2) {
      form.put(overrides[i], overrides[i + 1]);
    }
    var builder = post("/oauth2/par").contentType(MediaType.APPLICATION_FORM_URLENCODED)
        .header("Authorization", shopBasicAuth()).header("Idempotency-Key", key.toString());
    form.forEach(builder::param);
    return builder;
  }

  /** The customer approves; returns the code from the redirect back to the shop. */
  private String approve(Checkout checkout) throws Exception {
    MockHttpServletResponse response = mvc.perform(post("/oauth2/requests/" + checkout.requestId() + "/approve")
        .with(csrf()).cookie(sso)).andExpect(status().isOk()).andReturn().getResponse();
    String redirect = JsonPath.read(response.getContentAsString(), "$.redirectUrl");
    assertThat(redirect).startsWith(redirectUri + "?code=");
    var params = UriComponentsBuilder.fromUriString(redirect).build().getQueryParams();
    assertThat(params.getFirst("state")).isEqualTo(checkout.state());
    return params.getFirst("code");
  }

  private MockHttpServletRequestBuilder tokenRequest(String code, String verifier) {
    return post("/oauth2/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
        .header("Authorization", shopBasicAuth())
        .param("grant_type", "authorization_code").param("code", code).param("code_verifier", verifier);
  }

  private org.springframework.test.web.servlet.ResultActions token(String code, String verifier) throws Exception {
    return mvc.perform(tokenRequest(code, verifier).param("redirect_uri", redirectUri));
  }

  private org.springframework.test.web.servlet.ResultActions charge(String accessToken) throws Exception {
    return mvc.perform(post("/api/merchant/v1/charges").header("Authorization", "Bearer " + accessToken));
  }

  private long sellerBalance() {
    return jdbc.sql("SELECT balance_minor FROM wallet.accounts WHERE user_id = '00000000-0000-0000-0000-000000000004'"
        + " AND type = 'USER_WALLET'").query(Long.class).single();
  }

  private static String suffix() {
    return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
  }
}
