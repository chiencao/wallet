-- nexxo-fp: f7f71373
-- Wallet schema: users, double-entry ledger, auth tokens, merchant payments, bank webhooks,
-- reconciliation, audit. Money is always BIGINT cents (USD). See docs/design.md §4–§5.

-- ---------------------------------------------------------------- helpers
CREATE FUNCTION forbid_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'table % is append-only (% not allowed)', TG_TABLE_NAME, TG_OP
    USING ERRCODE = 'integrity_constraint_violation';
END $$;

-- ---------------------------------------------------------------- users
CREATE TABLE users (
  id                 uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  email              varchar(254) NOT NULL UNIQUE CHECK (email = lower(email)),
  display_name       varchar(60)  NOT NULL,
  password_hash      varchar(200) NOT NULL,
  role               varchar(10)  NOT NULL CHECK (role IN ('USER', 'ADMIN')),
  failed_login_count int          NOT NULL DEFAULT 0,
  locked_until       timestamptz,
  created_at         timestamptz  NOT NULL DEFAULT now()
);

-- ---------------------------------------------------------------- accounts
CREATE TABLE accounts (
  id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id       uuid REFERENCES users (id),
  type          varchar(20) NOT NULL CHECK (type IN ('USER_WALLET', 'BANK_SETTLEMENT')),
  code          varchar(40) UNIQUE,
  va_number     varchar(20) UNIQUE,
  currency      char(3)     NOT NULL DEFAULT 'USD' CHECK (currency = 'USD'),
  balance_minor bigint      NOT NULL DEFAULT 0,
  version       bigint      NOT NULL DEFAULT 0,
  created_at    timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT accounts_wallet_non_negative CHECK (type <> 'USER_WALLET' OR balance_minor >= 0),
  CONSTRAINT accounts_wallet_has_user     CHECK ((type = 'USER_WALLET') = (user_id IS NOT NULL)),
  CONSTRAINT accounts_wallet_has_va       CHECK ((type = 'USER_WALLET') = (va_number IS NOT NULL)),
  CONSTRAINT accounts_one_wallet_per_user UNIQUE (user_id, currency)
);

-- Virtual account numbers for new sign-ups: 9704 + 12 digits.
CREATE SEQUENCE va_number_seq START WITH 1000;

-- ---------------------------------------------------------------- merchants & payment intents
CREATE TABLE merchants (
  id                        uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  name                      varchar(80)  NOT NULL,
  seller_user_id            uuid         NOT NULL REFERENCES users (id),
  api_key_hash              char(64)     NOT NULL UNIQUE,
  allowed_return_url_prefix varchar(300) NOT NULL,
  created_at                timestamptz  NOT NULL DEFAULT now()
);

CREATE TABLE payment_intents (
  id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  merchant_id      uuid         NOT NULL REFERENCES merchants (id),
  order_ref        varchar(64)  NOT NULL,
  amount_minor     bigint       NOT NULL CHECK (amount_minor > 0),
  currency         char(3)      NOT NULL DEFAULT 'USD' CHECK (currency = 'USD'),
  status           varchar(12)  NOT NULL DEFAULT 'CREATED' CHECK (status IN ('CREATED', 'SUCCEEDED', 'EXPIRED')),
  return_url       varchar(500) NOT NULL,
  idempotency_key  uuid         NOT NULL,
  request_hash     varchar(64)  NOT NULL,
  customer_user_id uuid REFERENCES users (id),
  journal_entry_id uuid,
  expires_at       timestamptz  NOT NULL,
  created_at       timestamptz  NOT NULL DEFAULT now(),
  updated_at       timestamptz  NOT NULL DEFAULT now(),
  CONSTRAINT payment_intents_idempotency UNIQUE (merchant_id, idempotency_key)
);

