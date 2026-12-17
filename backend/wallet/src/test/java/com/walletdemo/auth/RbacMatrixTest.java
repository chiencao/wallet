// nexxo-fp: a7b95755
package com.walletdemo.auth;

import static com.walletdemo.auth.AuthTestSupport.fromIp;
import static com.walletdemo.auth.AuthTestSupport.randomIp;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import com.walletdemo.TestcontainersConfiguration;
import com.walletdemo.support.IntegrationTest;
import com.walletdemo.support.TestData;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Use case 10: every endpoint of docs/design.md §6 × every kind of caller.
 *
 * <p>"Denied" = rejected by Spring Security: 401 {@code /problems/unauthorized} (no valid credential for that filter
 * chain) or 403 {@code /problems/forbidden} (valid wallet user, wrong role). "Allowed" = got past security: any
 * other answer, including 404 (endpoint owned by another agent and not on this branch), 400 (the matrix sends
 * deliberately invalid bodies so nothing is changed) or a business 401 such as "invalid email or password".
 *
 * <p>Not in the matrix: {@code POST /api/webhooks/bank} and {@code /bank/**}, which are permitAll at the filter level
 * and verify their own HMAC signature / OAuth tokens (tested by their owning module).
 */
@IntegrationTest
class RbacMatrixTest {

  enum Caller { ANONYMOUS, USER, ADMIN, MERCHANT, CRON }

  private static final Set<Caller> PUBLIC = EnumSet.of(Caller.ANONYMOUS, Caller.USER, Caller.ADMIN);
  /** Public, and a Basic header (merchant) is simply ignored there, so the caller counts as anonymous. */
  private static final Set<Caller> PUBLIC_API = EnumSet.of(Caller.ANONYMOUS, Caller.USER, Caller.ADMIN, Caller.MERCHANT);
  /** The authorization server's chain reads no Authorization header at all. */
  private static final Set<Caller> ANYONE = EnumSet.allOf(Caller.class);
  private static final Set<Caller> SIGNED_IN = EnumSet.of(Caller.USER, Caller.ADMIN);
  private static final Set<Caller> USER_ONLY = EnumSet.of(Caller.USER);
  private static final Set<Caller> ADMIN_ONLY = EnumSet.of(Caller.ADMIN);
  private static final Set<Caller> MERCHANT_ONLY = EnumSet.of(Caller.MERCHANT);
  private static final Set<Caller> CRON_ONLY = EnumSet.of(Caller.CRON);

  private static final String ID = "00000000-0000-0000-0000-00000000abcd";

  record Endpoint(HttpMethod method, String path, String body, Set<Caller> allowed) {

    @Override
    public String toString() {
      return method + " " + path;
    }
  }

  static final List<Endpoint> ENDPOINTS = List.of(
      // Wallet user API: auth (public). Bodies are invalid on purpose (login: unreadable JSON → 400).
      // Authorization server sign-in (public; its own checks). Bodies are invalid on purpose.
      new Endpoint(HttpMethod.POST, "/oauth2/login", "{bad", ANYONE),
      new Endpoint(HttpMethod.POST, "/oauth2/signup", "{}", ANYONE),
      new Endpoint(HttpMethod.POST, "/api/auth/refresh", null, PUBLIC_API),
      new Endpoint(HttpMethod.POST, "/api/auth/logout", null, PUBLIC_API), // works without a valid access token
      new Endpoint(HttpMethod.GET, "/api/me", null, SIGNED_IN),
      // Wallet user API: money (USER only; ADMIN has no money-moving endpoints).
      new Endpoint(HttpMethod.GET, "/api/wallet", null, USER_ONLY),
      new Endpoint(HttpMethod.GET, "/api/recipients?email=nobody@test.local", null, USER_ONLY),
      new Endpoint(HttpMethod.POST, "/api/transfers", "{}", USER_ONLY),
      new Endpoint(HttpMethod.GET, "/api/transactions?limit=20", null, USER_ONLY),
      new Endpoint(HttpMethod.GET, "/api/transactions/" + ID, null, USER_ONLY),
      // Merchant API with client credentials (HTTP Basic). Charges need an OAuth token: PaymentAuthorizationTest.
      new Endpoint(HttpMethod.GET, "/api/merchant/v1/payment-intents/" + ID, null, MERCHANT_ONLY),
      // Admin API.
      new Endpoint(HttpMethod.GET, "/api/admin/reconciliation/summary", null, ADMIN_ONLY),
      new Endpoint(HttpMethod.GET, "/api/admin/reconciliation/runs", null, ADMIN_ONLY),
      new Endpoint(HttpMethod.GET, "/api/admin/reconciliation/runs/" + ID, null, ADMIN_ONLY),
      new Endpoint(HttpMethod.POST, "/api/admin/reconciliation/runs", "{\"businessDate\":\"not-a-date\"}", ADMIN_ONLY),
      new Endpoint(HttpMethod.POST, "/api/admin/reconciliation/items/999999999/resolve",
          "{\"action\":\"MARK_RESOLVED\",\"note\":\"rbac matrix\"}", ADMIN_ONLY),
      new Endpoint(HttpMethod.GET, "/api/admin/transactions/search?q=none", null, ADMIN_ONLY),
      new Endpoint(HttpMethod.GET, "/api/admin/transactions/" + ID + "/timeline", null, ADMIN_ONLY),
      // Internal: GET instead of POST so a passing check never starts a real reconciliation run (→ 404/405).
      new Endpoint(HttpMethod.GET, "/internal/jobs/reconcile", null, CRON_ONLY));

  static Stream<Arguments> matrix() {
    return ENDPOINTS.stream().flatMap(e -> Arrays.stream(Caller.values()).map(c -> Arguments.of(e, c)));
  }

  @Autowired MockMvc mvc;
  @Autowired TestData data;

  @ParameterizedTest(name = "{1} → {0}")
  @MethodSource("matrix")
  void callerGetsTheRightAnswer(Endpoint endpoint, Caller caller) throws Exception {
    MockHttpServletResponse response = mvc.perform(as(caller, build(endpoint))).andReturn().getResponse();
    int status = response.getStatus();
    String body = response.getContentAsString();
    boolean securityDenied = (status == 401 && body.contains("/problems/unauthorized"))
        || (status == 403 && body.contains("/problems/forbidden"));

    if (endpoint.allowed().contains(caller)) {
      assertThat(securityDenied).as("%s should pass security, got %d %s", caller, status, body).isFalse();
    } else {
      int expected = SIGNED_IN.contains(caller) && isWalletUserApi(endpoint) ? 403 : 401;
      assertThat(status).as("%s on %s: %s", caller, endpoint, body).isEqualTo(expected);
      assertThat(securityDenied).as("problem type of %s", body).isTrue();
    }
  }

  /** Paths served by the JWT filter chain (a wallet user there is authenticated, so a wrong role is 403). */
  private static boolean isWalletUserApi(Endpoint endpoint) {
    return endpoint.path().startsWith("/api/") && !endpoint.path().startsWith("/api/merchant/");
  }

  private static MockHttpServletRequestBuilder build(Endpoint endpoint) {
    MockHttpServletRequestBuilder builder = request(endpoint.method(), endpoint.path())
        .with(csrf()).with(fromIp(randomIp()));
    if (endpoint.body() != null) {
      builder.contentType(MediaType.APPLICATION_JSON).content(endpoint.body());
    }
    return builder;
  }

  private MockHttpServletRequestBuilder as(Caller caller, MockHttpServletRequestBuilder builder) {
    return switch (caller) {
      case ANONYMOUS -> builder;
      case USER -> builder.cookie(data.accessCookie(data.user()));
      case ADMIN -> builder.cookie(data.accessCookie(data.admin()));
      case MERCHANT -> builder.header("Authorization", TestcontainersConfiguration.shopBasicAuth());
      case CRON -> builder.header("Authorization", "Bearer " + TestcontainersConfiguration.CRON_TOKEN);
    };
  }
}
