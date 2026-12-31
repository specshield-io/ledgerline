---
status: accepted
date: 2026-12-31
decision-makers: SpecShield Labs engineering
---

# ADR 0007: Three-way reconciliation and double-entry ledger

## Context and Problem Statement

Ledgerline proves that a payment is *accepted* safely: a signed webhook goes through the inbox, the order changes
state exactly once, and the merchant is told through the outbox ([ADR 0002](0002-webhook-signature-and-inbox.md),
[ADR 0003](0003-transactional-outbox.md)). It cannot yet prove *where the money went*. Today Ledgerline has:

* **no journal**: an order status says PAID, but no book of accounts records what that payment is worth;
* **no fees**: MockPay never deducts a processing fee, so gross and net are always equal;
* **no settlement batches**: there is no payout that groups a day's activity and sends the net amount to a bank;
* **no bank statement**: nothing tells us what actually arrived in the operating account.

The existing `application.ReconciliationService` compares **status only**. Every 5 minutes it reads MockPay's own
ledger (`mockpay_ledger`, through the `ProviderLedger` port) and records an audit row of kind
`RECONCILIATION_MISMATCH` when a provider status (SUCCEEDED, FAILED) disagrees with the order status. It never
compares amounts, fees, payouts or cash. It **stays unchanged**, because integration test LL-I19 depends on it and
because it answers a different question (did we miss a webhook?).

The new feature demonstrates **three-way reconciliation**: our ledger ↔ the MockPay settlement file ↔ a synthetic
bank statement. Each layer is matched separately (L1 transactions, L2 payouts against bank deposits) and then
proved as a whole (L3 balances), so that every cent is either matched or explained by an open break.

How do we add a double-entry ledger, synthetic settlement and bank files, a matching engine and a break queue to a
service built around webhooks and an outbox, without weakening the guarantees that already exist?

All file formats, fee rules, account numbers and identifiers in this ADR are **synthetic**. They are modelled on
public descriptions of real formats; where a detail is unverified, the ADR says so.

## Decision Drivers

