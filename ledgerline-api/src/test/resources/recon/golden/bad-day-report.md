# Ledgerline daily reconciliation — <processor-account> — business date 2026-12-24

Synthetic demo data. Not a production payment system.

Run `<run-id>` · scenario `bad-day` · status COMPLETED · generated 2026-12-28T15:00:00Z

- Settlement file: `mockpay_settlement_<processor-account>_20261224.csv`, SHA-256 `<sha256>`, received 2026-12-28T15:00:00Z
- Bank statement: `synthetic_bank_000123456789_20261228.bai2`, BAI2, account 000123456789, as of 2026-12-28, as-of modifier 2, SHA-256 `<sha256>`, received 2026-12-28T15:00:00Z

## 1. Three-way proof

| Account | Ledger balance | Outside figure | Outside amount | Explained by open breaks | Open breaks | Unexplained |
|---|---:|---|---:|---:|---:|---:|
| 1100 Processor Receivable - MockPay | $757.21 | MockPay ending balance | $747.87 | -$9.34 | 8 | $0.00 |
| 1010 Cash in Transit - MockPay Payouts | $848.31 | PAID payouts not yet at the bank | $474.42 | -$373.89 | 1 | $0.00 |
| 1000 Cash - Operating Bank (synthetic) | $18,736.07 | Bank closing ledger balance | $19,175.49 | $439.42 | 3 | $0.00 |

Every difference on the clearing accounts is explained by an open break: unexplained $0.00.

## 2. MockPay balance roll-forward

| Starting balance | Activity | Payouts | Ending balance | Starting + activity − payouts = ending |
|---:|---:|---:|---:|---|
| $0.00 | $5,082.25 | $4,334.38 | $747.87 | holds |

## 3. Match results

| Layer | Eligible | Auto-matched | Auto-matched amount | Manual | Open breaks | Open amount |
|---|---:|---:|---:|---:|---:|---:|
| L1 | 44 | 36 | $4,464.97 | 0 | 9 | $1,041.39 |
| L2 | 4 | 2 | $3,486.07 | 0 | 5 | $980.21 |
| L3 | 4 | 4 | $0.00 | 0 | 0 | $0.00 |

Auto-match rate: 79.16% by count, 82.62% by value.

## 4. Breaks by type and age

Open breaks by age in business days.

| Type | 0-1 | 2-3 | 4-7 | 8-30 | >30 | Total |
|---|---:|---:|---:|---:|---:|---:|
| `MISSING_IN_LEDGER` | 1 | 0 | 0 | 0 | 0 | 1 |
| `MISSING_AT_PROCESSOR` | 1 | 0 | 0 | 0 | 0 | 1 |
| `FEE_MISMATCH` | 3 | 0 | 0 | 0 | 0 | 3 |
| `REFUND_NOT_BOOKED` | 1 | 0 | 0 | 0 | 0 | 1 |
| `DISPUTE_NOT_BOOKED` | 1 | 0 | 0 | 0 | 0 | 1 |
| `PAYOUT_REVERSAL_NOT_BOOKED` | 1 | 0 | 0 | 0 | 0 | 1 |
| `DUPLICATE_SETTLEMENT_LINE` | 1 | 0 | 0 | 0 | 0 | 1 |
| `PAYOUT_NETTING_DIFFERENCE` | 1 | 0 | 0 | 0 | 0 | 1 |
| `AMBIGUOUS_MATCH` | 2 | 0 | 0 | 0 | 0 | 2 |
| `UNEXPECTED_BANK_CREDIT` | 1 | 0 | 0 | 0 | 0 | 1 |
| `UNEXPECTED_BANK_DEBIT` | 1 | 0 | 0 | 0 | 0 | 1 |

## 5. Reconciling items

| Kind | Reference | Amount | Expected by |
|---|---|---:|---|
| CAPTURED_AFTER_CUTOFF | `mp_2cc9f9508b915ced9a14823b` | $148.54 | 2026-12-28 |
| CAPTURED_AFTER_CUTOFF | `mp_97312e5153448ac3b8f4ffba` | $225.44 | 2026-12-28 |
| SUSPENSE | `bank line 2` | $250.00 | 2026-12-29 |

