// nexxo-fp: 38e201fb
package com.walletdemo.portal;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.walletdemo.support.IntegrationTest;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

@IntegrationTest
class PortalPageTest {

  @Autowired MockMvc mvc;

  @Test
  void portalLinksTheThreeSitesAndShowsDemoAccountsAndScript() throws Exception {
    mvc.perform(get("/"))
        .andExpect(status().isOk())
        .andExpect(content().string(Matchers.allOf(
            Matchers.containsString("href=\"/bank"), Matchers.containsString("href=\"/shop\""),
            Matchers.containsString("href=\"/wallet/\""), Matchers.containsString("alice@demo.local"),
            Matchers.containsString("seller@demo.local"), Matchers.containsString("Try this"))));
  }
}
