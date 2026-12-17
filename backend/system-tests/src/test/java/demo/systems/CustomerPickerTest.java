// nexxo-fp: 686de871
package demo.systems;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;

/**
 * The bank's "Signed in as" and the shop's "Shopping as" dropdowns: each system's own seeded customers instead of a
 * login (simulators). The choice sets the identity and that customer's saved data, nothing from another system.
 */
class CustomerPickerTest extends SystemTest {

  @Test
  void bankCustomerPrefillsTheSavedPayeeAndSeesOnlyTheirTransfers() throws Exception {
    bankMvc.perform(get("/"))
        .andExpect(content().string(Matchers.containsString("Guest (no account)")))
        .andExpect(content().string(Matchers.containsString("Alice Nguyen")));

    Cookie bob = switchTo(bankMvc, "BANK-CUSTOMER", "2");
    bankMvc.perform(get("/").cookie(bob))
        .andExpect(content().string(Matchers.containsString("value=\"9704000000000002\""))) // Bob's wallet VA
        .andExpect(content().string(Matchers.containsString("Your last transfers")));

    String created = bankMvc.perform(post("/topups").with(csrf()).cookie(bob)
            .param("va", "9704000000000002").param("amount", "1.00").param("chaos", "DROP"))
        .andReturn().getResponse().getRedirectedUrl();
    String reference = created.substring(created.indexOf("created=") + "created=".length());
    assertThat(bankDb.sql("SELECT customer_id FROM bank.transfers WHERE reference = :r").param("r", reference)
        .query(Integer.class).single()).isEqualTo(2);
    bankMvc.perform(get("/").cookie(bob)).andExpect(content().string(Matchers.containsString(reference)));
    bankMvc.perform(get("/")).andExpect(content().string(Matchers.not(Matchers.containsString(reference))));
    // A link from the wallet (?va=) still wins over the saved payee.
    bankMvc.perform(get("/").param("va", "9704000000000001").cookie(bob))
        .andExpect(content().string(Matchers.containsString("value=\"9704000000000001\"")));
  }

  @Test
  void unknownOrEmptyChoiceMeansGuest() throws Exception {
    Cookie unknown = switchTo(bankMvc, "BANK-CUSTOMER", "999");
    assertThat(unknown.getValue()).isEmpty();
    bankMvc.perform(get("/").cookie(new Cookie("BANK-CUSTOMER", "not-a-number")))
        .andExpect(status().isOk())
        .andExpect(content().string(Matchers.containsString("Last guest transfers")));
    bankMvc.perform(post("/customer").param("id", "1")).andExpect(status().isForbidden()); // CSRF-checked form
  }

  @Test
  void shopCustomerOwnsTheirOrders() throws Exception {
    Cookie alice = switchTo(shopMvc, "SHOP-CUSTOMER", "1");
    shopMvc.perform(get("/").cookie(alice))
        .andExpect(content().string(Matchers.containsString("Your recent orders")));
    shopMvc.perform(post("/checkout").with(csrf()).cookie(alice)).andExpect(status().is3xxRedirection());
    Integer owner = shopDb.sql("SELECT customer_id FROM shop.orders ORDER BY created_at DESC LIMIT 1")
        .query(Integer.class).single();
    assertThat(owner).isEqualTo(1);

    shopMvc.perform(get("/")).andExpect(content().string(Matchers.containsString("Recent guest orders")));
  }

  @Test
  void shoppingAsBobSuggestsBobsEmailToTheWallet() throws Exception {
    Cookie bob = switchTo(shopMvc, "SHOP-CUSTOMER", "2");
    String authorizeUrl = shopMvc.perform(post("/checkout").with(csrf()).cookie(bob))
        .andReturn().getResponse().getRedirectedUrl();
    assertThat(authorizeUrl).doesNotContain("bob"); // the hint travels server to server (PAR), not in the URL
    String signIn = walletMvc.perform(get(java.net.URI.create(authorizeUrl))).andReturn().getResponse()
        .getRedirectedUrl();
    String requestId = signIn.substring(signIn.indexOf("req=") + 4);
    walletMvc.perform(get("/oauth2/requests/{id}/login-hint", requestId))
        .andExpect(content().string(Matchers.containsString("\"loginHint\":\"bob@demo.local\"")));

    // A guest checkout sends no hint.
    String guestUrl = shopMvc.perform(post("/checkout").with(csrf())).andReturn().getResponse().getRedirectedUrl();
    String guestSignIn = walletMvc.perform(get(java.net.URI.create(guestUrl))).andReturn().getResponse()
        .getRedirectedUrl();
    walletMvc.perform(get("/oauth2/requests/{id}/login-hint", guestSignIn.substring(guestSignIn.indexOf("req=") + 4)))
        .andExpect(content().string(Matchers.not(Matchers.containsString("\"loginHint\":\""))));
  }

  private static Cookie switchTo(org.springframework.test.web.servlet.MockMvc mvc, String cookie, String id)
      throws Exception {
    var response = mvc.perform(post("/customer").with(csrf()).param("id", id))
        .andExpect(status().is3xxRedirection()).andReturn().getResponse();
    Cookie set = response.getCookie(cookie);
    assertThat(set).isNotNull();
    assertThat(set.isHttpOnly()).isTrue();
    return set;
  }
}
