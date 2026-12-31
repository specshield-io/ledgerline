-- Ledgerline V9: reconciliation runs, their matches and their breaks (ADR 0007, D7 to D10).
-- *_minor columns are bigint cents; ledger_effects maps an account code to signed, debit-positive cents.
-- expected_by is a UTC calendar date (ADR 0007, D5); every other time is timestamptz.

CREATE TABLE recon_runs (
    id                   uuid         PRIMARY KEY,
    scenario             varchar(48)  NULL,
    processor_account_id varchar(32)  NOT NULL,
    business_date        date         NOT NULL,
    status               varchar(16)  NOT NULL CHECK (status IN ('RUNNING', 'COMPLETED', 'FAILED')),
    started_at           timestamptz  NOT NULL,
    finished_at          timestamptz  NULL,
    triggered_by         varchar(128) NOT NULL,
    settlement_file_id   uuid         NULL REFERENCES settlement_files (id),
    bank_statement_id    uuid         NULL REFERENCES bank_statements (id),
    stats                jsonb        NOT NULL DEFAULT '{}',
    failure_detail       varchar(500) NULL,
    prepared_by          varchar(128) NULL,
    prepared_at          timestamptz  NULL,
    reviewed_by          varchar(128) NULL,
    reviewed_at          timestamptz  NULL,
    report_markdown      text         NULL,
    report_sha256        char(64)     NULL
);

CREATE INDEX recon_runs_started_idx ON recon_runs (started_at DESC);

CREATE TABLE recon_matches (
    id                   bigserial    PRIMARY KEY,
    run_id               uuid         NOT NULL REFERENCES recon_runs (id),
    layer                varchar(2)   NOT NULL CHECK (layer IN ('L1', 'L2', 'L3')),
    rule_id              varchar(8)   NOT NULL CHECK (rule_id IN ('R1', 'R2', 'R3', 'R4', 'MANUAL')),
    journal_entry_id     uuid         NULL REFERENCES journal_entries (id),
    settlement_line_id   bigint       NULL REFERENCES settlement_lines (id),
    settlement_payout_id varchar(64)  NULL REFERENCES settlement_payouts (payout_id),
    bank_line_id         bigint       NULL REFERENCES bank_statement_lines (id),
    amount_minor         bigint       NOT NULL,
    score                smallint     NOT NULL CHECK (score BETWEEN 0 AND 100),
    explanation          jsonb        NOT NULL,
    matched_at           timestamptz  NOT NULL,
    matched_by           varchar(128) NOT NULL
);

CREATE INDEX recon_matches_run_idx ON recon_matches (run_id);

CREATE TABLE recon_breaks (
    id                  bigserial    PRIMARY KEY,
    run_id              uuid         NOT NULL REFERENCES recon_runs (id),
    layer               varchar(2)   NOT NULL CHECK (layer IN ('L1', 'L2', 'L3')),
    break_type          varchar(40)  NOT NULL CHECK (break_type IN (
        'MISSING_IN_LEDGER', 'MISSING_AT_PROCESSOR', 'AMOUNT_MISMATCH', 'FEE_MISMATCH', 'REFUND_NOT_BOOKED',
        'DISPUTE_NOT_BOOKED', 'PAYOUT_REVERSAL_NOT_BOOKED', 'DUPLICATE_SETTLEMENT_LINE', 'PAYOUT_NETTING_DIFFERENCE',
        'PAYOUT_IN_TRANSIT', 'PAYOUT_OVERDUE', 'PAYOUT_AMOUNT_MISMATCH', 'AMBIGUOUS_MATCH', 'UNEXPECTED_BANK_CREDIT',
        'UNEXPECTED_BANK_DEBIT', 'CLEARING_NOT_EXPLAINED', 'CASH_VARIANCE', 'SUSPENSE_AGED')),
    severity            varchar(4)   NOT NULL CHECK (severity IN ('SEV1', 'SEV2', 'SEV3', 'SEV4')),
    status              varchar(24)  NOT NULL CHECK (status IN (
        'OPEN', 'IN_TRANSIT', 'INVESTIGATING', 'PENDING_APPROVAL', 'RESOLVED', 'AUTO_CLEARED', 'WRITTEN_OFF')),
    owner_team          varchar(16)  NOT NULL CHECK (owner_team IN ('PAYMENTS_OPS', 'ENGINEERING', 'ACCOUNTING', 'RISK')),
    order_id            uuid         NULL,
    payment_id          varchar(64)  NULL,
    payout_id           varchar(64)  NULL,
    journal_entry_id    uuid         NULL REFERENCES journal_entries (id),
    settlement_line_id  bigint       NULL REFERENCES settlement_lines (id),
    bank_line_id        bigint       NULL REFERENCES bank_statement_lines (id),
    expected_minor      bigint       NULL,
    actual_minor        bigint       NULL,
    ledger_effects      jsonb        NOT NULL DEFAULT '{}',
    opened_at           timestamptz  NOT NULL,
    expected_by         date         NULL,
    sla_due_at          timestamptz  NOT NULL,
    suggested_action    varchar(64)  NULL,
    candidates          jsonb        NOT NULL DEFAULT '[]',
    rules_tried         jsonb        NOT NULL DEFAULT '[]',
    resolution_code     varchar(24)  NULL CHECK (resolution_code IN (
        'MATCHED_MANUALLY', 'MATCHED_LATE', 'BOOKED_ADJUSTMENT', 'WRITE_OFF', 'PSP_ERROR_CLAIMED', 'BANK_ERROR_CLAIMED',
        'DUPLICATE_IGNORED')),
    resolution_note     varchar(500) NULL,
    proposed_by         varchar(128) NULL,
    proposed_at         timestamptz  NULL,
    approved_by         varchar(128) NULL,
    approved_at         timestamptz  NULL,
    resolved_at         timestamptz  NULL,
    adjustment_entry_id uuid         NULL REFERENCES journal_entries (id),
    version             bigint       NOT NULL DEFAULT 0
);

CREATE INDEX recon_breaks_run_status_idx ON recon_breaks (run_id, status);
CREATE INDEX recon_breaks_status_opened_idx ON recon_breaks (status, opened_at);
CREATE INDEX recon_breaks_payout_idx ON recon_breaks (payout_id);

CREATE TABLE recon_break_events (
    id          bigserial    PRIMARY KEY,
    break_id    bigint       NOT NULL REFERENCES recon_breaks (id),
    event       varchar(24)  NOT NULL CHECK (event IN (
        'OPENED', 'ASSIGNED', 'PROPOSED', 'APPROVED', 'REJECTED', 'AUTO_CLEARED', 'ESCALATED', 'COMMENTED')),
    from_status varchar(24)  NULL,
    to_status   varchar(24)  NOT NULL,
    actor       varchar(128) NOT NULL,
    note        varchar(500) NULL,
    created_at  timestamptz  NOT NULL
);

CREATE INDEX recon_break_events_break_created_idx ON recon_break_events (break_id, created_at);
