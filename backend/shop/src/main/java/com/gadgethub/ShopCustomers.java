// nexxo-fp: f0509eef
package com.gadgethub;

import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The shop's demo customers ({@code shop.customers}). The page picks one with a "Shopping as" dropdown instead of a
 * login: a simulator, so the choice is a convenience, not authentication. Paying is authenticated at the wallet.
 */
@Repository
public class ShopCustomers {

  /** {@code email}: what the customer gave the shop; sent to the wallet only as a sign-in hint. */
  public record Customer(int id, String name, String email) {}

  private final JdbcClient jdbc;

  public ShopCustomers(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public List<Customer> all() {
    return jdbc.sql("SELECT id, name, email FROM shop.customers ORDER BY id")
        .query((rs, n) -> new Customer(rs.getInt("id"), rs.getString("name"), rs.getString("email"))).list();
  }

  /** The customer for a cookie value; empty for Guest, a missing or an unknown id. */
  public Optional<Customer> find(String id) {
    if (id == null || !id.matches("\\d{1,9}")) {
      return Optional.empty();
    }
    return jdbc.sql("SELECT id, name, email FROM shop.customers WHERE id = :id").param("id", Integer.parseInt(id))
        .query((rs, n) -> new Customer(rs.getInt("id"), rs.getString("name"), rs.getString("email"))).optional();
  }
}
