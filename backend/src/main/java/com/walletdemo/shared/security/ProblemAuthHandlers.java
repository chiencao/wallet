// nexxo-fp: 0dc10026
package com.walletdemo.shared.security;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;

/** 401 / 403 as RFC 9457 problem+json for API callers. */
final class ProblemAuthHandlers {

  private ProblemAuthHandlers() {}

  static AuthenticationEntryPoint unauthorized() {
    return (request, response, e) -> write(response, 401, "unauthorized", "Unauthorized",
        "Sign in to continue.");
  }

  static AccessDeniedHandler forbidden() {
    return (request, response, e) -> write(response, 403, "forbidden", "Forbidden",
        "You do not have permission for this action.");
  }

  private static void write(HttpServletResponse response, int status, String slug, String title, String detail)
      throws IOException {
    response.setStatus(status);
    response.setContentType("application/problem+json");
    response.getWriter().write("{\"type\":\"/problems/" + slug + "\",\"title\":\"" + title + "\",\"status\":" + status
        + ",\"detail\":\"" + detail + "\"}");
  }
}