-- ---------------------------------------------------------------- ledger
CREATE TABLE journal_entries (
  id                uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  type              varchar(20) NOT NULL CHECK (type IN ('TRANSFER', 'BANK_DEPOSIT', 'PAYMENT', 'ADJUSTMENT')),
  initiated_by      uuid REFERENCES users (id),
  idempotency_key   uuid,
  request_hash      varchar(64),
  external_ref      varchar(64) UNIQUE,
  payment_intent_id uuid UNIQUE REFERENCES payment_intents (id),
  memo              varchar(140),
  created_at        timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT journal_idempotency UNIQUE (initiated_by, idempotency_key),
  CONSTRAINT journal_idempotency_pair CHECK ((idempotency_key IS NULL) = (request_hash IS NULL))
);
CREATE INDEX journal_entries_created_at ON journal_entries (created_at);

ALTER TABLE payment_intents
  ADD CONSTRAINT payment_intents_journal_fk FOREIGN KEY (journal_entry_id) REFERENCES journal_entries (id);

CREATE TABLE postings (
  id                  bigserial PRIMARY KEY,
  journal_entry_id    uuid        NOT NULL REFERENCES journal_entries (id),
  account_id          uuid        NOT NULL REFERENCES accounts (id),
  amount_minor        bigint      NOT NULL CHECK (amount_minor <> 0),
  currency            char(3)     NOT NULL DEFAULT 'USD' CHECK (currency = 'USD'),
  balance_after_minor bigint      NOT NULL,
  created_at          timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX postings_account_history ON postings (account_id, created_at DESC, id DESC);
CREATE INDEX postings_journal_entry ON postings (journal_entry_id);

-- Double entry: at commit, the postings of every journal entry must sum to 0 and number at least 2.
CREATE FUNCTION check_journal_balanced() RETURNS trigger LANGUAGE plpgsql SET search_path = wallet AS $$
DECLARE
  total bigint;
  lines int;
BEGIN
  SELECT coalesce(sum(amount_minor), 0), count(*) INTO total, lines
    FROM wallet.postings WHERE journal_entry_id = NEW.journal_entry_id;
  IF total <> 0 OR lines < 2 THEN
    RAISE EXCEPTION 'journal entry % is not balanced (sum %, lines %)', NEW.journal_entry_id, total, lines
      USING ERRCODE = 'integrity_constraint_violation';
  END IF;
  RETURN NULL;
END $$;

CREATE CONSTRAINT TRIGGER postings_balanced
  AFTER INSERT ON postings DEFERRABLE INITIALLY DEFERRED
  FOR EACH ROW EXECUTE FUNCTION check_journal_balanced();

CREATE TRIGGER journal_entries_append_only BEFORE UPDATE OR DELETE ON journal_entries
  FOR EACH ROW EXECUTE FUNCTION forbid_change();
CREATE TRIGGER journal_entries_no_truncate BEFORE TRUNCATE ON journal_entries
  FOR EACH STATEMENT EXECUTE FUNCTION forbid_change();
CREATE TRIGGER postings_append_only BEFORE UPDATE OR DELETE ON postings
  FOR EACH ROW EXECUTE FUNCTION forbid_change();
CREATE TRIGGER postings_no_truncate BEFORE TRUNCATE ON postings
  FOR EACH STATEMENT EXECUTE FUNCTION forbid_change();

-- ---------------------------------------------------------------- auth tokens
CREATE TABLE refresh_tokens (
  id         uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id    uuid        NOT NULL REFERENCES users (id),
  family_id  uuid        NOT NULL,
  token_hash char(64)    NOT NULL UNIQUE,
  expires_at timestamptz NOT NULL,
  rotated_at timestamptz,
  revoked_at timestamptz,
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX refresh_tokens_family ON refresh_tokens (family_id);

CREATE TABLE revoked_tokens (
  jti        varchar(64) PRIMARY KEY,
  user_id    uuid        NOT NULL,
  expires_at timestamptz NOT NULL,
  revoked_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX revoked_tokens_expires ON revoked_tokens (expires_at);

-- ---------------------------------------------------------------- bank webhooks (raw, append-only)
CREATE TABLE bank_webhook_events (
  id               bigserial PRIMARY KEY,
  event_id         varchar(64) UNIQUE,
  type             varchar(40),
  bank_reference   varchar(64),
  va_number        varchar(20),
  amount_minor     bigint,
  raw_body         text        NOT NULL,
  signature_valid  boolean     NOT NULL,
  received_at      timestamptz NOT NULL DEFAULT now(),
  journal_entry_id uuid REFERENCES journal_entries (id)
);
CREATE INDEX bank_webhook_events_reference ON bank_webhook_events (bank_reference);
CREATE TRIGGER bank_webhook_events_append_only BEFORE UPDATE OR DELETE ON bank_webhook_events
  FOR EACH ROW EXECUTE FUNCTION forbid_change();

-- ---------------------------------------------------------------- reconciliation
CREATE TABLE reconciliation_runs (
  id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  business_date date        NOT NULL,
  trigger       varchar(10) NOT NULL CHECK (trigger IN ('SCHEDULED', 'EXTERNAL', 'MANUAL')),
  status        varchar(10) NOT NULL CHECK (status IN ('RUNNING', 'CLEAN', 'ISSUES', 'FAILED')),
  superseded    boolean     NOT NULL DEFAULT false,
  started_at    timestamptz NOT NULL DEFAULT now(),
  finished_at   timestamptz,
  matched_count int         NOT NULL DEFAULT 0,
  issue_count   int         NOT NULL DEFAULT 0,
  ledger_ok     boolean,
  balance_ok    boolean,
  error         text
);
CREATE UNIQUE INDEX reconciliation_runs_one_active_per_day ON reconciliation_runs (business_date) WHERE NOT superseded;

CREATE TABLE reconciliation_items (
  id                  bigserial PRIMARY KEY,
  run_id              uuid        NOT NULL REFERENCES reconciliation_runs (id),
  kind                varchar(20) NOT NULL CHECK (kind IN ('MISSING_IN_WALLET', 'MISSING_IN_BANK', 'AMOUNT_MISMATCH',
                                                           'LEDGER_IMBALANCE', 'BALANCE_MISMATCH')),
  bank_reference      varchar(64),
  journal_entry_id    uuid REFERENCES journal_entries (id),
  bank_amount_minor   bigint,
  wallet_amount_minor bigint,
  details             text,
  status              varchar(10) NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'RESOLVED')),
  resolution_note     varchar(500),
  resolved_by         uuid REFERENCES users (id),
  resolved_at         timestamptz
);
CREATE INDEX reconciliation_items_run ON reconciliation_items (run_id);

-- ---------------------------------------------------------------- audit (append-only)
CREATE TABLE audit_events (
  id            bigserial PRIMARY KEY,
  actor_user_id uuid,
  actor_type    varchar(10) NOT NULL CHECK (actor_type IN ('USER', 'ADMIN', 'MERCHANT', 'BANK', 'SYSTEM', 'ANONYMOUS')),
  type          varchar(40) NOT NULL,
  ip            varchar(45),
  user_agent    varchar(300),
  details       jsonb       NOT NULL DEFAULT '{}'::jsonb,
  created_at    timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX audit_events_actor ON audit_events (actor_user_id, created_at DESC);
CREATE INDEX audit_events_details ON audit_events USING gin (details);
CREATE TRIGGER audit_events_append_only BEFORE UPDATE OR DELETE ON audit_events
  FOR EACH ROW EXECUTE FUNCTION forbid_change();

-- ---------------------------------------------------------------- ShedLock (single-instance jobs)
CREATE TABLE shedlock (
  name       varchar(64)  PRIMARY KEY,
  lock_until timestamptz  NOT NULL,
  locked_at  timestamptz  NOT NULL,
  locked_by  varchar(255) NOT NULL
);
