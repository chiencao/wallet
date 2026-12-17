-- nexxo-fp: f73f4980
-- What the wallet answered to the last webhook attempt for a transfer ("HTTP 200 CREDITED", "no answer: ..."),
-- shown on the bank page so the server-to-server call is visible.
ALTER TABLE bank.transfers ADD COLUMN webhook_last_answer varchar(120);
