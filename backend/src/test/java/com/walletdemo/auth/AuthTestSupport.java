// nexxo-fp: b94e2f9f
package com.walletdemo.auth;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.walletdemo.shared.security.AuthCookies;
import jakarta.servlet.http.Cookie;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** Helpers for auth tests: unique client IPs (the rate limiter is per IP and the context is shared), cookies. */
final class AuthTestSupport {

  static final String STRONG_PASSWORD = "plum-orbit-lantern-42";

  private AuthTestSupport() {}

  /** A random private IP so tests never share a rate-limit bucket. */
  static String randomIp() {
    ThreadLocalRandom r = ThreadLocalRandom.current();
    return "10." + r.nextInt(256) + "." + r.nextInt(256) + "." + (1 + r.nextInt(254));
  }

  static RequestPostProcessor fromIp(String ip) {
    return request -> {
      request.setRemoteAddr(ip);
      return request;
    };
  }

  static String uniqueEmail() {
    return "auth-" + UUID.randomUUID().toString().substring(0, 12) + "@test.local";
  }

  static String json(String... keyValues) {
    StringBuilder sb = new StringBuilder("{");
    for (int i = 0; i < keyValues.length; i += 2) {
      if (i > 0) {
        sb.append(',');
      }
      sb.append('"').append(keyValues[i]).append("\":\"").append(keyValues[i + 1]).append('"');
    }
    return sb.append('}').toString();
  }

  static MvcResult signup(MockMvc mvc, String email, String password) throws Exception {
    return mvc.perform(post("/api/auth/signup").with(csrf()).with(fromIp(randomIp()))
            .contentType(MediaType.APPLICATION_JSON)
            .content(json("email", email, "displayName", "Test Person", "password", password)))
        .andReturn();
  }

  static MvcResult login(MockMvc mvc, String email, String password) throws Exception {
    return login(mvc, email, password, randomIp());
  }

  static MvcResult login(MockMvc mvc, String email, String password, String ip) throws Exception {
    return mvc.perform(post("/api/auth/login").with(csrf()).with(fromIp(ip))
            .contentType(MediaType.APPLICATION_JSON)
            .content(json("email", email, "password", password)))
        .andReturn();
  }

  /** Raw Set-Cookie header for {@code name}, or null. */
  static String setCookieHeader(MockHttpServletResponse response, String name) {
    return response.getHeaders("Set-Cookie").stream().filter(h -> h.startsWith(name + "=")).findFirst().orElse(null);
  }

  static String cookieValue(MockHttpServletResponse response, String name) {
    String header = setCookieHeader(response, name);
    if (header == null) {
      return null;
    }
    int end = header.indexOf(';');
    return header.substring(name.length() + 1, end < 0 ? header.length() : end);
  }

  static Cookie access(MockHttpServletResponse response) {
    return new Cookie(AuthCookies.ACCESS, cookieValue(response, AuthCookies.ACCESS));
  }

  static Cookie refresh(MockHttpServletResponse response) {
    return new Cookie(AuthCookies.REFRESH, cookieValue(response, AuthCookies.REFRESH));
  }
}
