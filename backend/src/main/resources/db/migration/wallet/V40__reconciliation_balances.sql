-- nexxo-fp: 29bc0e6c
-- Reconciliation: keep the two balances compared by check (3) on the run, so the dashboard can show them,
-- and index the columns the admin timeline looks items up by.
ALTER TABLE reconciliation_runs
  ADD COLUMN bank_closing_minor      bigint,  -- bank statement closing balance for the business date
  ADD COLUMN wallet_settlement_minor bigint;  -- wallet view of the same balance (-BANK_SETTLEMENT at end of day)

CREATE INDEX reconciliation_items_bank_reference ON reconciliation_items (bank_reference);
CREATE INDEX reconciliation_items_journal_entry ON reconciliation_items (journal_entry_id);
CREATE INDEX reconciliation_runs_started ON reconciliation_runs (started_at DESC, id DESC);
