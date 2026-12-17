// nexxo-fp: 2d2d0af0
package com.walletdemo.reconciliation;

import com.walletdemo.shared.web.ApiException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

/** Opaque keyset cursor for the runs list: base64url("startedAt|id") of the last row of the previous page. */
public record RunCursor(Instant startedAt, UUID id) {

  public static String encode(Instant startedAt, UUID id) {
    return Base64.getUrlEncoder().withoutPadding()
        .encodeToString((startedAt + "|" + id).getBytes(StandardCharsets.UTF_8));
  }

  public static RunCursor decode(String cursor) {
    try {
      String[] parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split("\\|");
      return new RunCursor(Instant.parse(parts[0]), UUID.fromString(parts[1]));
    } catch (RuntimeException e) {
      throw ApiException.badRequest("invalid-cursor", "The cursor is not valid.");
    }
  }
}
