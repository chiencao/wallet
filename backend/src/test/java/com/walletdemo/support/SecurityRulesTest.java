// nexxo-fp: 33d781b8
package com.walletdemo.support;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.walletdemo.TestcontainersConfiguration;
import com.walletdemo.shared.security.AccessTokens;
import com.walletdemo.shared.security.AuthCookies;
import com.walletdemo.shared.security.RevokedTokens;
import com.walletdemo.support.TestData.TestUser;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Skeleton RBAC checks from Phase 0 (URL rules in SecurityConfig). The auth agent extends this into the full
 * caller × endpoint matrix once the endpoints exist. "Allowed" here means "not 401/403" (endpoint may still be 404).
 */
@IntegrationTest
class SecurityRulesTest {

  @Autowired MockMvc mvc;
  @Autowired TestData data;
  @Autowired AccessTokens accessTokens;
  @Autowired RevokedTokens revokedTokens;

  @Test
  void anonymousGets401OnWalletApi() throws Exception {
    mvc.perform(get("/api/wallet")).andExpect(status().isUnauthorized());
    mvc.perform(get("/api/admin/reconciliation/summary")).andExpect(status().isUnauthorized());
  }

  @Test
  void userCannotCallAdminApiAndAdminCannotCallUserApi() throws Exception {
    TestUser user = data.user();
    TestUser admin = data.admin();
    mvc.perform(get("/api/admin/reconciliation/summary").cookie(data.accessCookie(user)))
        .andExpect(status().isForbidden());
    mvc.perform(get("/api/wallet").cookie(data.accessCookie(admin)))
        .andExpect(status().isForbidden());
  }

  @Test
  void revokedTokenIsRejected() throws Exception {
    TestUser user = data.user();
    var issued = accessTokens.issue(user.id(), user.email(), user.displayName(), "USER");
    revokedTokens.revoke(issued.jti(), user.id(), issued.expiresAt());
    mvc.perform(get("/api/me").cookie(new Cookie(AuthCookies.ACCESS, issued.token())))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void tamperedTokenIsRejected() throws Exception {
    TestUser user = data.user();
    String token = data.accessToken(user);
    String tampered = token.substring(0, token.length() - 4) + "AAAA";
    mvc.perform(get("/api/me").cookie(new Cookie(AuthCookies.ACCESS, tampered)))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void machineEndpointsNeedTheirOwnCredentials() throws Exception {
    mvc.perform(post("/api/merchant/v1/payment-intents")).andExpect(status().isUnauthorized());
    mvc.perform(post("/api/merchant/v1/payment-intents").header("Authorization", "Bearer sk_wrong"))
        .andExpect(status().isUnauthorized());
    mvc.perform(post("/internal/jobs/reconcile")).andExpect(status().isUnauthorized());
    mvc.perform(post("/internal/jobs/reconcile").header("Authorization", "Bearer wrong"))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void validMachineCredentialsPassSecurity() throws Exception {
    mvc.perform(get("/api/merchant/v1/payment-intents/00000000-0000-0000-0000-000000000000")
            .header("Authorization", "Bearer " + TestcontainersConfiguration.MERCHANT_API_KEY))
        .andExpect(r -> org.assertj.core.api.Assertions.assertThat(r.getResponse().getStatus())
            .isNotIn(401, 403));
  }

  @Test
  void apiPostWithoutCsrfTokenIsForbidden() throws Exception {
    TestUser user = data.user();
    mvc.perform(post("/api/transfers").cookie(data.accessCookie(user))).andExpect(status().isForbidden());
  }

  @Test
  void publicEndpointsAreOpen() throws Exception {
    mvc.perform(get("/.well-known/jwks.json")).andExpect(status().isOk());
    mvc.perform(get("/actuator/health")).andExpect(status().isOk());
    mvc.perform(get("/api/auth/csrf")).andExpect(status().isNoContent());
  }
}
