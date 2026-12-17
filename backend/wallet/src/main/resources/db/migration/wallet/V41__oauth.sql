-- nexxo-fp: f3694d36
-- OAuth 2 authorization server (docs/design.md §3): authorization code + PKCE for the wallet's own web app and for
-- merchants ("Pay with Wallet"). Codes, tokens and session ids are stored only as SHA-256 hashes.

-- A merchant is an OAuth client: client_id + the SHA-256 of its client secret (the former API key column) and one
-- registered redirect URI, matched exactly.
ALTER TABLE merchants RENAME COLUMN api_key_hash TO client_secret_hash;
ALTER TABLE merchants ADD COLUMN client_id varchar(64) UNIQUE;
ALTER TABLE merchants ADD COLUMN redirect_uri varchar(300);
UPDATE merchants SET client_id = 'gadgethub', redirect_uri = allowed_return_url_prefix || 'return'
WHERE id = '20000000-0000-0000-0000-000000000001';
ALTER TABLE merchants ALTER COLUMN client_id SET NOT NULL;
ALTER TABLE merchants ALTER COLUMN redirect_uri SET NOT NULL;

-- One authorization request, from /oauth2/authorize (wallet web app) or /oauth2/par (merchants), until its code is
-- redeemed. A merchant request carries the payment it asks the user to approve.
CREATE TABLE oauth_requests (
  id                uuid PRIMARY KEY,
  client_id         varchar(64)  NOT NULL,
  redirect_uri      varchar(500) NOT NULL,
  scope             varchar(100) NOT NULL,
  state             varchar(200) NOT NULL,
  code_challenge    varchar(128) NOT NULL,
  payment_intent_id uuid UNIQUE REFERENCES payment_intents (id),
  status            varchar(10)  NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'APPROVED', 'DENIED')),
  user_id           uuid REFERENCES users (id),
  code_hash         char(64) UNIQUE,
  code_expires_at   timestamptz,
  code_used_at      timestamptz,
  expires_at        timestamptz  NOT NULL,
  created_at        timestamptz  NOT NULL DEFAULT now(),
  CONSTRAINT oauth_requests_approved CHECK (status <> 'APPROVED' OR (user_id IS NOT NULL AND code_hash IS NOT NULL))
);
CREATE INDEX oauth_requests_expires ON oauth_requests (expires_at);

-- Access tokens a merchant gets for one approved payment (opaque, short-lived).
CREATE TABLE oauth_access_tokens (
  token_hash char(64) PRIMARY KEY,
  request_id uuid        NOT NULL REFERENCES oauth_requests (id),
  expires_at timestamptz NOT NULL,
  revoked_at timestamptz,
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX oauth_access_tokens_request ON oauth_access_tokens (request_id);

-- The authorization server's own sign-in session (cookie wallet_sso): lets a signed-in user approve a request
-- without typing the password again. Ended by logout.
CREATE TABLE sso_sessions (
  token_hash char(64) PRIMARY KEY,
  user_id    uuid        NOT NULL REFERENCES users (id),
  expires_at timestamptz NOT NULL,
  revoked_at timestamptz,
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX sso_sessions_user ON sso_sessions (user_id);
