// nexxo-fp: 94ad7a95
package com.walletdemo.shared.web;

import jakarta.servlet.http.HttpServletRequest;

/** Client IP and user agent for audit events (proxy headers are resolved by server.forward-headers-strategy). */
public record RequestInfo(String ip, String userAgent) {

  public static RequestInfo of(HttpServletRequest request) {
    String agent = request.getHeader("User-Agent");
    if (agent != null && agent.length() > 300) {
      agent = agent.substring(0, 300);
    }
    return new RequestInfo(request.getRemoteAddr(), agent);
  }

  public static RequestInfo system() {
    return new RequestInfo(null, null);
  }
}
