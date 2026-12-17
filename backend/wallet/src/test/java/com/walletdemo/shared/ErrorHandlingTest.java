// nexxo-fp: 21f7e174
package com.walletdemo.shared;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.walletdemo.support.IntegrationTest;
import com.walletdemo.support.TestData;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/** Client mistakes are 400 problem+json for every module, never 500. */
@IntegrationTest
class ErrorHandlingTest {

  @Autowired MockMvc mvc;
  @Autowired TestData data;

  @Test
  void malformedJsonIs400() throws Exception {
    var user = data.user();
    mvc.perform(post("/api/transfers").with(csrf()).cookie(data.accessCookie(user))
            .header("Idempotency-Key", java.util.UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON).content("{not json"))
        .andExpect(status().isBadRequest());
  }

  @Test
  void wrongTypePathVariableIs400Or404() throws Exception {
    var user = data.user();
    mvc.perform(get("/api/transactions/not-a-uuid").cookie(data.accessCookie(user)))
        .andExpect(r -> org.assertj.core.api.Assertions.assertThat(r.getResponse().getStatus()).isIn(400, 404));
  }
}
