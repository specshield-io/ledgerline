-- Ledgerline V8: reconciliation source records (ADR 0007, D6 and D7).
-- What MockPay's synthetic settlement file and the synthetic bank statement said, stored as received. Amounts are
-- signed bigint cents here (source records, not journal lines), except where a CHECK says otherwise.
-- Every date column (business_date, expected_arrival_date, available_on, as_of_date, value_date) is a UTC calendar
-- date, an explicit exception to the "no zone-less timestamps" rule recorded in ADR 0007, D5.

CREATE TABLE settlement_files (
    id                     uuid         PRIMARY KEY,
    processor_account_id   varchar(32)  NOT NULL,
    business_date          date         NOT NULL,
    file_name              varchar(128) NOT NULL,
    row_count              int          NOT NULL,
    starting_balance_minor bigint       NOT NULL,
    activity_minor         bigint       NOT NULL,
    payouts_minor          bigint       NOT NULL,
    ending_balance_minor   bigint       NOT NULL,
    raw_sha256             char(64)     NOT NULL UNIQUE,
    raw_content            text         NOT NULL,
    balance_content        text         NOT NULL,
    received_at            timestamptz  NOT NULL,
    CONSTRAINT settlement_files_balance_identity
        CHECK (starting_balance_minor + activity_minor - payouts_minor = ending_balance_minor)
);

CREATE INDEX settlement_files_account_date_idx ON settlement_files (processor_account_id, business_date);

CREATE TABLE settlement_payouts (
    payout_id             varchar(64) PRIMARY KEY,
    file_id               uuid        NOT NULL REFERENCES settlement_files (id),
    processor_account_id  varchar(32) NOT NULL,
    effective_at          timestamptz NOT NULL,
    expected_arrival_date date        NOT NULL,
    amount_minor          bigint      NOT NULL CHECK (amount_minor > 0),
    status                varchar(16) NOT NULL CHECK (status IN ('PAID', 'FAILED')),
    trace_id              varchar(32) NULL,
    reference_token       varchar(16) NOT NULL,
    descriptor            varchar(10) NOT NULL
);

CREATE INDEX settlement_payouts_account_idx ON settlement_payouts (processor_account_id);
CREATE INDEX settlement_payouts_reference_idx ON settlement_payouts (reference_token);

CREATE TABLE settlement_lines (
    id                     bigserial    PRIMARY KEY,
    file_id                uuid         NOT NULL REFERENCES settlement_files (id),
    line_no                int          NOT NULL,
    -- Deliberately not unique: a duplicated balance transaction is a reconciliation break to detect, not reject.
    balance_transaction_id varchar(64)  NOT NULL,
    payout_id              varchar(64)  NULL,
    related_payout_id      varchar(64)  NULL,
    reporting_category     varchar(24)  NOT NULL
        CHECK (reporting_category IN ('charge', 'refund', 'dispute', 'fee', 'payout', 'payout_reversal')),
    payment_id             varchar(64)  NULL,
    -- No foreign key: processor data can name orders we do not know.
    order_id               uuid         NULL,
    currency               varchar(3)   NOT NULL CHECK (currency = 'USD'),
    gross_minor            bigint       NOT NULL,
    fee_minor              bigint       NOT NULL,
    net_minor              bigint       NOT NULL,
    created_at             timestamptz  NOT NULL,
    available_on           date         NOT NULL,
    description            varchar(256) NOT NULL,
    CONSTRAINT settlement_lines_file_line_unique UNIQUE (file_id, line_no),
    CONSTRAINT settlement_lines_net CHECK (net_minor = gross_minor - fee_minor)
);

CREATE INDEX settlement_lines_payment_idx ON settlement_lines (payment_id);
CREATE INDEX settlement_lines_payout_idx ON settlement_lines (payout_id);

CREATE TABLE bank_statements (
    id                   uuid         PRIMARY KEY,
    processor_account_id varchar(32)  NOT NULL,
    format               varchar(8)   NOT NULL CHECK (format IN ('BAI2', 'CSV')),
    file_name            varchar(128) NOT NULL,
    account_ref          varchar(34)  NOT NULL,
    as_of_date           date         NOT NULL,
    group_status         smallint     NULL CHECK (group_status BETWEEN 1 AND 4),
    as_of_modifier       smallint     NULL CHECK (as_of_modifier BETWEEN 1 AND 4),
    opening_ledger_minor bigint       NOT NULL,
    closing_ledger_minor bigint       NOT NULL,
    raw_sha256           char(64)     NOT NULL UNIQUE,
    raw_content          text         NOT NULL,
    received_at          timestamptz  NOT NULL,
    superseded_by        uuid         NULL REFERENCES bank_statements (id)
);

CREATE INDEX bank_statements_account_date_idx ON bank_statements (processor_account_id, as_of_date);

CREATE TABLE bank_statement_lines (
    id           bigserial    PRIMARY KEY,
    statement_id uuid         NOT NULL REFERENCES bank_statements (id),
    line_no      int          NOT NULL,
    type_code    varchar(3)   NOT NULL,
    direction    char(1)      NOT NULL CHECK (direction IN ('C', 'D')),
    amount_minor bigint       NOT NULL CHECK (amount_minor > 0),
    value_date   date         NOT NULL,
    bank_ref     varchar(16)  NOT NULL,
    customer_ref varchar(16)  NULL,
    text         varchar(360) NOT NULL,
    CONSTRAINT bank_statement_lines_statement_line_unique UNIQUE (statement_id, line_no)
);
