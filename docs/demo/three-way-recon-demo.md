# Three-way reconciliation: demo script

A recording script for the Reconciliation page of the Ledgerline console: a 2-minute cut and a 7-minute walkthrough,
then the questions buyers ask. Everything shown is synthetic: see [What is synthetic](#what-is-synthetic).

> [!IMPORTANT]
> SpecShield Labs internal demonstration. **Synthetic data only.** Not a production payment system and not PCI DSS
> scoped.

Reference for every behaviour named here: [Ledger and reconciliation](../reference.md#ledger-and-reconciliation).

**Figures on screen.** Say the figures the screen shows; do not read out figures from this page. This script only
quotes what a test asserts or what [`docs/samples/`](../samples/recon-report-bad-day.md) contains:

* every scenario ends with the three unexplained differences at $0.00 and no failed invariant (`ReconScenarioIT`);
* `bad-day` has 16 breaks, one in transit (`ReconScenarioIT`), and shows "10/10 pass" (`e2e/recon.spec.ts`);
* a duplicate storm leaves exactly one capture (`LedgerPostingIT`).

Match rates and amounts depend on the date the run is made, so they differ from the sample report, whose clock is
pinned.

## Setup

1. **Host.** `https://<LEDGERLINE_HOST>/recon` (the live deployment, or `http://localhost:8080/recon` from
   `docker compose up --build`). Reconciliation needs `ledgerline.recon.enabled=true` (the `local` and `demo`
   profiles).
2. **Two browser profiles**, side by side, both on the host:
   * **Admin**: signs in as the first ADMIN (locally `local-admin` / `local-dev-only-admin-password`).
   * **Checker**: signs in as the second ADMIN (locally `local-checker` / `local-dev-only-checker-password`).

   Credentials live in the tab's memory only: a reload signs the profile out. Sign in **after** a page load, and
   before opening a break drawer (an open drawer covers the **Sign in** button).
3. **Display.** Light theme (system setting), browser zoom 110%, window about 1440 × 900, notifications off.
4. **Reset** just before recording, so the break ids and the queue start clean:

   ```bash
   curl -s -X POST -u "$ADMIN_USER:$ADMIN_PASSWORD" -H "Idempotency-Key: reset-$(uuidgen)" \
     https://<LEDGERLINE_HOST>/api/v1/admin/reset
   ```

5. **Tabs to have open** in the admin profile: the console on `/recon`, and a terminal for the last segment.

## Recording

A checklist for the take. Nothing here is recorded automatically.

- [ ] **Screen:** 1920 × 1080, browser at 110% zoom. Light theme for the main take; dark theme only for b-roll.
- [ ] **Two browser profiles** open on the live URL, one signed in as the admin and one as the checker. Sign in after
      loading `/recon` and before opening any break.
- [ ] **Smoke first:** `scripts/recon-smoke.sh https://<LEDGERLINE_HOST>` passes.
- [ ] **Reset the data** just before the take ([Setup](#setup), step 4). Then sign both profiles in again, because a
      reload signs them out.
- [ ] **Show the URL bar**, so the viewer sees the live app and the `?view=&run=&break=` links.
- [ ] **One pass:** record [the 7-minute version](#the-7-minute-version) in a single take. Cut
      [the 2-minute version](#the-2-minute-version) from it afterwards instead of recording it separately.
- [ ] **Captions on**, from the "Say" lines.
- [ ] **Upload as unlisted**, then add both links to the README next to the existing walkthrough link.

## The 2-minute version

| Time | Click | Say |
|---|---|---|
| 0:00 | **Dashboard** tab → **Scenario**: *Clean day* → **BAI2** → **Run**. | "One synthetic business day: forty orders in our ledger, MockPay's settlement file, and the bank's BAI2 statement. Three sources, reconciled to the cent." |
| 0:15 | Point at the **Unexplained** tile, then **Invariants**. | "Processor, in transit, cash: unexplained $0.00, three times. Ten ledger invariants, ten pass. Zero is computed, not claimed." |
| 0:30 | **Scenario**: *Bad day* → **Run** → **Break queue** tab. | "Now a bad day: every problem at once. Sixteen breaks, each typed, owned, with an SLA, and the unexplained difference is still zero, because every break carries its ledger effect." |
| 1:00 | **Type**: *Fee mismatch* → click the first **BRK-n**. | "MockPay charged a higher fee than our schedule. The fee cell is marked not-equal with the delta. Why it broke: rule R1 found the pair and the fee differs. Ledger effect: this much less on the processor receivable." |
| 1:30 | Close the drawer → **Sign in** (admin profile) → **Type**: *Amount mismatch* → open it → **Propose resolution** → *Write off* → note → **Propose**. | "A write-off always needs a second person. I proposed it, so Approve is disabled: four eyes, enforced in the UI and by the API." |
| 1:50 | **Report** tab (a report already locked in rehearsal, or finish the sign-off off camera). Point at **Locked** and the SHA-256. | "Prepared by one admin, reviewed by another, frozen with a SHA-256. That is the daily reconciliation, end to end." |

## The 7-minute version

### 0:00-0:45: a clean day

* **Click:** **Reconciliation** in the header → **Dashboard** → **Scenario**: *Clean day* → **BAI2** → **Run**. Wait
  for the figures.
* **Say:** "Ledgerline books every payment into a double-entry ledger in the same transaction as the order change.
  Once a day we prove that ledger against two outside sources: MockPay's settlement file and the bank statement."
* **Click:** point at **Unexplained** (Processor, In transit, Cash), then **Invariants**.
* **Say:** "Processor receivable, cash in transit, cash at the bank: three proofs, each $0.00 unexplained. Ten invariants pass. The two orders captured
  after MockPay's cutoff are reconciling items, not breaks: they settle tomorrow."

### 0:45-1:30: the raw files

* **Click:** in the **MockPay settlement** card, **View raw file** (opens the CSV in a new tab). Come back, then in the
  **Bank** card, **View raw file** (the BAI2).
* **Say (CSV):** "This is what the processor sends: one row per balance transaction, grouped by payout, with gross,
  fee and net. The payout row nets the rows above it; that is rule R3."
* **Say (BAI2):** "And this is the bank: BAI2 records. The 03 record carries opening and closing ledger balances and
  the credit and debit totals. The 49, 98 and 99 trailers carry control totals. We recompute every one before storing
  the file; a wrong total rejects it with a reason code."
* **Show:** the card's SHA-256 prefix. "Every file is fingerprinted: a file sent twice is ignored as a duplicate."

### 1:30-2:15: invariants and trial balance

* **Click:** **Invariants** tab.
* **Say:** "I1 to I10. Every entry balances. Lines are positive USD. The journal is append-only: the database has
  triggers that refuse updates and deletes, and we check the triggers exist. Trial balance is zero. One capture per
  paid order. And I7 to I9: each clearing account ties to its outside figure once open breaks are counted."
* **Click:** scroll to **Trial balance**.
* **Say:** "Debits equal credits, and the database refuses to commit an unbalanced entry in the first place."

### 2:15-3:00: a bad day

* **Click:** **Dashboard** → **Scenario**: *Bad day* → **Run**.
* **Say:** "Now every failure mode at once: a missed refund, fee drift, an unbooked dispute, an amount mismatch, missing
  items, a duplicate line, a payout held over the holiday, a failed payout, unexpected bank items and an ambiguous
  payout."
* **Click:** point at **Open breaks**, **Unexplained**, **Invariants**.
* **Say:** "Sixteen breaks. And still $0.00 unexplained, ten of ten invariants: each break stores exactly the amount it
  moves on each account, so the proof still closes."
* **Click:** **Break queue** tab.
* **Say:** "The queue: type, layer, amount, expected against actual, age in business days, SLA, owner, status and
  the suggested action."

### 3:00-4:15: two breaks up close

* **Click:** **Type**: *Fee mismatch* → first **BRK-n**.
* **Say:** "Three columns: our ledger, MockPay's line, the bank. The fee differs: not-equal marker, signed delta.
  Why it broke: R1 matched by payment id and the fee differs, with zero tolerance. Ledger effect: 1100 Processor
  Receivable down by the difference. Accounting owns it, SLA five business days."
* **Click:** close (×) → **Sign in** as admin (header) → **Type**: *Ambiguous match* → first **BRK-n**.
* **Say:** "Two payouts of the same amount and two unreferenced bank credits. The engine scores both candidates and
  refuses to guess."
* **Click:** **Match this** on the first candidate → note → **Propose**.
* **Say:** "A manual match resolves at once and books the deposit." Close, set **Status**: *Open*, open the sibling.
  "Its sibling now has one candidate left, and the suggestion says so."

### 4:15-5:15: write-off with maker-checker

* **Click (admin):** **Status**: *All statuses* → **Type**: *Amount mismatch* → open it → **Propose resolution** →
  *Write off* ("Requires approval" appears) → note → **Propose**.
* **Say:** "Write-offs and adjustments always need approval. Status: pending approval. I proposed it, so my Approve
  button is disabled, and the API would refuse it anyway with a four-eyes problem."
* **Click (checker profile):** open `/recon?view=breaks` (same run) → **Sign in** as the checker → **Type**:
  *Amount mismatch* → open it → **Approve**.
* **Say:** "A different admin approves. Written off: the write-off entry is booked, and the trail shows who proposed
  and who approved."

### 5:15-5:45: the next bank day

* **Click (checker or admin):** **Dashboard** → in the **Bank** card, **Advance bank day**.
* **Say:** "The payout held over the holiday reaches the bank on the next business day."
* **Click:** **Break queue** → **Status**: *Auto-cleared*.
* **Say:** "The in-transit break cleared itself as matched late. Nobody touched it."

### 5:45-6:30: the signed report

* **Click (admin):** **Report** tab → **Prepare**.
* **Say:** "The daily report: three-way proof, roll-forward, match results, aging, reconciling items, top breaks,
  adjustments, invariants. It downloads as Markdown, CSV or JSON."
* **Click (checker):** **Report** tab → **Review and lock**.
* **Say:** "Reviewed by someone else and frozen. This SHA-256 covers the exact Markdown text, and every download
  carries it in the `X-Report-SHA256` header."

### 6:30-7:00: idempotency reaches the ledger

* **Click:** **Orders** in the header → **Run duplicate storm**. The drawer opens on the new order.
* **Say:** "MockPay delivers the same success event five times at once. Applied once, four deduplicated."
* **Terminal:** copy the order id from the URL (`?order=`) and run:

  ```bash
  curl -s "https://<LEDGERLINE_HOST>/api/v1/ledger/entries?orderId=<orderId>"
  ```

* **Say:** "And in the ledger: exactly one capture. Duplicates die at the inbox, before they can reach the books."

## Questions buyers ask

**Why book the expected fee at capture instead of waiting for the processor's figure?**
The capture books revenue, the receivable and the fee from our own fee schedule
([`PostingRules.capture`](../../ledgerline-api/src/main/java/com/specshield/ledgerline/domain/ledger/PostingRules.java),
ADR 0007, D3). The settlement file then states the processor's fee, and any difference is a `FEE_MISMATCH` with its
effect on 1100. Taking the processor's number as given would hide fee drift; the `fee-drift` scenario shows it
surfacing.

**Why zero tolerance?**
Amounts are `long` cents end to end, so there is no rounding noise to absorb. A tolerance would let small systematic
errors, such as a fee increase of a few cents per payment, pass as matches.
[`ReconMatcher`](../../ledgerline-api/src/main/java/com/specshield/ledgerline/domain/recon/ReconMatcher.java) compares
exactly (ADR 0007, D8). A difference is a break with an owner, not a silent match.

**How is idempotency enforced?**
At every layer:
* webhooks, by the inbox unique key in the same transaction as the change
  ([`PaymentEventService`](../../ledgerline-api/src/main/java/com/specshield/ledgerline/application/PaymentEventService.java));
* journal entries, by a unique `(source_type, source_id)`;
* bank postings, by the bank line id;
* files, by their SHA-256;
* client `POST`s, by `Idempotency-Key` ([ADR 0005](../adr/0005-idempotency-key-design.md)).

`LedgerPostingIT` proves five concurrent deliveries leave one capture.

**How does this map to Stripe or Adyen reports?**
The MockPay itemized CSV is modelled on Stripe's itemized payout reconciliation columns (`automatic_payout_id`,
`balance_transaction_id`, `reporting_category`, gross, fee, net). ADR 0007 records that the format is unverified
against a real export. Connecting a real processor means writing a parser for its report that produces the same
`SettlementFile`, lines and payouts ([`domain.recon`](../../ledgerline-api/src/main/java/com/specshield/ledgerline/domain/recon/));
the matcher, breaks and proofs do not change. No Adyen mapping exists in this repository.

**How are BAI2 control totals validated?**
[`Bai2Parser`](../../ledgerline-api/src/main/java/com/specshield/ledgerline/domain/recon/Bai2Parser.java) recomputes
the file before anything is stored:
* the 49, 98 and 99 control totals and record counts;
* the 03 credit and debit totals (codes 100 and 400) against the 16 records;
* opening + credits − debits = closing.

A mismatch rejects the file with a reason such as `CONTROL_TOTAL_MISMATCH_49` and the record number
(`Bai2ParserTest`; [runbook](../runbook.md#reconciliation-operations)).

**What changes for camt.053?**
camt.053 is an ISO 20022 XML statement, not supported here. It would need a new parser that produces the same
`BankStatement` and lines. Its balances and entries map onto the opening and closing balances and the credit and debit
lines. Its bank transaction codes would replace the BAI2 type codes used for direction, and references would come from
its remittance fields. Multi-account statements would also need the single-account limit lifted.
Matching, breaks and proofs work on the parsed statement and would not change.

## What is synthetic

* **Processor.** MockPay is an in-process simulator, not a real processor. Its settlement and balance files are
  generated, in a format modelled on, not copied from, a real processor.
* **Bank.** "SYNTHETIC BANK": sender `SYNTHBK1`, receiver `LEDGERLN`, account `000123456789`. It is not a real bank,
  routing number or account.
* **Identifiers.** Payment, payout, balance-transaction and account ids (`mp_…`, `po_…`, `txn_…`, `mp_acct_…`) are
  derived from hashes, and the descriptor is `MOCKPAY`.
* **Fees.** The fee schedule (290 bps + 30 cents, dispute fee 15.00) is a demo rule, not any processor's pricing.
* **Calendar.** The business day (2026-12-24), the cutoffs and the holidays are demo settings.
* **Policy.** Break severities, owners, SLAs, resolution codes and the approval threshold are SpecShield demo policy.
* **Accounts.** The admin and checker accounts are synthetic local accounts.
* **Orders.** The orders, customers and amounts are generated; no real payments or personal data are involved.
