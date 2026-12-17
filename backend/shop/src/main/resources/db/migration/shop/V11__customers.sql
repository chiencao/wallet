-- nexxo-fp: ec486617
-- The shop's own customers, seeded for the demo. The shop has no login: a "Shopping as" dropdown picks one (or Guest).
-- Paying still means signing in at the wallet: the shop never knows the customer's wallet account.
CREATE TABLE shop.customers (
  id   int PRIMARY KEY,
  name varchar(80) NOT NULL
);

INSERT INTO shop.customers (id, name) VALUES
  (1, 'Alice Nguyen'),
  (2, 'Bob Smith');

-- Who placed an order (NULL: a guest).
ALTER TABLE shop.orders ADD COLUMN customer_id int REFERENCES shop.customers (id);
