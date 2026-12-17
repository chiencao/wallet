-- nexxo-fp: 80d96ac0
-- The email a shop customer gave the shop. Sent to the wallet only as a login_hint (pre-fills the wallet's sign-in);
-- the customer may still pay with any wallet account.
ALTER TABLE shop.customers ADD COLUMN email varchar(254);
UPDATE shop.customers SET email = 'alice@demo.local' WHERE id = 1;
UPDATE shop.customers SET email = 'bob@demo.local' WHERE id = 2;
