-- nexxo-fp: 712aa392
-- The bank's own customers, seeded for the demo. The bank page has no login: a "Signed in as" dropdown picks one
-- (or Guest). A customer's saved payee is their wallet's virtual account (they typed it once, as in online banking).
CREATE TABLE bank.customers (
  id        int PRIMARY KEY,
  name      varchar(80) NOT NULL,
  wallet_va varchar(20)
);

INSERT INTO bank.customers (id, name, wallet_va) VALUES
  (1, 'Alice Nguyen', '9704000000000001'),
  (2, 'Bob Smith',    '9704000000000002'),
  (3, 'Sam Seller',   '9704000000000003');

-- Who sent a transfer (NULL: a guest, or the opening balances).
ALTER TABLE bank.transfers ADD COLUMN customer_id int REFERENCES bank.customers (id);
CREATE INDEX transfers_customer ON bank.transfers (customer_id, created_at DESC);
