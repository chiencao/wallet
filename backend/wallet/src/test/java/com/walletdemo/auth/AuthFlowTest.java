// nexxo-fp: 0ff90d7d
package com.walletdemo.auth;

import static com.walletdemo.auth.AuthTestSupport.STRONG_PASSWORD;
import static com.walletdemo.auth.AuthTestSupport.access;
import static com.walletdemo.auth.AuthTestSupport.fromIp;
import static com.walletdemo.auth.AuthTestSupport.json;
import static com.walletdemo.auth.AuthTestSupport.login;
import static com.walletdemo.auth.AuthTestSupport.randomIp;
import static com.walletdemo.auth.AuthTestSupport.refresh;
import static com.walletdemo.auth.AuthTestSupport.setCookieHeader;
import static com.walletdemo.auth.AuthTestSupport.signup;
import static com.walletdemo.auth.AuthTestSupport.startSignIn;
import static com.walletdemo.auth.AuthTestSupport.uniqueEmail;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.walletdemo.shared.config.AppProperties;
import com.walletdemo.shared.security.AuthCookies;
import jakarta.servlet.http.Cookie;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import com.walletdemo.support.IntegrationTest;

/** Use cases 1 and 2 (docs/design.md §9): sign-up, sign-in, lockout, rate limit, refresh rotation, logout. */
@IntegrationTest
class AuthFlowTest {

  @Autowired MockMvc mvc;
  @Autowired JdbcClient jdbc;
  @Autowired AppProperties props;

  // ------------------------------------------------------------------ sign-in with seeded users

  @ParameterizedTest
  @CsvSource({"alice@demo.local, USER", "ADMIN@demo.local, ADMIN"})
  void seededUsersCanSignInWithTheDemoPassword(String email, String role) throws Exception {
    var result = login(mvc, email, props.demo().password());
    assertThat(result.status()).isEqualTo(200);
    mvc.perform(get("/api/me").cookie(access(result.session())))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.email").value(email.toLowerCase()))
        .andExpect(jsonPath("$.role").value(role));
  }

  // ------------------------------------------------------------------ sign-up

  @Test
  void signupCreatesUserAndWalletAndSignsIn() throws Exception {
    String email = uniqueEmail();
    var attempt = signup(mvc, "  " + email.toUpperCase() + " ", STRONG_PASSWORD);
    assertThat(attempt.status()).isEqualTo(201);
    assertThat(attempt.page().getContentAsString()).contains("redirectUrl").doesNotContain("password", "token");

    mvc.perform(get("/api/me").cookie(access(attempt.session())))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.email").value(email))
        .andExpect(jsonPath("$.displayName").value("Test Person"))
        .andExpect(jsonPath("$.role").value("USER"));

    UUID userId = jdbc.sql("SELECT id FROM wallet.users WHERE email = :e").param("e", email)
        .query(UUID.class).single();
    String hash = jdbc.sql("SELECT password_hash FROM wallet.users WHERE id = :id").param("id", userId)
        .query(String.class).single();
    assertThat(hash).startsWith("$argon2id$").doesNotContain(STRONG_PASSWORD);
    assertThat(jdbc.sql("SELECT count(*) FROM wallet.accounts WHERE user_id = :id AND type = 'USER_WALLET'")
        .param("id", userId).query(Long.class).single()).isEqualTo(1);
    assertThat(auditCount(userId, "SIGNUP")).isEqualTo(1);
  }

