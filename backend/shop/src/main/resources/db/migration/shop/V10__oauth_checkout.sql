-- nexxo-fp: 8ba7d99a
-- "Pay with Wallet" is OAuth (authorization code + PKCE): each checkout keeps its state (matches the wallet's redirect
-- back to the order) and its PKCE code_verifier (proves to the wallet that this shop started the request).
ALTER TABLE orders ADD COLUMN oauth_state varchar(64) UNIQUE;
ALTER TABLE orders ADD COLUMN code_verifier varchar(128);