## 6. Top 10 open breaks

| Break | Type | Severity | Status | Reference | Amount | Age (business days) | SLA due |
|---:|---|---|---|---|---:|---:|---|
| 9 | `PAYOUT_REVERSAL_NOT_BOOKED` | SEV1 | OPEN | `po_e5c7750d5c9614f92f1cbd28` | $373.89 | 0 | 2026-12-29T23:59:59Z |
| 8 | `DISPUTE_NOT_BOOKED` | SEV2 | OPEN | `mp_cdd942308596b0b3ebadc966` | $250.13 | 0 | 2026-12-29T23:59:59Z |
| 15 | `UNEXPECTED_BANK_CREDIT` | SEV3 | OPEN | `bank line 2` | $250.00 | 0 | 2026-12-30T23:59:59Z |
| 13 | `AMBIGUOUS_MATCH` | SEV3 | OPEN | `po_07518bc8267bc3ffd8272f89` | $237.21 | 0 | 2026-12-30T23:59:59Z |
| 14 | `AMBIGUOUS_MATCH` | SEV3 | OPEN | `po_d6db4f08671f361e9e8df30f` | $237.21 | 0 | 2026-12-30T23:59:59Z |
| 10 | `DUPLICATE_SETTLEMENT_LINE` | SEV3 | OPEN | `mp_e12094a7858ec91c022d1291` | $220.79 | 0 | 2027-01-05T23:59:59Z |
| 11 | `PAYOUT_NETTING_DIFFERENCE` | SEV2 | OPEN | `po_6f1a21ff3ffed394c9c90f42` | $220.79 | 0 | 2026-12-30T23:59:59Z |
| 2 | `MISSING_AT_PROCESSOR` | SEV2 | OPEN | `mp_bf9ccb9e2a01e1dc391e9cbd` | $143.89 | 0 | 2026-12-30T23:59:59Z |
| 16 | `UNEXPECTED_BANK_DEBIT` | SEV2 | OPEN | `bank line 3` | $35.00 | 0 | 2026-12-29T23:59:59Z |
| 1 | `MISSING_IN_LEDGER` | SEV2 | OPEN | `mp_3c4a95ca4bba181b6c19b066` | $31.74 | 0 | 2026-12-29T23:59:59Z |

## 7. Adjustments and write-offs

| Break | Type | Resolution | Entry | Amount | Proposed by | Approved by |
|---:|---|---|---|---:|---|---|
| 3 | `AMOUNT_MISMATCH` | WRITE_OFF | WRITE_OFF | $4.85 | operator:test-admin (2026-12-28T15:00:00Z) | operator:test-checker (2026-12-28T15:00:00Z) |

## 8. Ledger invariants

| Code | Check | Status | Expected | Actual |
|---|---|---|---:|---:|
| I1 | Every entry balances | PASS | 0 | 0 |
| I2 | Lines are positive USD | PASS | 0 | 0 |
| I3 | The journal is append-only | PASS | — | — |
| I4 | Trial balance is zero | PASS | $28,376.91 | $28,376.91 |
| I5 | One capture per paid order | PASS | 0 | 0 |
| I6 | Refunds stay within the capture | PASS | 0 | 0 |
| I7 | Processor receivable ties to MockPay | PASS | $747.87 | $747.87 |
| I8 | Cash in transit ties to open payouts | PASS | $474.42 | $474.42 |
| I9 | Cash ties to the bank | PASS | $19,175.49 | $19,175.49 |
| I10 | Suspense is not aged | PASS | 0 | 0 |

## 9. Sign-off

| Role | Who | When |
|---|---|---|
| Preparer | operator:test-admin | 2026-12-28T15:00:00Z |
| Reviewer | operator:test-checker | 2026-12-28T15:00:00Z |

Reviewed: this text is frozen. Its SHA-256 is returned in the X-Report-SHA256 header and in the JSON report's sign-off.
