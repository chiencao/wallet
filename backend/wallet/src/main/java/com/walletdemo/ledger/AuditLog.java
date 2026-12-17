// nexxo-fp: f220a4d7
package com.walletdemo.ledger;

import com.walletdemo.shared.web.RequestInfo;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Append-only audit trail ({@code wallet.audit_events}). Never put passwords, tokens or keys in {@code details}.
 * Joins the caller's transaction when there is one, so audit and business change commit together.
 */
@Component
public class AuditLog {

  public enum ActorType { USER, ADMIN, MERCHANT, BANK, SYSTEM, ANONYMOUS }

  private final JdbcClient jdbc;
  private final ObjectMapper json;

  public AuditLog(JdbcClient jdbc, ObjectMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  public void record(UUID actorUserId, ActorType actorType, String type, RequestInfo request,
      Map<String, ?> details) {
    jdbc.sql("""
            INSERT INTO wallet.audit_events (actor_user_id, actor_type, type, ip, user_agent, details)
            VALUES (:actor, :actorType, :type, :ip, :agent, CAST(:details AS jsonb))""")
        .param("actor", actorUserId).param("actorType", actorType.name()).param("type", type)
        .param("ip", request == null ? null : request.ip())
        .param("agent", request == null ? null : request.userAgent())
        .param("details", json.writeValueAsString(details == null ? Map.of() : details))
        .update();
  }
}
