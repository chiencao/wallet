-- nexxo-fp: 6f5d65ab
-- Bank simulator schema. Owned by the bank module only; the wallet reads it only through the bank's HTTP API.

CREATE SEQUENCE transfer_ref_seq START WITH 1;

CREATE TABLE transfers (
  id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  reference        varchar(64) NOT NULL UNIQUE,
  va_number        varchar(20) NOT NULL,
  amount_minor     bigint      NOT NULL CHECK (amount_minor > 0),
  currency         char(3)     NOT NULL DEFAULT 'USD' CHECK (currency = 'USD'),
  direction        varchar(3)  NOT NULL DEFAULT 'IN' CHECK (direction IN ('IN', 'OUT')),
  created_at       timestamptz NOT NULL DEFAULT now(),
  webhook_status   varchar(10) NOT NULL DEFAULT 'PENDING'
                   CHECK (webhook_status IN ('PENDING', 'DELIVERED', 'FAILED', 'SUPPRESSED')),
  webhook_attempts int         NOT NULL DEFAULT 0,
  chaos            varchar(10) NOT NULL DEFAULT 'NONE' CHECK (chaos IN ('NONE', 'DROP', 'DUPLICATE'))
);
CREATE INDEX transfers_created_at ON transfers (created_at);

-- private_key_jwt replay protection: a client assertion jti may be used once.
CREATE TABLE used_client_assertions (
  jti        varchar(128) PRIMARY KEY,
  expires_at timestamptz  NOT NULL
);
