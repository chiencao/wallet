// nexxo-fp: c1a38b91
package com.walletdemo.auth;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import com.walletdemo.shared.security.AuthCookies;
import jakarta.servlet.http.Cookie;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * Helpers for auth tests: unique client IPs (the rate limiter is per IP and the context is shared), cookies, and the
 * web app's sign-in as a browser does it: {@code /auth/login} → {@code /oauth2/authorize} → sign-in page API
 * ({@code /oauth2/login} or {@code /oauth2/signup}) → {@code /auth/callback} (code + PKCE) → session cookies.
 */
public final class AuthTestSupport {

  public static final String STRONG_PASSWORD = "plum-orbit-lantern-42";

  private AuthTestSupport() {}

  /** A started sign-in: the browser's {@code wallet_login} cookie and the authorization request id. */
  public record Flow(Cookie tx, String requestId) {}

  /**
   * One sign-in or sign-up attempt. {@code page}: the answer of the sign-in page API (200 / 201, or the error);
   * {@code session}: the callback's answer with the session cookies (null when the attempt failed).
   */
  public record Attempt(MockHttpServletResponse page, MockHttpServletResponse session) {

    public int status() {
      return page.getStatus();
    }
  }

  /** A random private IP so tests never share a rate-limit bucket. */
  public static String randomIp() {
    ThreadLocalRandom r = ThreadLocalRandom.current();
    return "10." + r.nextInt(256) + "." + r.nextInt(256) + "." + (1 + r.nextInt(254));
  }

  public static RequestPostProcessor fromIp(String ip) {
    return request -> {
      request.setRemoteAddr(ip);
      return request;
    };
  }

  public static String uniqueEmail() {
    return "auth-" + UUID.randomUUID().toString().substring(0, 12) + "@test.local";
  }

  public static String json(String... keyValues) {
    StringBuilder sb = new StringBuilder("{");
    for (int i = 0; i < keyValues.length; i += 2) {
      if (i > 0) {
        sb.append(',');
      }
      sb.append('"').append(keyValues[i]).append("\":\"").append(keyValues[i + 1]).append('"');
    }
    return sb.append('}').toString();
  }

  /** {@code /auth/login} then {@code /oauth2/authorize} (no sign-in session): lands on the sign-in page. */
  public static Flow startSignIn(MockMvc mvc, Cookie... extra) throws Exception {
    var start = mvc.perform(get("/auth/login")).andReturn().getResponse();
    Cookie tx = new Cookie("wallet_login", cookieValue(start, "wallet_login"));
    var authorize = mvc.perform(withCookies(get(java.net.URI.create(start.getRedirectedUrl())), extra)).andReturn().getResponse();
    String location = authorize.getRedirectedUrl();
    if (location == null || !location.startsWith("/wallet/signin?req=")) {
      throw new IllegalStateException("expected the sign-in page, got " + authorize.getStatus() + " " + location);
    }
    return new Flow(tx, location.substring("/wallet/signin?req=".length()));
  }

  public static Attempt signup(MockMvc mvc, String email, String password) throws Exception {
    Flow flow = startSignIn(mvc);
    var page = mvc.perform(post("/oauth2/signup").with(csrf()).with(fromIp(randomIp()))
            .contentType(MediaType.APPLICATION_JSON)
            .content(json("requestId", flow.requestId(), "email", email, "displayName", "Test Person",
                "password", password)))
        .andReturn().getResponse();
    return new Attempt(page, page.getStatus() == 201 ? finish(mvc, flow, page) : null);
  }

  public static Attempt login(MockMvc mvc, String email, String password) throws Exception {
    return login(mvc, email, password, randomIp());
  }

  public static Attempt login(MockMvc mvc, String email, String password, String ip) throws Exception {
    Flow flow = startSignIn(mvc);
    var page = mvc.perform(post("/oauth2/login").with(csrf()).with(fromIp(ip))
            .contentType(MediaType.APPLICATION_JSON)
            .content(json("requestId", flow.requestId(), "email", email, "password", password)))
        .andReturn().getResponse();
    return new Attempt(page, page.getStatus() == 200 ? finish(mvc, flow, page) : null);
  }

  /** Follows the page API's {@code redirectUrl} (the callback with the code) with the browser's cookies. */
  public static MockHttpServletResponse finish(MockMvc mvc, Flow flow, MockHttpServletResponse page,
      Cookie... extra) throws Exception {
    String redirectUrl = JsonPath.read(page.getContentAsString(), "$.redirectUrl");
    Cookie[] cookies = Arrays.copyOf(extra, extra.length + 1);
    cookies[extra.length] = flow.tx();
    return mvc.perform(get(java.net.URI.create(redirectUrl)).cookie(cookies)).andReturn().getResponse();
  }

  private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder withCookies(
      org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder builder, Cookie... cookies) {
    return cookies.length == 0 ? builder : builder.cookie(cookies);
  }

  /** Raw Set-Cookie header for {@code name}, or null. */
  public static String setCookieHeader(MockHttpServletResponse response, String name) {
    return response.getHeaders("Set-Cookie").stream().filter(h -> h.startsWith(name + "=")).findFirst().orElse(null);
  }

  public static String cookieValue(MockHttpServletResponse response, String name) {
    String header = setCookieHeader(response, name);
    if (header == null) {
      return null;
    }
    int end = header.indexOf(';');
    return header.substring(name.length() + 1, end < 0 ? header.length() : end);
  }

  public static Cookie access(MockHttpServletResponse response) {
    return new Cookie(AuthCookies.ACCESS, cookieValue(response, AuthCookies.ACCESS));
  }

  public static Cookie refresh(MockHttpServletResponse response) {
    return new Cookie(AuthCookies.REFRESH, cookieValue(response, AuthCookies.REFRESH));
  }

  public static Cookie sso(MockHttpServletResponse response) {
    return new Cookie(SsoSessions.COOKIE, cookieValue(response, SsoSessions.COOKIE));
  }
}
