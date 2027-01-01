-- Ledgerline V7: double-entry ledger (ADR 0007, D2 to D4).
-- A synthetic chart of accounts, journal entries and their lines. Line amounts are positive bigint cents with a side
-- (D or C), because domain.Money rejects negatives. Every entry must balance at commit, and the journal is append-only:
-- a correction is a new REVERSAL entry, never an edit.

CREATE TABLE ledger_accounts (
    code         varchar(8)  PRIMARY KEY,
    name         varchar(64) NOT NULL,
    account_type varchar(16) NOT NULL
        CHECK (account_type IN ('ASSET', 'LIABILITY', 'EQUITY', 'REVENUE', 'EXPENSE')),
    normal_side  char(1)     NOT NULL CHECK (normal_side IN ('D', 'C')),
    is_clearing  boolean     NOT NULL DEFAULT false
);

-- Reference data. The demo reset and the tests never truncate this table.
INSERT INTO ledger_accounts (code, name, account_type, normal_side, is_clearing) VALUES
    ('1000', 'Cash - Operating Bank (synthetic)',        'ASSET',   'D', false),
    ('1010', 'Cash in Transit - MockPay Payouts',        'ASSET',   'D', true),
    ('1100', 'Processor Receivable - MockPay',           'ASSET',   'D', true),
    ('1900', 'Suspense - Unidentified Receipts',         'ASSET',   'D', true),
    ('3000', 'Opening Balance Equity',                   'EQUITY',  'C', false),
    ('4000', 'Sales Revenue',                            'REVENUE', 'C', false),
    ('4900', 'Refunds and Chargebacks (contra-revenue)', 'REVENUE', 'D', false),
    ('6000', 'Processor Fees',                           'EXPENSE', 'D', false),
    ('6010', 'Dispute Fees',                             'EXPENSE', 'D', false),
    ('6020', 'Bank Fees',                                'EXPENSE', 'D', false),
    ('6900', 'Reconciliation Write-offs',                'EXPENSE', 'D', false);

CREATE TABLE journal_entries (
    id                   uuid         PRIMARY KEY,
    entry_type           varchar(24)  NOT NULL CHECK (entry_type IN (
        'OPENING_BALANCE', 'CAPTURE', 'REFUND', 'DISPUTE', 'FEE_ADJUSTMENT', 'PAYOUT', 'PAYOUT_REVERSAL',
        'BANK_DEPOSIT', 'BANK_FEE', 'UNIDENTIFIED_RECEIPT', 'WRITE_OFF', 'REVERSAL')),
    source_type          varchar(32)  NOT NULL CHECK (source_type IN (
        'PAYMENT_EVENT', 'DEMO_SEED', 'RECON_SEED', 'PAYOUT_NOTIFICATION', 'SETTLEMENT_PAYOUT', 'BANK_LINE',
        'RECON_BREAK', 'OPENING_BALANCE', 'REVERSAL')),
    source_id            varchar(128) NOT NULL,
    processor_account_id varchar(32)  NOT NULL,
    order_id             uuid         NULL REFERENCES orders (id),
    payment_id           varchar(64)  NULL,
    payout_id            varchar(64)  NULL,
    reverses_entry_id    uuid         NULL REFERENCES journal_entries (id),
    description          varchar(256) NOT NULL,
    effective_at         timestamptz  NOT NULL,
    created_at           timestamptz  NOT NULL,
    created_by           varchar(128) NOT NULL,
    -- Posting is idempotent: the same source (for example one provider event) can never post twice.
    CONSTRAINT journal_entries_source_unique UNIQUE (source_type, source_id)
);

CREATE INDEX journal_entries_account_effective_idx ON journal_entries (processor_account_id, effective_at);
CREATE INDEX journal_entries_order_idx ON journal_entries (order_id);
CREATE INDEX journal_entries_payment_idx ON journal_entries (payment_id);
CREATE INDEX journal_entries_payout_idx ON journal_entries (payout_id);

CREATE TABLE journal_lines (
    id           bigserial  PRIMARY KEY,
    entry_id     uuid       NOT NULL REFERENCES journal_entries (id),
    line_no      smallint   NOT NULL CHECK (line_no >= 1),
    account_code varchar(8) NOT NULL REFERENCES ledger_accounts (code),
    side         char(1)    NOT NULL CHECK (side IN ('D', 'C')),
    amount_minor bigint     NOT NULL CHECK (amount_minor > 0),
    currency     varchar(3) NOT NULL CHECK (currency = 'USD'),
    CONSTRAINT journal_lines_entry_line_unique UNIQUE (entry_id, line_no)
);

CREATE INDEX journal_lines_account_idx ON journal_lines (account_code, entry_id);

-- Balance check at commit. The trigger is deferred, so the service can insert an entry and its lines one statement at
-- a time; at commit every entry touched must have at least 2 lines and equal debit and credit totals. The trigger on
-- journal_entries also catches an entry committed with no lines at all.
CREATE FUNCTION journal_entry_must_balance() RETURNS trigger
    LANGUAGE plpgsql AS $$
DECLARE
    v_entry   uuid;
    v_lines   bigint;
    v_debits  numeric;
    v_credits numeric;
BEGIN
    IF TG_TABLE_NAME = 'journal_entries' THEN
        v_entry := NEW.id;
    ELSE
        v_entry := NEW.entry_id;
    END IF;
    SELECT count(*),
           coalesce(sum(amount_minor) FILTER (WHERE side = 'D'), 0),
           coalesce(sum(amount_minor) FILTER (WHERE side = 'C'), 0)
      INTO v_lines, v_debits, v_credits
      FROM journal_lines
     WHERE entry_id = v_entry;
    IF v_lines < 2 OR v_debits <> v_credits THEN
        RAISE EXCEPTION 'journal entry % is unbalanced', v_entry USING ERRCODE = 'P0001';
    END IF;
    RETURN NULL;
END;
$$;

CREATE CONSTRAINT TRIGGER journal_lines_balanced
    AFTER INSERT ON journal_lines
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION journal_entry_must_balance();

CREATE CONSTRAINT TRIGGER journal_entries_balanced
    AFTER INSERT ON journal_entries
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION journal_entry_must_balance();

-- Append-only: history is never edited or deleted; a correction is a new REVERSAL entry.
-- TRUNCATE does not fire row-level triggers, so the demo reset (JdbcDemoDataStore.truncateDemoTables) and the test
-- resets can still empty these tables. Nothing else may truncate them.
CREATE FUNCTION journal_reject_mutation() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'journal is append-only; post a REVERSAL';
END;
$$;

CREATE TRIGGER journal_entries_append_only
    BEFORE UPDATE OR DELETE ON journal_entries
    FOR EACH ROW EXECUTE FUNCTION journal_reject_mutation();

CREATE TRIGGER journal_lines_append_only
    BEFORE UPDATE OR DELETE ON journal_lines
    FOR EACH ROW EXECUTE FUNCTION journal_reject_mutation();
