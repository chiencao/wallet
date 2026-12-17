-- nexxo-fp: 91d03bf4
-- Demo data. Placeholders are filled by FlywayConfig from configuration:
--   ${demoPasswordHash}     Argon2id hash of app.demo.password
--   ${merchantApiKeyHash}   SHA-256 hex of app.shop.merchant-api-key
--   ${shopReturnUrlPrefix}  app.base-url + '/shop/'
-- Starting balances are BANK_DEPOSIT entries dated yesterday (UTC) whose references also exist in bank.transfers
-- (bank/V2__bank_seed.sql), so the first reconciliation run is clean.

INSERT INTO users (id, email, display_name, password_hash, role) VALUES
  ('00000000-0000-0000-0000-000000000001', 'admin@demo.local',  'Ada Admin',   '${demoPasswordHash}', 'ADMIN'),
  ('00000000-0000-0000-0000-000000000002', 'alice@demo.local',  'Alice Nguyen', '${demoPasswordHash}', 'USER'),
  ('00000000-0000-0000-0000-000000000003', 'bob@demo.local',    'Bob Smith',    '${demoPasswordHash}', 'USER'),
  ('00000000-0000-0000-0000-000000000004', 'seller@demo.local', 'Sam Seller',   '${demoPasswordHash}', 'USER');

INSERT INTO accounts (id, user_id, type, code, va_number, balance_minor, version) VALUES
  ('10000000-0000-0000-0000-000000000000', NULL, 'BANK_SETTLEMENT', 'BANK_SETTLEMENT_USD', NULL, -20000, 2),
  ('10000000-0000-0000-0000-000000000002', '00000000-0000-0000-0000-000000000002', 'USER_WALLET', NULL, '9704000000000001', 10000, 1),
  ('10000000-0000-0000-0000-000000000003', '00000000-0000-0000-0000-000000000003', 'USER_WALLET', NULL, '9704000000000002', 10000, 1),
  ('10000000-0000-0000-0000-000000000004', '00000000-0000-0000-0000-000000000004', 'USER_WALLET', NULL, '9704000000000003', 0, 0);

INSERT INTO merchants (id, name, seller_user_id, api_key_hash, allowed_return_url_prefix) VALUES
  ('20000000-0000-0000-0000-000000000001', 'Gadget Hub', '00000000-0000-0000-0000-000000000004',
   '${merchantApiKeyHash}', '${shopReturnUrlPrefix}');

INSERT INTO journal_entries (id, type, external_ref, memo, created_at) VALUES
  ('30000000-0000-0000-0000-000000000001', 'BANK_DEPOSIT', 'BNK-SEED-000001', 'Bank top-up',
   (date_trunc('day', now() AT TIME ZONE 'UTC') - interval '12 hours') AT TIME ZONE 'UTC'),
  ('30000000-0000-0000-0000-000000000002', 'BANK_DEPOSIT', 'BNK-SEED-000002', 'Bank top-up',
   (date_trunc('day', now() AT TIME ZONE 'UTC') - interval '11 hours') AT TIME ZONE 'UTC');

INSERT INTO postings (journal_entry_id, account_id, amount_minor, balance_after_minor, created_at) VALUES
  ('30000000-0000-0000-0000-000000000001', '10000000-0000-0000-0000-000000000000', -10000, -10000,
   (date_trunc('day', now() AT TIME ZONE 'UTC') - interval '12 hours') AT TIME ZONE 'UTC'),
  ('30000000-0000-0000-0000-000000000001', '10000000-0000-0000-0000-000000000002',  10000,  10000,
   (date_trunc('day', now() AT TIME ZONE 'UTC') - interval '12 hours') AT TIME ZONE 'UTC'),
  ('30000000-0000-0000-0000-000000000002', '10000000-0000-0000-0000-000000000000', -10000, -20000,
   (date_trunc('day', now() AT TIME ZONE 'UTC') - interval '11 hours') AT TIME ZONE 'UTC'),
  ('30000000-0000-0000-0000-000000000002', '10000000-0000-0000-0000-000000000003',  10000,  10000,
   (date_trunc('day', now() AT TIME ZONE 'UTC') - interval '11 hours') AT TIME ZONE 'UTC');

INSERT INTO audit_events (actor_type, type, details) VALUES
  ('SYSTEM', 'SEED', '{"note": "demo users, wallets, merchant and opening deposits"}');
