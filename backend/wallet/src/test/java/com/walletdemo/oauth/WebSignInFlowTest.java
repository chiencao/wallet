// nexxo-fp: ebbf30f2
package com.walletdemo.oauth;

import static com.walletdemo.auth.AuthTestSupport.access;
import static com.walletdemo.auth.AuthTestSupport.cookieValue;
import static com.walletdemo.auth.AuthTestSupport.fromIp;
import static com.walletdemo.auth.AuthTestSupport.json;
import static com.walletdemo.auth.AuthTestSupport.randomIp;
import static com.walletdemo.auth.AuthTestSupport.setCookieHeader;
import static com.walletdemo.auth.AuthTestSupport.sso;
import static com.walletdemo.auth.AuthTestSupport.startSignIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.walletdemo.auth.SsoSessions;
import com.walletdemo.shared.config.AppProperties;
import com.walletdemo.shared.security.AuthCookies;
import com.walletdemo.support.IntegrationTest;
import jakarta.servlet.http.Cookie;
import java.net.URI;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * The wallet web app's sign-in: authorization code + PKCE, run by the wallet backend (BFF), sign-in session at the
 * authorization server (docs/design.md §3).
 */
@IntegrationTest
class WebSignInFlowTest {

  private static final String WEB_REDIRECT = "/auth/callback";

  @Autowired MockMvc mvc;
  @Autowired AppProperties props;
  @Autowired JdbcClient jdbc;

  @Test
  void startSendsTheBrowserToAuthorizeWithPkceAndAStateItKeepsInAnHttpOnlyCookie() throws Exception {
    var start = mvc.perform(get("/auth/login").param("returnTo", "/wallet/send")).andReturn().getResponse();
    assertThat(start.getStatus()).isEqualTo(302);
    var query = UriComponentsBuilder.fromUriString(start.getRedirectedUrl()).build().getQueryParams();
    assertThat(start.getRedirectedUrl()).startsWith("/oauth2/authorize?");
    assertThat(query.getFirst("client_id")).isEqualTo("wallet-web");
    assertThat(query.getFirst("code_challenge_method")).isEqualTo("S256");
    assertThat(Pkce.isValidChallenge(query.getFirst("code_challenge"))).isTrue();
    String tx = setCookieHeader(start, "wallet_login");
    assertThat(tx).contains("HttpOnly", "SameSite=Lax", "Path=/auth/callback");
    // The cookie holds state + verifier; the URL carries the state and only the verifier's hash.
    String[] parts = cookieValue(start, "wallet_login").split("\\.");
    assertThat(query.getFirst("state")).isEqualTo(parts[0]);
    assertThat(query.getFirst("code_challenge")).isEqualTo(Pkce.challenge(parts[1]));
  }

  @Test
  void fullSignInEndsOnTheRequestedPageWithSessionCookies() throws Exception {
    var start = mvc.perform(get("/auth/login").param("returnTo", "/wallet/send")).andReturn().getResponse();
    Cookie tx = new Cookie("wallet_login", cookieValue(start, "wallet_login"));
    String location = mvc.perform(get(URI.create(start.getRedirectedUrl()))).andReturn().getResponse().getRedirectedUrl();
    String requestId = location.substring(location.indexOf("req=") + 4);

    var page = signIn(requestId, "alice@demo.local");
    assertThat(setCookieHeader(page, SsoSessions.COOKIE)).contains("HttpOnly", "SameSite=Lax");
    String redirectUrl = JsonPath.read(page.getContentAsString(), "$.redirectUrl");
    var callbackParams = UriComponentsBuilder.fromUriString(redirectUrl).build().getQueryParams();
    assertThat(redirectUrl).startsWith(props.baseUrl() + WEB_REDIRECT + "?code=");
    assertThat(callbackParams.getFirst("iss")).isEqualTo(java.net.URLEncoder.encode(props.baseUrl(),
        java.nio.charset.StandardCharsets.UTF_8));

    var callback = mvc.perform(get(URI.create(redirectUrl)).cookie(tx)).andReturn().getResponse();
    assertThat(callback.getRedirectedUrl()).isEqualTo("/wallet/send");
    assertThat(setCookieHeader(callback, "wallet_login")).contains("Max-Age=0");
    mvc.perform(get("/api/me").cookie(access(callback))).andExpect(jsonPath("$.email").value("alice@demo.local"));

    // The code works once: a replay (browser back button, or a thief) does not sign in again.
    var replay = mvc.perform(get(URI.create(redirectUrl)).cookie(tx)).andReturn().getResponse();
    assertThat(replay.getRedirectedUrl()).isEqualTo("/wallet/signin?error=login_failed");
    assertThat(setCookieHeader(replay, AuthCookies.ACCESS)).isNull();
  }

