// nexxo-fp: 602fbcfa
package com.walletdemo.bankintegration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.demobank.BankAccessTokens;
import com.walletdemo.bankintegration.BankStatementClient.BankStatement;
import com.walletdemo.bankintegration.BankStatementClient.BankUnavailableException;
import com.walletdemo.bankintegration.BankStatementClient.Entry;
import com.walletdemo.shared.config.AppProperties;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import demo.systems.SystemTest;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * Wallet → bank over real HTTP: OAuth 2.0 client credentials with private_key_jwt, then the statement API
 * (used by reconciliation). Lives in the wallet's package to call the client's package-private assertion builder.
 */
class BankOAuthFlowTest extends SystemTest {

  private final BankStatementClient client = wallet.getBean(BankStatementClient.class);
  private final AppProperties props = wallet.getBean(AppProperties.class);
  private final Environment env = wallet.getEnvironment();
  private final RestClient.Builder restClientBuilder = wallet.getBean(RestClient.Builder.class);
  private final BankAccessTokens bankTokens = bank.getBean(BankAccessTokens.class);

  private static LocalDate today() {
    return LocalDate.now(ZoneOffset.UTC);
  }

  @Test
  void statementForYesterdayHasTheSeededDeposits() {
    BankStatement statement = client.fetchStatement(today().minusDays(1));

    assertThat(statement.date()).isEqualTo(today().minusDays(1));
    assertThat(statement.entries()).extracting(Entry::reference).contains("BNK-SEED-000001", "BNK-SEED-000002");
    assertThat(statement.entries()).filteredOn(e -> e.reference().equals("BNK-SEED-000001"))
        .singleElement().satisfies(e -> {
          assertThat(e.vaNumber()).isEqualTo("9704000000000001");
          assertThat(e.amountMinor()).isEqualTo(10000);
        });
    assertBalanced(statement);
  }

  @Test
  void statementForTodayHasTodaysTopUp() throws Exception {
    var user = data.user();
    String location = bankMvc.perform(post("/topups").with(csrf())
            .param("va", user.wallet().vaNumber()).param("amount", "3.33").param("chaos", "DROP"))
        .andExpect(status().is3xxRedirection()).andReturn().getResponse().getRedirectedUrl();
    String ref = location.substring(location.indexOf("created=") + "created=".length());

    BankStatement statement = client.fetchStatement(today());
    assertThat(statement.entries()).filteredOn(e -> e.reference().equals(ref)).singleElement()
        .satisfies(e -> assertThat(e.amountMinor()).isEqualTo(333));
    assertThat(statement.openingMinor()).isGreaterThanOrEqualTo(20000); // includes yesterday's seeds
    assertBalanced(statement);
  }

  @Test
  void accessTokenIsCachedAcrossCalls() {
    var fresh = new HttpBankStatementClient(props, env, Clock.systemUTC(), restClientBuilder);
    long before = usedAssertions();
    fresh.fetchStatement(today());
    fresh.fetchStatement(today().minusDays(1));
    assertThat(usedAssertions() - before).isEqualTo(1);
  }

  @Test
  void bankDownBecomesBankUnavailable() {
    var b = props.bank();
    var unreachable = new AppProperties(props.baseUrl(), props.demo(), props.security(),
        new AppProperties.Bank("http://127.0.0.1:1", b.publicUrl(), b.clientId(), b.clientPrivateKey(), b.pooledAccount(),
            b.webhookSecret()),
        props.seedMerchant(), props.alerts());
    var down = new HttpBankStatementClient(unreachable, env, Clock.systemUTC(), restClientBuilder);
    assertThatThrownBy(() -> down.fetchStatement(today())).isInstanceOf(BankUnavailableException.class);
  }

  @Test
  void tokenEndpointRejectsReusedAssertion() throws Exception {
    var wallet = (HttpBankStatementClient) client;
    String assertion = wallet.clientAssertion(java.time.Instant.now());

    tokenRequest(assertion, "statements:read").andExpect(status().isOk())
        .andExpect(jsonPath("$.token_type").value("Bearer"))
        .andExpect(jsonPath("$.expires_in").value(300))
        .andExpect(jsonPath("$.scope").value("statements:read"))
        .andExpect(header().string("Cache-Control", "no-store"));
    tokenRequest(assertion, "statements:read").andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error").value("invalid_client"));
  }

  @Test
  void tokenEndpointRejectsScopeNotAllowedAndMissingAssertion() throws Exception {
    var wallet = (HttpBankStatementClient) client;
    tokenRequest(wallet.clientAssertion(java.time.Instant.now()), "payments:write")
        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("invalid_scope"));
    bankMvc.perform(post("/oauth/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .param("grant_type", "client_credentials"))
        .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error").value("invalid_client"));
  }

  @Test
  void statementApiChecksBearerTokenScopeAndAccount() throws Exception {
    String path = "/api/v1/accounts/{account}/statement";
    bankMvc.perform(get(path, "WALLET-POOL-USD").param("date", today().toString()))
        .andExpect(status().isUnauthorized())
        .andExpect(header().string("WWW-Authenticate", "Bearer error=\"invalid_token\""));
    bankMvc.perform(get(path, "WALLET-POOL-USD").param("date", today().toString())
            .header("Authorization", "Bearer " + bankTokens.issue("wallet-app", "other:scope").token()))
        .andExpect(status().isForbidden()).andExpect(jsonPath("$.error").value("insufficient_scope"));

    String good = "Bearer " + bankTokens.issue("wallet-app", "statements:read").token();
    bankMvc.perform(get(path, "SOMEONE-ELSE").param("date", today().toString()).header("Authorization", good))
        .andExpect(status().isNotFound());
    bankMvc.perform(get(path, "WALLET-POOL-USD").param("date", "17/12/2026").header("Authorization", good))
        .andExpect(status().isBadRequest());
    bankMvc.perform(get(path, "WALLET-POOL-USD").param("date", today().toString()).header("Authorization", good))
        .andExpect(status().isOk()).andExpect(jsonPath("$.date").value(today().toString()));
  }

  private org.springframework.test.web.servlet.ResultActions tokenRequest(String assertion, String scope)
      throws Exception {
    return bankMvc.perform(post("/oauth/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
        .param("grant_type", "client_credentials").param("scope", scope)
        .param("client_assertion_type", "urn:ietf:params:oauth:client-assertion-type:jwt-bearer")
        .param("client_assertion", assertion));
  }

  private long usedAssertions() {
    return bankDb.sql("SELECT count(*) FROM bank.used_client_assertions").query(Long.class).single();
  }

  private static void assertBalanced(BankStatement s) {
    long sum = s.entries().stream().mapToLong(Entry::amountMinor).sum();
    assertThat(s.closingMinor()).isEqualTo(s.openingMinor() + sum);
  }
}
