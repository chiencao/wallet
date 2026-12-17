// nexxo-fp: 1dae85b9
package com.gadgethub;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL for the shop's own schema ({@code shop.*}). */
@Repository
public class ShopStore {

  public record CartLine(String sku, String name, long unitPriceMinor, int quantity) {
    public long lineTotalMinor() {
      return Math.multiplyExact(unitPriceMinor, (long) quantity);
    }
  }

  public record Order(UUID id, String orderRef, long totalMinor, String status, UUID walletPaymentId,
      Instant createdAt, Instant paidAt) {}

  private static final RowMapper<Order> ORDER = (rs, n) -> new Order(
      rs.getObject("id", UUID.class),
      rs.getString("order_ref"),
      rs.getLong("total_minor"),
      rs.getString("status"),
      rs.getObject("wallet_payment_id", UUID.class),
      rs.getTimestamp("created_at").toInstant(),
      rs.getTimestamp("paid_at") == null ? null : rs.getTimestamp("paid_at").toInstant());

  private static final String ORDER_COLUMNS = "id, order_ref, total_minor, status, wallet_payment_id, created_at, paid_at";

  private final JdbcClient jdbc;

  public ShopStore(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public List<CartLine> cart() {
    return jdbc.sql("""
            SELECT p.sku, p.name, p.price_minor, c.quantity
            FROM shop.cart_items c JOIN shop.products p ON p.id = c.product_id
            ORDER BY c.id""")
        .query((rs, n) -> new CartLine(rs.getString("sku"), rs.getString("name"), rs.getLong("price_minor"),
            rs.getInt("quantity")))
        .list();
  }

  /** A checkout waiting for the wallet's redirect: the order and the PKCE verifier its request was made with. */
  public record Checkout(Order order, String codeVerifier) {}

  /** {@code state} and {@code codeVerifier}: random per checkout (the OAuth request to the wallet). */
  public void createOrder(UUID id, String orderRef, long totalMinor, String state, String codeVerifier,
      Integer customerId) {
    jdbc.sql("""
            INSERT INTO shop.orders (id, order_ref, total_minor, status, oauth_state, code_verifier, customer_id)
            VALUES (:id, :ref, :total, 'PENDING', :state, :verifier, :customer)""")
        .param("id", id).param("ref", orderRef).param("total", totalMinor).param("state", state)
        .param("verifier", codeVerifier).param("customer", customerId, java.sql.Types.INTEGER).update();
  }

  public Optional<Checkout> checkoutByState(String state) {
    return jdbc.sql("SELECT " + ORDER_COLUMNS + ", code_verifier FROM shop.orders WHERE oauth_state = :s")
        .param("s", state)
        .query((rs, n) -> new Checkout(ORDER.mapRow(rs, n), rs.getString("code_verifier")))
        .optional();
  }

  public void setWalletPaymentId(UUID orderId, UUID paymentId) {
    jdbc.sql("UPDATE shop.orders SET wallet_payment_id = :p WHERE id = :id")
        .param("p", paymentId).param("id", orderId).update();
  }

  public Optional<Order> byId(UUID id) {
    return jdbc.sql("SELECT " + ORDER_COLUMNS + " FROM shop.orders WHERE id = :id")
        .param("id", id).query(ORDER).optional();
  }

  /**
   * PENDING or EXPIRED → PAID once (repeat visits to the return page change nothing). EXPIRED is accepted because the
   * wallet is the source of truth: a payment confirmed just before the shop gave up on the order still counts.
   */
  public void markPaid(UUID orderId, Instant now) {
    jdbc.sql("""
            UPDATE shop.orders SET status = 'PAID', paid_at = :now
            WHERE id = :id AND status IN ('PENDING', 'EXPIRED')""")
        .param("id", orderId).param("now", Timestamp.from(now)).update();
  }

  public void markExpired(UUID orderId) {
    jdbc.sql("UPDATE shop.orders SET status = 'EXPIRED' WHERE id = :id AND status = 'PENDING'")
        .param("id", orderId).update();
  }

  /** Checkouts nobody finished: PENDING orders created before {@code cutoff} become EXPIRED. */
  public int expirePendingCreatedBefore(Instant cutoff) {
    return jdbc.sql("UPDATE shop.orders SET status = 'EXPIRED' WHERE status = 'PENDING' AND created_at < :cutoff")
        .param("cutoff", Timestamp.from(cutoff)).update();
  }

  /** Paid orders of {@code customerId} (null: guest orders), newest first. */
  public List<Order> recentPaid(Integer customerId, int limit) {
    return jdbc.sql("SELECT " + ORDER_COLUMNS + """
             FROM shop.orders WHERE status = 'PAID' AND customer_id IS NOT DISTINCT FROM :c
            ORDER BY paid_at DESC, id LIMIT :n""")
        .param("c", customerId, java.sql.Types.INTEGER).param("n", limit).query(ORDER).list();
  }
}