  @Test
  void withASignInSessionTheNextSignInSkipsThePassword() throws Exception {
    Cookie sso = sso(signIn(startSignIn(mvc).requestId(), "bob@demo.local"));
    var start = mvc.perform(get("/auth/login")).andReturn().getResponse();
    var authorize = mvc.perform(get(URI.create(start.getRedirectedUrl())).cookie(sso)).andReturn().getResponse();
    assertThat(authorize.getRedirectedUrl()).startsWith(props.baseUrl() + WEB_REDIRECT + "?code=");
  }

  @Test
  void callbackWithoutTheBrowsersStateDoesNotSignIn() throws Exception {
    // Login CSRF: an attacker sends the victim to the callback with the attacker's own code.
    var flow = startSignIn(mvc);
    String redirectUrl = JsonPath.read(signIn(flow.requestId(), "alice@demo.local").getContentAsString(),
        "$.redirectUrl");
    var noCookie = mvc.perform(get(URI.create(redirectUrl))).andReturn().getResponse();
    assertThat(noCookie.getRedirectedUrl()).isEqualTo("/wallet/signin?error=login_expired");
    assertThat(setCookieHeader(noCookie, AuthCookies.ACCESS)).isNull();

    var otherBrowser = startSignIn(mvc); // a different state in its cookie
    var wrongState = mvc.perform(get(URI.create(redirectUrl)).cookie(otherBrowser.tx())).andReturn().getResponse();
    assertThat(wrongState.getRedirectedUrl()).isEqualTo("/wallet/signin?error=login_expired");
  }

  @Test
  void callbackChecksTheIssuerAndDoesNotTrustATamperedCookieTarget() throws Exception {
    // A callback whose iss is not this wallet (RFC 9207 mix-up defence) is refused.
    var flow = startSignIn(mvc);
    String redirectUrl = JsonPath.read(signIn(flow.requestId(), "alice@demo.local").getContentAsString(),
        "$.redirectUrl");
    String otherIssuer = redirectUrl.replaceAll("iss=[^&]*", "iss=https%3A%2F%2Fevil.example");
    var mixUp = mvc.perform(get(URI.create(otherIssuer)).cookie(flow.tx())).andReturn().getResponse();
    assertThat(mixUp.getRedirectedUrl()).isEqualTo("/wallet/signin?error=login_failed");
    assertThat(setCookieHeader(mixUp, AuthCookies.ACCESS)).isNull();

    // A cookie someone planted with an outside target: the sign-in works, the redirect stays in the app.
    var flow2 = startSignIn(mvc);
    String[] parts = flow2.tx().getValue().split("\\.");
    String evil = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString("https://evil.example/".getBytes());
    Cookie planted = new Cookie("wallet_login", parts[0] + "." + parts[1] + "." + evil);
    String redirect2 = JsonPath.read(signIn(flow2.requestId(), "alice@demo.local").getContentAsString(),
        "$.redirectUrl");
    var callback = mvc.perform(get(URI.create(redirect2)).cookie(planted)).andReturn().getResponse();
    assertThat(callback.getRedirectedUrl()).isEqualTo("/wallet/");
  }

  @Test
  void returnToIsLimitedToTheWalletsOwnPages() throws Exception {
    for (String target : new String[] {"https://evil.example/", "//evil.example/wallet/", "/admin"}) {
      var start = mvc.perform(get("/auth/login").param("returnTo", target)).andReturn().getResponse();
      String[] parts = cookieValue(start, "wallet_login").split("\\.");
      String decoded = new String(java.util.Base64.getUrlDecoder().decode(parts[2]));
      assertThat(decoded).as(target).isEqualTo("/wallet/");
    }
  }

  @Test
  void webAppCodesCannotBeRedeemedAtTheTokenEndpoint() throws Exception {
    // wallet-web has no secret: only the wallet backend redeems its codes, in-process.
    mvc.perform(post("/oauth2/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .param("grant_type", "authorization_code").param("code", "x").param("client_id", "wallet-web"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error").value("invalid_client"));
  }