  @ParameterizedTest(name = "[{index}] {3}")
  @CsvSource(delimiter = '|', value = {
      "not-an-email        | Test Person | plum-orbit-lantern-42 | email",
      "a@b                 | Test Person | plum-orbit-lantern-42 | email",
      "VALID               | ''          | plum-orbit-lantern-42 | displayName",
      "VALID               | Test Person | short-pw    | password",
      "VALID               | Test Person | password1234          | password",
      "VALID               | Test Person | Qwerty123456          | password"})
  void signupRejectsInvalidInput(String email, String name, String password, String field) throws Exception {
    String realEmail = "VALID".equals(email) ? uniqueEmail() : email;
    mvc.perform(post("/oauth2/signup").with(csrf()).with(fromIp(randomIp()))
            .contentType(MediaType.APPLICATION_JSON)
            .content(json("requestId", startSignIn(mvc).requestId(), "email", realEmail, "displayName", name,
                "password", password)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.type").value("/problems/validation"))
        .andExpect(jsonPath("$.errors[0].field").value(field));
  }

  @Test
  void signupRejectsTooLongPasswordAndName() throws Exception {
    mvc.perform(post("/oauth2/signup").with(csrf()).with(fromIp(randomIp()))
            .contentType(MediaType.APPLICATION_JSON)
            .content(json("requestId", startSignIn(mvc).requestId(), "email", uniqueEmail(), "displayName",
                "x".repeat(61), "password", "a".repeat(129))))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors.length()").value(2));
  }

  @Test
  void signupWithTakenEmailIsConflict() throws Exception {
    String email = uniqueEmail();
    assertThat(signup(mvc, email, STRONG_PASSWORD).status()).isEqualTo(201);
    var second = signup(mvc, email.toUpperCase(), STRONG_PASSWORD).page();
    assertThat(second.getStatus()).isEqualTo(409);
    assertThat(second.getContentAsString()).contains("/problems/email-taken");
    assertThat(setCookieHeader(second, SsoSessions.COOKIE)).isNull();
  }

  @Test
  void malformedBodyIsBadRequest() throws Exception {
    mvc.perform(post("/oauth2/login").with(csrf()).with(fromIp(randomIp()))
            .contentType(MediaType.APPLICATION_JSON).content("{not json"))
        .andExpect(status().isBadRequest());
  }

  // ------------------------------------------------------------------ sign-in failures

  @Test
  void wrongPasswordAndUnknownEmailGetTheSameGenericError() throws Exception {
    String email = uniqueEmail();
    signup(mvc, email, STRONG_PASSWORD);

    var wrongPassword = login(mvc, email, "not-my-password-at-all").page();
    String unknownEmail = uniqueEmail();
    var unknown = login(mvc, unknownEmail, "not-my-password-at-all").page();

    assertThat(wrongPassword.getStatus()).isEqualTo(401);
    assertThat(unknown.getStatus()).isEqualTo(401);
    assertThat(wrongPassword.getContentAsString()).isEqualTo(unknown.getContentAsString())
        .contains("Invalid email or password.");
    assertThat(setCookieHeader(wrongPassword, SsoSessions.COOKIE)).isNull();

    // Unknown email: audited without an actor; the password is never stored.
    assertThat(jdbc.sql("""
            SELECT count(*) FROM wallet.audit_events
            WHERE type = 'LOGIN_FAILED' AND actor_user_id IS NULL AND details->>'email' = :e""")
        .param("e", unknownEmail).query(Long.class).single()).isEqualTo(1);
    assertThat(jdbc.sql("SELECT count(*) FROM wallet.audit_events WHERE details::text LIKE '%not-my-password%'")
        .query(Long.class).single()).isZero();
  }

  @Test
  void fiveFailuresLockTheAccountForFifteenMinutes() throws Exception {
    String email = uniqueEmail();
    signup(mvc, email, STRONG_PASSWORD);
    UUID userId = userId(email);

    for (int i = 1; i <= 4; i++) {
      assertThat(login(mvc, email, "wrong-password-" + i).status()).isEqualTo(401);
    }
    var fifth = login(mvc, email, "wrong-password-5").page();
    assertThat(fifth.getStatus()).isEqualTo(423);
    assertThat(fifth.getContentAsString()).contains("/problems/account-locked", "15 minutes");
    assertThat(auditCount(userId, "LOGIN_LOCKED")).isEqualTo(1);

    // Even the right password is refused while locked.
    assertThat(login(mvc, email, STRONG_PASSWORD).status()).isEqualTo(423);
    Long minutes = jdbc.sql("""
            SELECT round(extract(epoch FROM locked_until - now()) / 60) FROM wallet.users WHERE id = :id""")
        .param("id", userId).query(Long.class).single();
    assertThat(minutes).isBetween(14L, 15L);

    // When the lock expires the right password works and the counter is reset.
    jdbc.sql("UPDATE wallet.users SET locked_until = now() - interval '1 second' WHERE id = :id")
        .param("id", userId).update();
    assertThat(login(mvc, email, STRONG_PASSWORD).status()).isEqualTo(200);
    assertThat(jdbc.sql("SELECT failed_login_count FROM wallet.users WHERE id = :id").param("id", userId)
        .query(Integer.class).single()).isZero();
  }

  @Test
  void successfulLoginResetsTheFailureCounter() throws Exception {
    String email = uniqueEmail();
    signup(mvc, email, STRONG_PASSWORD);
    for (int i = 0; i < 4; i++) {
      login(mvc, email, "wrong-password");
    }
    assertThat(login(mvc, email, STRONG_PASSWORD).status()).isEqualTo(200);
    for (int i = 0; i < 4; i++) {
      assertThat(login(mvc, email, "wrong-password").status()).isEqualTo(401);
    }
  }

  @Test
  void tooManyAttemptsFromOneIpAreRateLimited() throws Exception {
    String ip = randomIp();
    for (int i = 0; i < com.walletdemo.oauth.SignInController.ATTEMPTS_PER_MINUTE; i++) {
      assertThat(login(mvc, uniqueEmail(), "whatever-password", ip).status()).isEqualTo(401);
    }
    mvc.perform(post("/oauth2/login").with(csrf()).with(fromIp(ip))
            .contentType(MediaType.APPLICATION_JSON)
            .content(json("requestId", startSignIn(mvc).requestId(), "email", uniqueEmail(), "password", "x")))
        .andExpect(status().isTooManyRequests())
        .andExpect(header().exists("Retry-After"))
        .andExpect(jsonPath("$.type").value("/problems/rate-limited"));
    // Another IP is not affected.
    assertThat(login(mvc, uniqueEmail(), "whatever-password").status()).isEqualTo(401);
  }

  // ------------------------------------------------------------------ cookies

  @Test
  void tokenCookiesAreHttpOnlySameSiteStrictAndScoped() throws Exception {
    String email = uniqueEmail();
    signup(mvc, email, STRONG_PASSWORD);
    var attempt = login(mvc, email, STRONG_PASSWORD);
    assertThat(attempt.status()).isEqualTo(200);
    var response = attempt.session(); // the callback: 302 to the app, tokens only in Set-Cookie
    assertThat(response.getStatus()).isEqualTo(302);
    assertThat(response.getRedirectedUrl()).isEqualTo("/wallet/");
    assertThat(attempt.page().getContentAsString()).doesNotContain(access(response).getValue());

    String accessHeader = setCookieHeader(response, AuthCookies.ACCESS);
    String refreshHeader = setCookieHeader(response, AuthCookies.REFRESH);
    assertThat(accessHeader).contains("HttpOnly", "SameSite=Strict", "Path=/api;", "Max-Age=900");
    assertThat(refreshHeader).contains("HttpOnly", "SameSite=Strict", "Path=/api/auth", "Max-Age=604800");
    // 256-bit refresh token, stored only as its SHA-256 hash.
    String rawRefresh = refresh(response).getValue();
    assertThat(rawRefresh).hasSize(43);
    assertThat(jdbc.sql("SELECT count(*) FROM wallet.refresh_tokens WHERE token_hash = :h")
        .param("h", com.walletdemo.shared.crypto.Hashing.sha256Hex(rawRefresh)).query(Long.class).single())
        .isEqualTo(1);
  }

  // ------------------------------------------------------------------ refresh

  @Test
  void refreshRotatesAndReuseOfAnOldTokenRevokesTheFamily() throws Exception {
    String email = uniqueEmail();
    signup(mvc, email, STRONG_PASSWORD);
    var loginResponse = login(mvc, email, STRONG_PASSWORD).session();
    Cookie r1 = refresh(loginResponse);

    var first = refreshWith(r1);
    assertThat(first.getStatus()).isEqualTo(204);
    Cookie r2 = refresh(first);
    assertThat(r2.getValue()).isNotEqualTo(r1.getValue());
    mvc.perform(get("/api/me").cookie(access(first))).andExpect(status().isOk());

    var second = refreshWith(r2);
    assertThat(second.getStatus()).isEqualTo(204);
    Cookie r3 = refresh(second);

    // r1 was already rotated: a stolen copy is being replayed → whole family revoked.
    var reuse = refreshWith(r1);
    assertThat(reuse.getStatus()).isEqualTo(401);
    assertThat(setCookieHeader(reuse, AuthCookies.REFRESH)).contains("Max-Age=0");
    assertThat(refreshWith(r3).getStatus()).isEqualTo(401);
    assertThat(auditCount(userId(email), "TOKEN_REUSE_DETECTED")).isEqualTo(1);
  }

  @Test
  void expiredOrUnknownRefreshTokenIsRejected() throws Exception {
    String email = uniqueEmail();
    signup(mvc, email, STRONG_PASSWORD);
    Cookie r1 = refresh(login(mvc, email, STRONG_PASSWORD).session());
    jdbc.sql("UPDATE wallet.refresh_tokens SET expires_at = now() - interval '1 second' WHERE token_hash = :h")
        .param("h", com.walletdemo.shared.crypto.Hashing.sha256Hex(r1.getValue())).update();

    assertThat(refreshWith(r1).getStatus()).isEqualTo(401);
    assertThat(refreshWith(new Cookie(AuthCookies.REFRESH, "made-up")).getStatus()).isEqualTo(401);
    mvc.perform(post("/api/auth/refresh").with(csrf())).andExpect(status().isUnauthorized());
  }

  @Test
  void staleAccessCookieDoesNotBlockSignInOrRefresh() throws Exception {
    String email = uniqueEmail();
    signup(mvc, email, STRONG_PASSWORD);
    Cookie garbage = new Cookie(AuthCookies.ACCESS, "eyJhbGciOiJFUzI1NiJ9.eyJzdWIiOiJ4In0.bad");

    var flow = startSignIn(mvc, garbage);
    var page = mvc.perform(post("/oauth2/login").with(csrf()).with(fromIp(randomIp())).cookie(garbage)
            .contentType(MediaType.APPLICATION_JSON)
            .content(json("requestId", flow.requestId(), "email", email, "password", STRONG_PASSWORD)))
        .andReturn().getResponse();
    assertThat(page.getStatus()).isEqualTo(200);
    var loginResponse = AuthTestSupport.finish(mvc, flow, page, garbage);
    assertThat(access(loginResponse).getValue()).isNotBlank();

    mvc.perform(post("/api/auth/refresh").with(csrf()).cookie(garbage, refresh(loginResponse)))
        .andExpect(status().isNoContent());
  }

  // ------------------------------------------------------------------ logout

  @Test
  void logoutRevokesTheAccessTokenAndTheRefreshFamily() throws Exception {
    String email = uniqueEmail();
    signup(mvc, email, STRONG_PASSWORD);
    var loginResponse = login(mvc, email, STRONG_PASSWORD).session();
    Cookie a1 = access(loginResponse);
    Cookie r1 = refresh(loginResponse);
    // A second refresh token of the same family (after one rotation) must die too.
    var rotated = refreshWith(r1);
    Cookie a2 = access(rotated);
    Cookie r2 = refresh(rotated);

    var logout = mvc.perform(post("/api/auth/logout").with(csrf()).cookie(a2, r2)).andReturn().getResponse();
    assertThat(logout.getStatus()).isEqualTo(204);
    assertThat(setCookieHeader(logout, AuthCookies.ACCESS)).contains("Max-Age=0");
    assertThat(setCookieHeader(logout, AuthCookies.REFRESH)).contains("Max-Age=0");

    mvc.perform(get("/api/me").cookie(a2)).andExpect(status().isUnauthorized());
    assertThat(refreshWith(r2).getStatus()).isEqualTo(401);
    // The older access token was not used for logout; it stays valid until it expires (15 min, documented).
    mvc.perform(get("/api/me").cookie(a1)).andExpect(status().isOk());
    assertThat(auditCount(userId(email), "LOGOUT")).isEqualTo(1);
  }

  @Test
  void logoutWithNothingJustClearsCookies() throws Exception {
    var response = mvc.perform(post("/api/auth/logout").with(csrf())).andReturn().getResponse();
    assertThat(response.getStatus()).isEqualTo(204);
    assertThat(setCookieHeader(response, AuthCookies.REFRESH)).contains("Max-Age=0");
  }

  @Test
  void logoutAfterTheAccessCookieExpiredStillRevokesTheRefreshFamily() throws Exception {
    // Idle > 15 min: the browser has dropped the access cookie; only the refresh cookie is sent.
    String email = uniqueEmail();
    signup(mvc, email, STRONG_PASSWORD);
    Cookie r1 = refresh(login(mvc, email, STRONG_PASSWORD).session());

    var logout = mvc.perform(post("/api/auth/logout").with(csrf()).cookie(r1)).andReturn().getResponse();
    assertThat(logout.getStatus()).isEqualTo(204);
    assertThat(refreshWith(r1).getStatus()).isEqualTo(401); // the session cannot come back
    assertThat(auditCount(userId(email), "LOGOUT")).isEqualTo(1);
  }

  @Test
  void logoutStillRequiresCsrf() throws Exception {
    mvc.perform(post("/api/auth/logout")).andExpect(status().isForbidden());
  }

  // ------------------------------------------------------------------ helpers

  private MockHttpServletResponse refreshWith(Cookie refreshCookie) throws Exception {
    return mvc.perform(post("/api/auth/refresh").with(csrf()).cookie(refreshCookie)).andReturn().getResponse();
  }

  private UUID userId(String email) {
    return jdbc.sql("SELECT id FROM wallet.users WHERE email = :e").param("e", email).query(UUID.class).single();
  }

  private long auditCount(UUID userId, String type) {
    return jdbc.sql("SELECT count(*) FROM wallet.audit_events WHERE actor_user_id = :id AND type = :t")
        .param("id", userId).param("t", type).query(Long.class).single();
  }
}
