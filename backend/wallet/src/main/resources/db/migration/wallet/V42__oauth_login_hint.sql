-- nexxo-fp: 75efbaa3
-- OIDC-style login_hint: a client may suggest who is signing in (an email); the wallet's sign-in page pre-fills it.
-- Only a hint: the user can sign in with any account.
ALTER TABLE oauth_requests ADD COLUMN login_hint varchar(254);
