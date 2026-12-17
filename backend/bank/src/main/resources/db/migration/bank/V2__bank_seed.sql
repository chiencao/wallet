-- nexxo-fp: 872858f8
-- The opening deposits that match wallet/V2__wallet_seed.sql (same references, amounts and day).
INSERT INTO transfers (reference, va_number, amount_minor, direction, created_at, webhook_status, webhook_attempts) VALUES
  ('BNK-SEED-000001', '9704000000000001', 10000, 'IN',
   (date_trunc('day', now() AT TIME ZONE 'UTC') - interval '12 hours') AT TIME ZONE 'UTC', 'DELIVERED', 1),
  ('BNK-SEED-000002', '9704000000000002', 10000, 'IN',
   (date_trunc('day', now() AT TIME ZONE 'UTC') - interval '11 hours') AT TIME ZONE 'UTC', 'DELIVERED', 1);
