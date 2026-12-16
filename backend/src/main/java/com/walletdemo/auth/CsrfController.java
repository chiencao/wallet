// nexxo-fp: 2e61f167
package com.walletdemo.auth;

import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** The SPA calls this once on load so the XSRF-TOKEN cookie is set before its first POST (e.g. login). */
@RestController
public class CsrfController {

  @GetMapping("/api/auth/csrf")
  public ResponseEntity<Void> csrf(CsrfToken token) {
    token.getToken(); // touching the deferred token makes Spring Security write the cookie
    return ResponseEntity.noContent().build();
  }
}