* A state change must never commit without its journal entry, and a journal entry must never be unbalanced.
* History is immutable: corrections are new entries, never edits.
* Money stays `long` minor units in `USD` ([AGENTS.md](../../AGENTS.md#3-architecture-rules-enforced-by-architecturetest-where-possible)
  rule 3), and `domain.Money` stays non-negative.
* The matching engine and break lifecycle are pure, deterministic and unit-testable (PIT ≥ 70 % on `domain` and
  `application`).
* The demo must run the same day reliably: a fixed business date, fixed holidays and generated files.
* Reuse what exists (PostgreSQL, Flyway, the `AuditTrail` port, ShedLock's `LockingTaskExecutor`); add no
  dependency and no infrastructure.
* Every number a report shows must come from a run (the honesty rule, [AGENTS.md](../../AGENTS.md#1-purpose-and-the-honesty-rule)).

## Considered Options

* **When to post:** synchronously, in the webhook transaction · an asynchronous projector reading `audit_log`
* **Line amounts:** positive amount plus a side (D/C) · signed amounts (debit positive)
* **Balance check:** a deferred PostgreSQL constraint trigger plus the domain check · the domain check only
* **Business dates:** SQL `date` (UTC calendar date) · `timestamptz` at midnight UTC
* **Scenario data:** seed a business day directly · drive every item through MockPay's signed webhooks
* **Run serialisation:** `LockingTaskExecutor` with a per-account lock name · `@SchedulerLock` · a PostgreSQL
  advisory lock

## Decision Outcome

Chosen options: **synchronous posting** with an idempotent source key, **positive amounts with a side**, a
**deferred balance trigger plus append-only triggers**, **SQL `date` for business and value dates**, **directly
seeded scenario days**, and **per-account `LockingTaskExecutor` locks**. The decisions are numbered D1 to D15
below; every name they introduce is listed in [Appendix A](#appendix-a-names) and every column in
[Appendix B](#appendix-b-tables-and-columns).

### D1 Ledger posting is synchronous

`application.PaymentEventService` calls `LedgerService.postForTransition(...)` **inside its existing transaction**,
next to `notifications.statusChanged(...)`. The order change, inbox row, audit row, outbox row and journal entry
therefore commit or roll back together.

Posting is idempotent through `UNIQUE (source_type, source_id)` on `journal_entries`, with
`source_type = 'PAYMENT_EVENT'` and `source_id` = the provider event id. A redelivered event is already stopped by
the inbox; the unique key is a second, independent guard.

Considered and rejected: an **asynchronous projector** that reads `audit_log` and posts entries later. It is
weaker, because a state change could commit without its entry, and the gap would look exactly like the
`MISSING_IN_LEDGER` break the demo is meant to catch.

### D2 Chart of accounts

Table `ledger_accounts` (code, name, account_type, normal_side, is_clearing), seeded by V7:

| Code | Name | Type | Normal side | Clearing |
|---|---|---|---|---|
| 1000 | Cash - Operating Bank (synthetic) | ASSET | D | false |
| 1010 | Cash in Transit - MockPay Payouts | ASSET | D | true |
| 1100 | Processor Receivable - MockPay | ASSET | D | true |
| 1900 | Suspense - Unidentified Receipts | ASSET | D | true |
| 3000 | Opening Balance Equity | EQUITY | C | false |
| 4000 | Sales Revenue | REVENUE | C | false |
| 4900 | Refunds and Chargebacks (contra-revenue) | REVENUE | D | false |
| 6000 | Processor Fees | EXPENSE | D | false |
| 6010 | Dispute Fees | EXPENSE | D | false |
| 6020 | Bank Fees | EXPENSE | D | false |
| 6900 | Reconciliation Write-offs | EXPENSE | D | false |

A **clearing** account should return to the balance an outside party reports (MockPay, the bank) once every item is
matched. Invariants I7, I8 and I10 ([D11](#d11-invariants-i1-i10)) check exactly that.

### D3 Posting rules

`entry_type` values and their lines:

| entry_type | Debit | Credit |
|---|---|---|
| `OPENING_BALANCE` | 1000 | 3000 |
| `CAPTURE` | 1100 (gross − expected fee), 6000 (expected fee) | 4000 (gross) |
| `REFUND` | 4900 | 1100 |
| `DISPUTE` | 4900 (amount), 6010 (dispute fee) | 1100 |
| `FEE_ADJUSTMENT` | 6000 | 1100 (or the mirror) |
| `PAYOUT` | 1010 | 1100 |
| `PAYOUT_REVERSAL` | 1100 | 1010 |
| `BANK_DEPOSIT` | 1000 | 1010 |
| `BANK_FEE` | 6020 | 1000 |
| `UNIDENTIFIED_RECEIPT` | 1000 | 1900 |
| `WRITE_OFF` | 6900, or the affected account | the affected account, or 6900 |
| `REVERSAL` | mirrors the lines of `reverses_entry_id` | |

The **expected fee** comes from a synthetic MockPay fee schedule, in integer cents rounded half up:

```
fee = (gross * fee_bps + 5000) / 10000 + fee_fixed_minor      defaults: fee_bps = 290, fee_fixed_minor = 30
```

For example, gross 2599 gives (2599 × 290 + 5000) / 10000 = 75, plus 30 = **105** cents. When the result is not
smaller than the gross amount (with the defaults, any capture of 31 cents or less), MockPay **waives the fee**: the
capture books Dr 1100 gross / Cr 4000 gross, so the receivable line is never zero or negative and a micro-payment
webhook never fails. MockPay does not return fees on refunds. The dispute fee is **1500** cents. These are SpecShield demo rules, not any processor's pricing.

### D4 Journal schema

Migration `V7__double_entry_ledger.sql` creates `ledger_accounts`, `journal_entries` and `journal_lines`
([Appendix B](#v7__double_entry_ledgersql)).

* **Balanced at commit.** A `DEFERRABLE INITIALLY DEFERRED` constraint trigger, `journal_lines_balanced`, rejects at
  commit any entry with fewer than 2 lines or with sum(D) ≠ sum(C). Deferral lets the service insert the entry and
  its lines one by one in the same transaction. `domain.ledger` checks the same rule first, so a bug fails fast in a
  unit test; the trigger is the backstop.
* **Append-only.** Triggers `journal_entries_append_only` and `journal_lines_append_only` raise on `UPDATE` or
  `DELETE`.
* **Corrections are new entries**: a `REVERSAL` with `reverses_entry_id`, followed by the right entry.
* **Demo reset uses `TRUNCATE`, which does not fire row triggers.** The nightly reset ([`demo.DemoReset`](../../ledgerline-api/src/main/java/com/specshield/ledgerline/demo/DemoReset.java))
  can therefore empty the journal without disabling the append-only triggers. Nothing else may truncate these
  tables.
* Lines store a **positive** `amount_minor` plus `side` (D or C), because `domain.Money` rejects negatives.

### D5 Scope and dates

* Every scenario run uses a **fresh processor account**, `processor_account_id = 'mp_acct_' + 8 lowercase hex`, so
  runs never see each other's data.
* Live webhook postings use `ledgerline.ledger.processor-account-id` (default `mp_acct_live`).
* Scenario datasets use the fixed synthetic business date `ledgerline.recon.demo-business-date = 2026-12-24`.
* Holidays: `ledgerline.recon.holidays = [2026-12-25, 2027-01-01]`. Saturdays and Sundays are non-business days.
* The **MockPay activity cutoff** is 22:00 UTC on the day before the business date (D-1). Activity after it is
  unsettled and sits in MockPay's ending balance. The main payout is effective at D 00:00Z.
* A payout's `expected_arrival_date` is its effective date if that is a business day and the effective time is
  before the **bank cutoff**, 21:00 UTC (`ledgerline.recon.bank-cutoff-utc`). Otherwise it is the next business
  day.
* `ledgerline.recon.arrival-window-business-days = 2`.
* Example: a payout effective 2026-12-24T00:00Z (Thursday) is expected the same day. One effective
  2026-12-25T00:00Z (a holiday) is expected 2026-12-28 (Monday), and R4 accepts it until 2026-12-30.
* **Business and value dates are SQL `date`**, meaning UTC calendar dates (`java.time.LocalDate` in Java). This is
  an explicit exception to the "no zone-less timestamps" rule in [AGENTS.md](../../AGENTS.md#3-architecture-rules-enforced-by-architecturetest-where-possible)
  rule 4: a bank's value date is a calendar date, not an instant, and storing it as midnight `timestamptz` would
  invite off-by-one-day bugs. Every instant (created, effective, received) stays `timestamptz`.

### D6 File formats

All formats are synthetic.

**(a) MockPay itemized settlement CSV**, Stripe-like. File name
`mockpay_settlement_<processor_account_id>_<yyyyMMdd>.csv`. Header:

```
automatic_payout_id,automatic_payout_effective_at,balance_transaction_id,created_utc,available_on_utc,reporting_category,payment_id,order_id,currency,gross,fee,net,description,trace_id,related_payout_id
```

* Amounts are signed decimals in major units with 2 places. Currency is `usd`. `net = gross - fee`.
* `reporting_category` is one of `charge`, `refund`, `dispute`, `fee`, `payout` or `payout_reversal`.
* Each payout appears as one row with `reporting_category=payout`, whose `net` = −(sum of the `net` of that payout's
  other rows) and whose `trace_id` is a synthetic 15-digit value.
* Rows with an empty `automatic_payout_id` are unsettled and sit in the ending balance.
* A `payout_reversal` row carries the failed payout in `related_payout_id`, and that payout is then `FAILED`. This is
  modelled on Stripe's failed-payouts report.
* The payout-row convention is modelled on practitioner descriptions of Stripe and is **unverified against a real
  export**.

**(b) MockPay balance summary CSV**, `mockpay_balance_<processor_account_id>_<yyyyMMdd>.csv`, header
`category,currency,description,net_amount`, with categories `starting_balance`, `activity`, `payouts` and
`ending_balance`. Identity: starting + activity − payouts = ending (also a `CHECK` on `settlement_files`).

**(c) BAI2 subset**: records 01, 02, 03, 16, 88, 49, 98 and 99, version 2.

* Amounts are integer cents without decimals. 16 amounts are unsigned; the type code gives the direction.
* Type codes used: 010 opening ledger, 015 closing ledger, 100 total credits, 400 total debits, 142 ACH credit,
  165 preauthorized ACH credit, 698 miscellaneous fees, 699 miscellaneous debit.
* The 49, 98 and 99 control totals are the algebraic sum of every 03 and 16 amount (item counts excluded). Record
  counts are inclusive.
* Group status 1 = update, 3 = correction. As-of-date modifier 2 = final previous-day.
* A 16 record that carries text omits the trailing slash; this is configurable.
* Sender `SYNTHBK1`, receiver `LEDGERLN`, account `000123456789`, bank name "SYNTHETIC BANK".

**(d) Bank CSV**, generic and synthetic. Header:

```
Posting Date,Value Date,Description,Amount,Currency,Type,Bank Reference,Customer Reference,Running Balance
```

Dates are `MM/dd/yyyy`. `Amount` is a signed decimal. `Type` holds the BAI2 type code.

**Payout reference token**: `"PO-"` + the first 8 hex characters after `po_`, uppercased (`po_3f9a1c2e…` →
`PO-3F9A1C2E`). It is placed in the BAI2 16 customer reference and in the text. The descriptor is `MOCKPAY`.

### D7 Tables

Forward-only migrations: `V7__double_entry_ledger.sql`, `V8__recon_sources.sql`, `V9__recon_runs.sql`, and `V10__recon_break_proposal.sql` (one column for break proposals).
Exact columns are in [Appendix B](#appendix-b-tables-and-columns). Every timestamp is `timestamptz`, and every
`*_minor` column is `bigint` cents. Signed `*_minor` values appear only on settlement and bank source records
(settlement amounts and balances, bank opening and closing balances). Journal lines and bank statement lines store a
positive amount with a side or direction.

Every new table except `ledger_accounts` (reference data) must be added to `JdbcDemoDataStore.truncateDemoTables()`
and to `ApiTestSupport`'s reset, **in the same `TRUNCATE` statement as `orders`**, because of the foreign keys.

New stores use Spring `JdbcClient` in `persistence` and implement ports in `application`. No new JPA entities.

### D8 Matching order

`domain.recon.ReconMatcher` is pure. **Amount tolerance is zero.** Passes, in order:

1. **Pass 0, integrity**: duplicate `balance_transaction_id` (`DUPLICATE_SETTLEMENT_LINE`), and the payout netting
   check, rule **R3** (each payout row equals −(sum of its other rows), else `PAYOUT_NETTING_DIFFERENCE`).
2. **L1 R1**: exact `payment_id` plus the matching entry type.
3. **L2 R2**: the payout `reference_token` or `trace_id` appears in the bank line.
4. **L2 R4**: equal amount, `value_date` within [`expected_arrival_date`, +2 business days], and text containing
   `MOCKPAY`. Score = 100 − 10 × business days late − 20 when there is no reference. More than one candidate gives
   `AMBIGUOUS_MATCH`; the matcher never picks one.
5. **Leftover bank lines**: `UNEXPECTED_BANK_CREDIT` or `UNEXPECTED_BANK_DEBIT`.
6. **L3 balance proof**: invariants I7 to I10.

Every match row records its rule, score and an explanation; every break records the rules tried and any
candidates, so an operator can see why the engine decided.

### D9 Break taxonomy

**This is a SpecShield demo policy, not an industry standard.** The 18 `break_type` values, with layer, default
severity, owner team and SLA in business days:

| break_type | Layer | Severity | Owner team | SLA |
|---|---|---|---|---|
| `MISSING_IN_LEDGER` | L1 | SEV2 | ENGINEERING | 1 |
| `MISSING_AT_PROCESSOR` | L1 | SEV2 | PAYMENTS_OPS | 2 |
| `AMOUNT_MISMATCH` | L1 | SEV2 | ENGINEERING | 2 |
| `FEE_MISMATCH` | L1 | SEV3 | ACCOUNTING | 5 |
| `REFUND_NOT_BOOKED` | L1 | SEV2 | ACCOUNTING | 2 |
| `DISPUTE_NOT_BOOKED` | L1 | SEV2 | RISK | 1 |
| `PAYOUT_REVERSAL_NOT_BOOKED` | L1 | SEV1 | PAYMENTS_OPS | 1 |
| `DUPLICATE_SETTLEMENT_LINE` | L1 | SEV3 | PAYMENTS_OPS | 5 |
| `PAYOUT_NETTING_DIFFERENCE` | L2 | SEV2 | PAYMENTS_OPS | 2 |
| `PAYOUT_IN_TRANSIT` | L2 | SEV4 | PAYMENTS_OPS | = `expected_by` |
| `PAYOUT_OVERDUE` | L2 | SEV2 | PAYMENTS_OPS | 1 |
| `PAYOUT_AMOUNT_MISMATCH` | L2 | SEV2 | PAYMENTS_OPS | 2 |
| `AMBIGUOUS_MATCH` | L2 | SEV3 | PAYMENTS_OPS | 2 |
| `UNEXPECTED_BANK_CREDIT` | L2 | SEV3 | PAYMENTS_OPS | 2 |
| `UNEXPECTED_BANK_DEBIT` | L2 | SEV2 | PAYMENTS_OPS | 1 |
| `CLEARING_NOT_EXPLAINED` | L3 | SEV1 | ENGINEERING | 1 |
| `CASH_VARIANCE` | L3 | SEV1 | ACCOUNTING | 1 |
| `SUSPENSE_AGED` | L3 | SEV2 | ACCOUNTING | 2 |

* A break with abs(amount) ≥ `ledgerline.recon.sev1-threshold-minor` (1000000) escalates to SEV1.
* Aging buckets, in business days: 0-1, 2-3, 4-7, 8-30 and >30.
* Breaks resolved as `PSP_ERROR_CLAIMED` or `BANK_ERROR_CLAIMED` still count as **reconciling items** (claims
  outstanding) until the money is recovered.
* `recon_breaks.ledger_effects` is a `jsonb` map from a **clearing account** code (1000, 1010 or 1100) to the
  signed, **debit-positive** cents by which booking the correction would move that account. It is what makes
  "unexplained difference" computable: invariants I7 to I9 add these effects to the clearing balances. The P&L side
  of a correction (4900, 6000 and so on) is not recorded, because no invariant compares it. Example: a missed
  $25.00 refund is `REFUND_NOT_BOOKED` with `{"1100": -2500}`; account 1100 is 2500 too high against MockPay, and
  the open break explains exactly that amount.

### D10 Break lifecycle

`domain.recon.BreakLifecycle` is pure.

* **Statuses**: `OPEN`, `IN_TRANSIT`, `INVESTIGATING`, `PENDING_APPROVAL`, `RESOLVED`, `AUTO_CLEARED`, `WRITTEN_OFF`.
* **Resolution codes**: `MATCHED_MANUALLY`, `MATCHED_LATE`, `BOOKED_ADJUSTMENT`, `WRITE_OFF`, `PSP_ERROR_CLAIMED`,
  `BANK_ERROR_CLAIMED`, `DUPLICATE_IGNORED`.
* Approval is required for `BOOKED_ADJUSTMENT`, for `WRITE_OFF`, and whenever the amount ≥
  `ledgerline.recon.approval-threshold-minor` (100000).
* **Four eyes**: the approver must differ from the proposer (problem `recon-four-eyes-violation`).
* The report has a **preparer and a reviewer**, who must also differ. At review the Markdown is frozen into
  `recon_runs.report_markdown` together with its SHA-256 (`report_sha256`).
* An approved adjustment or write-off is posted through `LedgerService` and linked by `adjustment_entry_id`; the
  break row keeps an optimistic `version`.

### D11 Invariants I1-I10

`domain.ledger.InvariantCode`:

| Code | Name | Holds when |
|---|---|---|
| I1 | `ENTRY_BALANCED` | every entry has ≥ 2 lines and sum(D) = sum(C) |
| I2 | `USD_POSITIVE_LINES` | every line is `USD` with `amount_minor` > 0 |
| I3 | `APPEND_ONLY_ENFORCED` | the append-only triggers exist and reject `UPDATE`/`DELETE` |
| I4 | `TRIAL_BALANCE_ZERO` | total debits = total credits over all accounts |
| I5 | `ONE_CAPTURE_PER_PAID_ORDER` | each paid order has exactly one unreversed `CAPTURE` |
| I6 | `REFUNDS_WITHIN_CAPTURE` | refunds for an order never exceed its capture |
| I7 | `PROCESSOR_RECEIVABLE_TIES` | balance(1100) + open-break effects on 1100 − MockPay ending balance = 0 |
| I8 | `IN_TRANSIT_TIES` | balance(1010) + open-break effects on 1010 − sum of PAID payouts without a bank deposit = 0 |
| I9 | `CASH_TIES_TO_BANK` | balance(1000) + open-break effects on 1000 − bank closing ledger = 0 |
| I10 | `SUSPENSE_NOT_AGED` | no amount sits in 1900 beyond its SLA |

### D12 Scenarios

`domain.recon.ReconScenario` is a **separate enum** from the chaos `Scenario`. Slugs: `clean-day`,
`missed-refund`, `fee-drift`, `unbooked-dispute`, `amount-mismatch`, `missing-items`, `duplicate-settlement-line`,
`holiday-in-transit`, `payout-failed`, `unexpected-bank-items`, `ambiguous-payout`, `bank-file-resend`, `bad-day`.

Recon scenarios **seed a deterministic synthetic business day directly**: orders, `mockpay_ledger` rows through the
`ProviderLedger` port, `LedgerService` postings and generated files, rather than sending webhooks. Their subject is
file-level reconciliation, not webhook delivery. This is an **explicit, documented exception** to the chaos rule
that scenarios act only through MockPay's real signed webhooks ([AGENTS.md](../../AGENTS.md#security-limits-and-the-public-demo)).
Postings still go through `LedgerService`, so the posting rules and the balance trigger are exercised exactly as
for live webhooks.

### D13 Gating and concurrency

* `ledgerline.recon.enabled` (true in the `local` and `demo` profiles; false in `test` and `prod`) gates
  `MockPaySettlementFileGenerator`, `SyntheticBankStatementGenerator` and scenario seeding. Tests enable it per class
  with `@TestPropertySource`, as `ChaosIT` does.
* Read endpoints always exist. A scenario `POST` without the generators returns 503 `recon-unavailable`.
* Runs are serialised **per processor account** with the existing `LockingTaskExecutor` (as in `demo.DemoReset`),
  lock name `"recon-run-" + processor_account_id`. This is not `@SchedulerLock`. Different accounts may run in
  parallel. A run that finds its lock taken returns 409 `recon-run-in-progress`.

### D14 API and console

Public (rate limited by `web.RateLimitFilter`):

* `GET /api/v1/recon/scenarios`
* `POST /api/v1/recon/scenarios/{slug}?bankFormat=BAI2|CSV` → 202 with `Location`
* `GET /api/v1/recon/runs` and `GET /api/v1/recon/runs/{id}`
* `POST /api/v1/recon/runs/{id}/advance-bank-day`
* `GET /api/v1/recon/runs/{id}/breaks` and `GET /api/v1/recon/breaks/{id}`
* `GET /api/v1/recon/runs/{id}/report` (JSON, Markdown or CSV by `Accept`)
* `GET /api/v1/recon/runs/{id}/files/settlement` and `GET /api/v1/recon/runs/{id}/files/bank`
* `GET /api/v1/ledger/invariants`, `GET /api/v1/ledger/trial-balance` and `GET /api/v1/ledger/entries`

ADMIN (HTTP Basic, `config.SecurityConfig`):

* `POST /api/v1/admin/recon/breaks/{id}/assign`, `/propose`, `/approve` and `/reject`
* `POST /api/v1/admin/recon/runs/{id}/prepare` and `/review`

Every state-changing `POST` requires `Idempotency-Key` ([ADR 0005](0005-idempotency-key-design.md)) and appends to
`audit_log` through `AuditTrail` in the same transaction. Actors are `recon`, `recon:<slug>` or
`operator:<username>`.

Problem slugs (`urn:ledgerline:problem:<slug>`, one new `web.ProblemTypes` constant each): `recon-unavailable`,
`recon-scenario-not-found`, `recon-run-not-found`, `recon-run-in-progress`, `recon-break-not-found`,
`recon-break-transition-invalid`, `recon-four-eyes-violation`, `recon-signoff-invalid`,
`recon-bank-day-unavailable`.

Audit kinds: `RECON_RUN_STARTED`, `RECON_RUN_COMPLETED`, `RECON_RUN_FAILED`, `RECON_FILE_INGESTED`,
`RECON_FILE_DUPLICATE_IGNORED`, `RECON_BREAK_ASSIGNED`, `RECON_BREAK_PROPOSED`, `RECON_BREAK_APPROVED`,
`RECON_BREAK_REJECTED`, `RECON_BREAK_AUTO_CLEARED`, `RECON_REPORT_PREPARED`, `RECON_REPORT_REVIEWED`.

The console gets one route, `/recon`, with search params `view=dashboard|breaks|invariants|report`, `run=<uuid>`
and `break=<id>`.

### D15 Tests

Tests use plain `@DisplayName` descriptions; no `LL-` catalogue IDs are invented for this feature. Pure logic
(`domain.ledger`, `domain.recon`, posting rules, fee rounding, business-day calendar) gets unit tests that kill
mutants; the triggers, migrations, stores and API get Testcontainers ITs.

> **Proposed (needs a maintainer decision):** reserve an `LL-R` range in the test catalogue for reconciliation
> tests? Until a maintainer decides, no `LL-R` ID is used.

### Consequences

* Good, because a paid order and its journal entry commit together; the ledger cannot silently fall behind the
  order table (D1).
* Good, because the database itself refuses an unbalanced entry or an edit of history (D4), not only the code.
* Good, because every cent is either matched or explained by an open break with `ledger_effects`, so
  "unexplained difference = $0.00" is a computed result, not a claim (D9, D11).
* Good, because the matcher and lifecycle are pure, so every rule and transition is unit-testable and
  deterministic (D8, D10).
* Neutral: `ReconciliationService` and LL-I19 are unchanged; the two reconciliations answer different questions and
  coexist.
* Neutral: business and value dates are SQL `date`, a documented exception to AGENTS.md rule 4 (D5).
* Neutral: recon scenarios do not use webhooks, a documented exception to the chaos rule (D12).
* Bad, because the webhook transaction does one more write (an entry and 3 lines for a capture), so it is slightly
  longer. Its effect on latency is unmeasured until the performance test (LL-N01) runs with the ledger in place.
* Bad, because the demo reset relies on `TRUNCATE` bypassing row triggers; a future reset that uses `DELETE` would
  fail against the append-only triggers.
* Bad, because the file formats are synthetic approximations; real Stripe exports and real bank BAI2 files differ
  in detail and need per-provider parsers.

### Confirmation

Once implemented, this ADR is confirmed by: unit tests for posting rules, fee rounding, the business-day calendar,
`ReconMatcher` and `BreakLifecycle`; ITs that show the deferred trigger rejecting an unbalanced entry and the
append-only triggers rejecting `UPDATE` and `DELETE`; one IT per `ReconScenario` asserting its breaks and that
I7 to I9 tie; and `ArchitectureTest` (LL-A01, LL-A02) staying green with the new packages.

## Pros and Cons of the Options

### Synchronous posting in the webhook transaction

* Good, because the state change and the entry are atomic.
* Bad, because a posting bug now fails the webhook (500, full rollback, provider retries), which is the correct
  failure mode but visible.

### Asynchronous projector from `audit_log`

* Good, because the webhook path stays as it is.
* Bad, because a state change can commit without its entry, and the projector needs its own checkpointing and
  replay.

### Positive amount plus side

* Good, because it fits `domain.Money` (non-negative) and reads like a paper journal.
* Bad, because every sum needs the side, e.g. `sum(case side when 'D' then amount_minor else -amount_minor end)`.

### Signed amounts

* Good, because sums are plain sums.
* Bad, because it needs a second money type, and a sign error turns a debit into a credit without any check.

### Deferred constraint trigger plus domain check

* Good, because the database refuses bad data whatever code wrote it.
* Bad, because the error surfaces at commit, not at the insert, which is harder to trace without the domain check.

### Domain check only

* Bad, because a direct SQL write or a future code path can bypass it.

### SQL `date` for business and value dates

* Good, because a value date is a calendar date; there is no time of day to get wrong.
* Bad, because it is an exception to a project rule and must be documented (D5).

### `timestamptz` at midnight UTC

* Bad, because any non-UTC conversion shifts the date by a day.

### Seeding a business day directly

* Good, because deterministic: the same scenario produces the same files, matches and breaks every time.
* Bad, because it bypasses the webhook path; that path is covered by the chaos scenarios and webhook ITs instead.

### Driving every item through signed webhooks

* Good, because it reuses the real path.
* Bad, because settlement and bank files are not webhooks; the business day would depend on delivery timing.

### `LockingTaskExecutor` with a per-account lock name

* Good, because it already exists (`config.DemoConfig`), works across instances, and lets accounts run in parallel.
* Bad, because a lock row is left in `shedlock` per account (small; ShedLock reuses rows).

### `@SchedulerLock`

* Bad, because it is for scheduled methods with a fixed lock name, not per-account runs started by a request.

### PostgreSQL advisory lock

* Good, because no table row.
* Bad, because session or transaction scoped; a run spans several transactions, and it would be a second locking
  mechanism in the codebase.

## More Information

* Existing status reconciliation: [ADR 0002](0002-webhook-signature-and-inbox.md) (consequences, LL-I19).
* Idempotency of commands: [ADR 0005](0005-idempotency-key-design.md). Testing strategy:
  [ADR 0006](0006-testing-strategy.md).
* Conventions: [AGENTS.md](../../AGENTS.md).

## Appendix A: Names

| Kind | Name | Defined in |
|---|---|---|
| Decision | D1 Ledger posting is synchronous | [D1](#d1-ledger-posting-is-synchronous) |
| Decision | D2 Chart of accounts | [D2](#d2-chart-of-accounts) |
| Decision | D3 Posting rules | [D3](#d3-posting-rules) |
| Decision | D4 Journal schema | [D4](#d4-journal-schema) |
| Decision | D5 Scope and dates | [D5](#d5-scope-and-dates) |
| Decision | D6 File formats | [D6](#d6-file-formats) |
| Decision | D7 Tables | [D7](#d7-tables) |
| Decision | D8 Matching order | [D8](#d8-matching-order) |
| Decision | D9 Break taxonomy | [D9](#d9-break-taxonomy) |
| Decision | D10 Break lifecycle | [D10](#d10-break-lifecycle) |
| Decision | D11 Invariants I1-I10 | [D11](#d11-invariants-i1-i10) |
| Decision | D12 Scenarios | [D12](#d12-scenarios) |
| Decision | D13 Gating and concurrency | [D13](#d13-gating-and-concurrency) |
| Decision | D14 API and console | [D14](#d14-api-and-console) |
| Decision | D15 Tests | [D15](#d15-tests) |
| Package | `domain.ledger`, `domain.recon`, `bank` | D7, AGENTS.md |
| Class | `LedgerService` (`postForTransition`), `PaymentEventService` | D1 |
| Class | `domain.recon.ReconMatcher`, `domain.recon.BreakLifecycle`, `domain.recon.ReconScenario` | D8, D10, D12 |
| Class | `domain.ledger.InvariantCode` | D11 |
| Class | `MockPaySettlementFileGenerator`, `SyntheticBankStatementGenerator` (package `bank`) | D13 |
| Class | `JdbcDemoDataStore.truncateDemoTables()`, `ApiTestSupport` reset | D7 |
| Account | 1000, 1010, 1100, 1900, 3000, 4000, 4900, 6000, 6010, 6020, 6900 | D2 |
| `account_type` | ASSET, LIABILITY, EQUITY, REVENUE, EXPENSE | D2 |
| `entry_type` | OPENING_BALANCE, CAPTURE, REFUND, DISPUTE, FEE_ADJUSTMENT, PAYOUT, PAYOUT_REVERSAL, BANK_DEPOSIT, BANK_FEE, UNIDENTIFIED_RECEIPT, WRITE_OFF, REVERSAL | D3 |
| `source_type` | PAYMENT_EVENT, DEMO_SEED, RECON_SEED, PAYOUT_NOTIFICATION, SETTLEMENT_PAYOUT, BANK_LINE, RECON_BREAK, OPENING_BALANCE, REVERSAL | D1, D7 |
| Trigger | `journal_lines_balanced`, `journal_entries_append_only`, `journal_lines_append_only` | D4 |
| Migration | `V7__double_entry_ledger.sql`, `V8__recon_sources.sql`, `V9__recon_runs.sql` | D4, D7 |
| Property | `ledgerline.ledger.processor-account-id` (default `mp_acct_live`) | D5 |
| Property | `ledgerline.recon.enabled` | D13 |
| Property | `ledgerline.recon.demo-business-date` (2026-12-24) | D5 |
| Property | `ledgerline.recon.holidays` ([2026-12-25, 2027-01-01]) | D5 |
| Property | `ledgerline.recon.bank-cutoff-utc` (21:00) | D5 |
| Property | `ledgerline.recon.arrival-window-business-days` (2) | D5 |
| Property | `ledgerline.recon.sev1-threshold-minor` (1000000) | D9 |
| Property | `ledgerline.recon.approval-threshold-minor` (100000) | D10 |
| Fee rule | `fee_bps` (290), `fee_fixed_minor` (30), dispute fee (1500) | D3 |
| `reporting_category` | charge, refund, dispute, fee, payout, payout_reversal | D6 |
| BAI2 type code | 010, 015, 100, 400, 142, 165, 698, 699 | D6 |
| Rule | R1, R2, R3, R4, MANUAL | D8 |
| Layer | L1, L2, L3 | D8 |
| `break_type` | the 18 values in D9 | D9 |
| Severity | SEV1, SEV2, SEV3, SEV4 | D9 |
| Owner team | PAYMENTS_OPS, ENGINEERING, ACCOUNTING, RISK | D9 |
| Break status | OPEN, IN_TRANSIT, INVESTIGATING, PENDING_APPROVAL, RESOLVED, AUTO_CLEARED, WRITTEN_OFF | D10 |
| Resolution code | MATCHED_MANUALLY, MATCHED_LATE, BOOKED_ADJUSTMENT, WRITE_OFF, PSP_ERROR_CLAIMED, BANK_ERROR_CLAIMED, DUPLICATE_IGNORED | D10 |
| Break event | OPENED, ASSIGNED, PROPOSED, APPROVED, REJECTED, AUTO_CLEARED, ESCALATED, COMMENTED | D10 |
| Run status | RUNNING, COMPLETED, FAILED | D7 |
| Invariant | I1 ENTRY_BALANCED … I10 SUSPENSE_NOT_AGED | D11 |
| Scenario | the 13 slugs in D12 | D12 |
| Lock name | `recon-run-<processor_account_id>` | D13 |
| Problem slug | the 9 `recon-*` slugs in D14 | D14 |
| Audit kind | the 12 `RECON_*` kinds in D14 | D14 |
| Console route | `/recon` (`view`, `run`, `break`) | D14 |
| Synthetic ids | `mp_acct_…`, `mp_…`, `po_…`, `txn_…`, token `PO-XXXXXXXX`, descriptor `MOCKPAY`, BAI2 `SYNTHBK1` → `LEDGERLN`, account `000123456789` | D5, D6 |

## Appendix B: Tables and columns

Columns are `NOT NULL` unless marked NULL. Every timestamp is `timestamptz`; every `*_minor` column is `bigint`
cents. "FK x" means a foreign key to table x.

### V7__double_entry_ledger.sql

**ledger_accounts**

| Column | Type | Notes |
|---|---|---|
| code | varchar(8) | PK |
| name | varchar(64) | |
| account_type | varchar(16) | CHECK IN (ASSET, LIABILITY, EQUITY, REVENUE, EXPENSE) |
| normal_side | char(1) | CHECK IN (D, C) |
| is_clearing | boolean | |

**journal_entries**

| Column | Type | Notes |
|---|---|---|
| id | uuid | PK |
| entry_type | varchar(24) | CHECK IN (the 12 entry types in D3) |
| source_type | varchar(32) | PAYMENT_EVENT, DEMO_SEED, RECON_SEED, PAYOUT_NOTIFICATION, SETTLEMENT_PAYOUT, BANK_LINE, RECON_BREAK, OPENING_BALANCE, REVERSAL |
| source_id | varchar(128) | UNIQUE (source_type, source_id) |
| processor_account_id | varchar(32) | |
| order_id | uuid | NULL, FK orders |
| payment_id | varchar(64) | NULL |
| payout_id | varchar(64) | NULL |
| reverses_entry_id | uuid | NULL, FK journal_entries |
| description | varchar(256) | |
| effective_at | timestamptz | |
| created_at | timestamptz | |
| created_by | varchar(128) | |

**journal_lines**

| Column | Type | Notes |
|---|---|---|
| id | bigserial | PK |
| entry_id | uuid | FK journal_entries |
| line_no | smallint | CHECK ≥ 1; UNIQUE (entry_id, line_no) |
| account_code | varchar(8) | FK ledger_accounts |
| side | char(1) | CHECK IN (D, C) |
| amount_minor | bigint | CHECK > 0 |
| currency | varchar(3) | CHECK = 'USD' |

Triggers: `journal_lines_balanced` (deferred constraint trigger), `journal_entries_append_only`,
`journal_lines_append_only`.

### V8__recon_sources.sql

**settlement_files**

| Column | Type | Notes |
|---|---|---|
| id | uuid | PK |
| processor_account_id | varchar(32) | |
| business_date | date | |
| file_name | varchar(128) | |
| row_count | int | |
| starting_balance_minor | bigint | signed |
| activity_minor | bigint | signed |
| payouts_minor | bigint | signed |
| ending_balance_minor | bigint | signed; CHECK (starting_balance_minor + activity_minor − payouts_minor = ending_balance_minor) |
| raw_sha256 | char(64) | UNIQUE |
| raw_content | text | |
| balance_content | text | |
| received_at | timestamptz | |

**settlement_payouts**

| Column | Type | Notes |
|---|---|---|
| payout_id | varchar(64) | PK |
| file_id | uuid | FK settlement_files |
| processor_account_id | varchar(32) | |
| effective_at | timestamptz | |
| expected_arrival_date | date | |
| amount_minor | bigint | CHECK > 0 |
| status | varchar(16) | CHECK IN (PAID, FAILED) |
| trace_id | varchar(32) | NULL |
| reference_token | varchar(16) | |
| descriptor | varchar(10) | |

**settlement_lines**

| Column | Type | Notes |
|---|---|---|
| id | bigserial | PK |
| file_id | uuid | FK settlement_files; UNIQUE (file_id, line_no) |
| line_no | int | |
| balance_transaction_id | varchar(64) | deliberately **not** unique (duplicates are a break) |
| payout_id | varchar(64) | NULL |
| related_payout_id | varchar(64) | NULL |
| reporting_category | varchar(24) | CHECK IN (charge, refund, dispute, fee, payout, payout_reversal) |
| payment_id | varchar(64) | NULL |
| order_id | uuid | NULL |
| currency | varchar(3) | CHECK = 'USD' |
| gross_minor | bigint | signed |
| fee_minor | bigint | signed |
| net_minor | bigint | signed; CHECK (net_minor = gross_minor − fee_minor) |
| created_at | timestamptz | |
| available_on | date | |
| description | varchar(256) | |

**bank_statements**

| Column | Type | Notes |
|---|---|---|
| id | uuid | PK |
| processor_account_id | varchar(32) | |
| format | varchar(8) | CHECK IN (BAI2, CSV) |
| file_name | varchar(128) | |
| account_ref | varchar(34) | |
| as_of_date | date | |
| group_status | smallint | NULL, CHECK 1..4 |
| as_of_modifier | smallint | NULL, CHECK 1..4 |
| opening_ledger_minor | bigint | signed |
| closing_ledger_minor | bigint | signed |
| raw_sha256 | char(64) | UNIQUE |
| raw_content | text | |
| received_at | timestamptz | |
| superseded_by | uuid | NULL, FK bank_statements |

**bank_statement_lines**

| Column | Type | Notes |
|---|---|---|
| id | bigserial | PK |
| statement_id | uuid | FK bank_statements; UNIQUE (statement_id, line_no) |
| line_no | int | |
| type_code | varchar(3) | |
| direction | char(1) | CHECK IN (C, D) |
| amount_minor | bigint | CHECK > 0 |
| value_date | date | |
| bank_ref | varchar(16) | |
| customer_ref | varchar(16) | NULL |
| text | varchar(360) | |

### V9__recon_runs.sql

**recon_runs**

| Column | Type | Notes |
|---|---|---|
| id | uuid | PK |
| scenario | varchar(48) | NULL |
| processor_account_id | varchar(32) | |
| business_date | date | |
| status | varchar(16) | CHECK IN (RUNNING, COMPLETED, FAILED) |
| started_at | timestamptz | |
| finished_at | timestamptz | NULL |
| triggered_by | varchar(128) | |
| settlement_file_id | uuid | NULL, FK settlement_files |
| bank_statement_id | uuid | NULL, FK bank_statements |
| stats | jsonb | NOT NULL DEFAULT '{}' |
| failure_detail | varchar(500) | NULL |
| prepared_by | varchar(128) | NULL |
| prepared_at | timestamptz | NULL |
| reviewed_by | varchar(128) | NULL |
| reviewed_at | timestamptz | NULL |
| report_markdown | text | NULL |
| report_sha256 | char(64) | NULL |

**recon_matches**

| Column | Type | Notes |
|---|---|---|
| id | bigserial | PK |
| run_id | uuid | FK recon_runs |
| layer | varchar(2) | CHECK IN (L1, L2, L3) |
| rule_id | varchar(8) | CHECK IN (R1, R2, R3, R4, MANUAL) |
| journal_entry_id | uuid | NULL, FK journal_entries |
| settlement_line_id | bigint | NULL, FK settlement_lines |
| settlement_payout_id | varchar(64) | NULL, FK settlement_payouts |
| bank_line_id | bigint | NULL, FK bank_statement_lines |
| amount_minor | bigint | |
| score | smallint | CHECK 0..100 |
| explanation | jsonb | |
| matched_at | timestamptz | |
| matched_by | varchar(128) | |

**recon_breaks**

| Column | Type | Notes |
|---|---|---|
| id | bigserial | PK |
| run_id | uuid | FK recon_runs |
| layer | varchar(2) | |
| break_type | varchar(40) | CHECK IN (the 18 values in D9) |
| severity | varchar(4) | CHECK IN (SEV1, SEV2, SEV3, SEV4) |
| status | varchar(24) | CHECK IN (the 7 statuses in D10) |
| owner_team | varchar(16) | CHECK IN (PAYMENTS_OPS, ENGINEERING, ACCOUNTING, RISK) |
| order_id | uuid | NULL |
| payment_id | varchar(64) | NULL |
| payout_id | varchar(64) | NULL |
| journal_entry_id | uuid | NULL, FK journal_entries |
| settlement_line_id | bigint | NULL, FK settlement_lines |
| bank_line_id | bigint | NULL, FK bank_statement_lines |
| expected_minor | bigint | NULL |
| actual_minor | bigint | NULL |
| ledger_effects | jsonb | NOT NULL DEFAULT '{}' |
| opened_at | timestamptz | |
| expected_by | date | NULL |
| sla_due_at | timestamptz | |
| suggested_action | varchar(64) | NULL |
| candidates | jsonb | NOT NULL DEFAULT '[]' |
| rules_tried | jsonb | NOT NULL DEFAULT '[]' |
| resolution_code | varchar(24) | NULL, CHECK IN (the 7 resolution codes in D10) |
| resolution_note | varchar(500) | NULL |
| proposed_by | varchar(128) | NULL |
| proposed_at | timestamptz | NULL |
| approved_by | varchar(128) | NULL |
| approved_at | timestamptz | NULL |
| resolved_at | timestamptz | NULL |
| adjustment_entry_id | uuid | NULL, FK journal_entries |
| version | bigint | NOT NULL DEFAULT 0 |
| proposed_candidate_ref | varchar(32) | NULL; added by `V10__recon_break_proposal.sql`: the bank line a MATCHED_MANUALLY proposal picks, kept until it is approved |

Indexes: `(run_id, status)` and `(status, opened_at)`.

**recon_break_events**

| Column | Type | Notes |
|---|---|---|
| id | bigserial | PK |
| break_id | bigint | FK recon_breaks |
| event | varchar(24) | CHECK IN (OPENED, ASSIGNED, PROPOSED, APPROVED, REJECTED, AUTO_CLEARED, ESCALATED, COMMENTED) |
| from_status | varchar(24) | NULL |
| to_status | varchar(24) | |
| actor | varchar(128) | |
| note | varchar(500) | NULL |
| created_at | timestamptz | |
