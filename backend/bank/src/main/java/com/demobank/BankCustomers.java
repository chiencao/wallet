// nexxo-fp: 8c41e815
package com.demobank;

import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The bank's demo customers ({@code bank.customers}). The page picks one with a "Signed in as" dropdown instead of a
 * login: a simulator, so the choice is a convenience, not authentication (the security that matters here is
 * between the bank and the wallet).
 */
@Repository
public class BankCustomers {

  /** {@code walletVa}: the customer's saved payee, their wallet's virtual account. */
  public record Customer(int id, String name, String walletVa) {}

  private final JdbcClient jdbc;

  public BankCustomers(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public List<Customer> all() {
    return jdbc.sql("SELECT id, name, wallet_va FROM bank.customers ORDER BY id")
        .query((rs, n) -> new Customer(rs.getInt("id"), rs.getString("name"), rs.getString("wallet_va"))).list();
  }

  /** The customer for a cookie value; empty for Guest, a missing or an unknown id. */
  public Optional<Customer> find(String id) {
    if (id == null || !id.matches("\\d{1,9}")) {
      return Optional.empty();
    }
    return jdbc.sql("SELECT id, name, wallet_va FROM bank.customers WHERE id = :id")
        .param("id", Integer.parseInt(id))
        .query((rs, n) -> new Customer(rs.getInt("id"), rs.getString("name"), rs.getString("wallet_va")))
        .optional();
  }
}