  @Test
  void authorizeChecksClientRedirectUriAndPkce() throws Exception {
    String redirect = props.baseUrl() + WEB_REDIRECT;
    String challenge = Pkce.challenge("a".repeat(43));
    // Unknown client or foreign redirect URI: shown to the user, never redirected.
    mvc.perform(get("/oauth2/authorize").param("client_id", "nobody").param("response_type", "code"))
        .andExpect(status().isBadRequest());
    mvc.perform(get("/oauth2/authorize").param("client_id", "wallet-web").param("response_type", "code")
            .param("redirect_uri", "https://evil.example/cb").param("state", "s")
            .param("code_challenge", challenge).param("code_challenge_method", "S256"))
        .andExpect(status().isBadRequest());
    // No PKCE: back to the (registered) client with an error and the state.
    var noPkce = mvc.perform(get("/oauth2/authorize").param("client_id", "wallet-web").param("response_type", "code")
        .param("redirect_uri", redirect).param("state", "s1")).andReturn().getResponse();
    assertThat(noPkce.getRedirectedUrl()).startsWith(redirect + "?error=invalid_request").contains("state=s1");
    var plain = mvc.perform(get("/oauth2/authorize").param("client_id", "wallet-web").param("response_type", "code")
        .param("redirect_uri", redirect).param("state", "s2").param("code_challenge", challenge)
        .param("code_challenge_method", "plain")).andReturn().getResponse();
    assertThat(plain.getRedirectedUrl()).startsWith(redirect + "?error=invalid_request");
    // A merchant must push its request (PAR); the front channel is refused.
    mvc.perform(get("/oauth2/authorize").param("client_id", "gadgethub").param("response_type", "code")
            .param("redirect_uri", props.seedMerchant().returnUrlPrefix() + "return").param("state", "s")
            .param("code_challenge", challenge).param("code_challenge_method", "S256"))
        .andExpect(status().isBadRequest());
  }

  @Test
  void signInNeedsAnOpenAuthorizationRequest() throws Exception {
    mvc.perform(post("/oauth2/login").with(csrf()).with(fromIp(randomIp())).contentType(MediaType.APPLICATION_JSON)
            .content(json("requestId", java.util.UUID.randomUUID().toString(), "email", "alice@demo.local",
                "password", props.demo().password())))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.type").value("/problems/authorization-request-closed"));
    var flow = startSignIn(mvc);
    jdbc.sql("UPDATE wallet.oauth_requests SET expires_at = now() - interval '1 second' WHERE id = :id::uuid")
        .param("id", flow.requestId()).update();
    mvc.perform(post("/oauth2/login").with(csrf()).with(fromIp(randomIp())).contentType(MediaType.APPLICATION_JSON)
            .content(json("requestId", flow.requestId(), "email", "alice@demo.local", "password",
                props.demo().password())))
        .andExpect(status().isBadRequest());
  }

  @Test
  void signInPageCallsNeedCsrf() throws Exception {
    mvc.perform(post("/oauth2/login").contentType(MediaType.APPLICATION_JSON).content("{}"))
        .andExpect(status().isForbidden());
  }

  @Test
  void logoutEndsTheSignInSessionToo() throws Exception {
    var flow = startSignIn(mvc);
    var page = signIn(flow.requestId(), "alice@demo.local");
    Cookie sso = sso(page);
    var session = com.walletdemo.auth.AuthTestSupport.finish(mvc, flow, page);

    var logout = mvc.perform(post("/api/auth/logout").with(csrf()).cookie(access(session), sso))
        .andReturn().getResponse();
    assertThat(setCookieHeader(logout, SsoSessions.COOKIE)).contains("Max-Age=0");
    // The old sign-in session no longer skips the password.
    var start = mvc.perform(get("/auth/login")).andReturn().getResponse();
    var authorize = mvc.perform(get(URI.create(start.getRedirectedUrl())).cookie(sso)).andReturn().getResponse();
    assertThat(authorize.getRedirectedUrl()).startsWith("/wallet/signin?req=");
  }

  @Test
  void signInPageGetsTheDemoPasswordFromThePublicConfig() throws Exception {
    mvc.perform(get("/api/config"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.bankUrl").value(props.bank().publicUrl()))
        .andExpect(jsonPath("$.demoPassword").value(props.demo().password()));
  }

  @Test
  void metadataDescribesTheServer() throws Exception {
    mvc.perform(get("/.well-known/oauth-authorization-server"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.issuer").value(props.baseUrl()))
        .andExpect(jsonPath("$.code_challenge_methods_supported[0]").value("S256"))
        .andExpect(jsonPath("$.pushed_authorization_request_endpoint").value(props.baseUrl() + "/oauth2/par"));
  }

  private MockHttpServletResponse signIn(String requestId, String email) throws Exception {
    var page = mvc.perform(post("/oauth2/login").with(csrf()).with(fromIp(randomIp()))
            .contentType(MediaType.APPLICATION_JSON)
            .content(json("requestId", requestId, "email", email, "password", props.demo().password())))
        .andReturn().getResponse();
    assertThat(page.getStatus()).as(page.getContentAsString()).isEqualTo(200);
    return page;
  }
}
