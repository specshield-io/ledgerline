import type {
  AgingBucket,
  BreakLayer,
  BreakType,
  InvariantResult,
  OwnerTeam,
  ReconBreakDetail,
} from "../api/client";

/** A reconciliation scenario as the console explains it. Separate from the chaos SCENARIOS in scenarios.ts. */
export interface ReconScenarioCopy {
  slug: string;
  title: string;
  explanation: string;
  watchFor: string;
}

/** The scenario the picker starts on. */
export const DEFAULT_RECON_SCENARIO: ReconScenarioCopy = {
  slug: "clean-day",
  title: "Clean day",
  explanation: "40 orders captured, one partial refund, one MockPay payout that the bank credits.",
  watchFor: "No breaks. Two orders captured after MockPay's cutoff show as reconciling items, not breaks.",
};

/** The 13 deterministic scenarios (ADR 0007, D12), in the order the API lists them. */
export const RECON_SCENARIOS: ReconScenarioCopy[] = [
  DEFAULT_RECON_SCENARIO,
  {
    slug: "missed-refund",
    title: "Missed refund",
    explanation: "MockPay refunded $20.00 on an order the ledger never refunded.",
    watchFor: "One Refund not booked break whose effect on 1100 explains the whole processor difference.",
  },
  {
    slug: "fee-drift",
    title: "Fee drift",
    explanation: "MockPay charged 310 bps instead of 290 on three orders.",
    watchFor: "Three Fee mismatch breaks owned by Accounting.",
  },
  {
    slug: "unbooked-dispute",
    title: "Unbooked dispute",
    explanation: "A chargeback and its dispute fee were settled by MockPay but never booked.",
    watchFor: "A Dispute not booked break routed to Risk.",
  },
  {
    slug: "amount-mismatch",
    title: "Amount mismatch",
    explanation: "MockPay settled one order for $4.99 less than the ledger captured.",
    watchFor: "An Amount mismatch break with the expected and actual net side by side.",
  },
  {
    slug: "missing-items",
    title: "Missing items",
    explanation: "MockPay settled a charge the ledger never saw, and left out one the ledger captured.",
    watchFor: "Missing in ledger and Missing at processor, with opposite effects on 1100.",
  },
  {
    slug: "duplicate-settlement-line",
    title: "Duplicate settlement line",
    explanation: "The settlement file repeats one balance transaction.",
    watchFor: "A Duplicate settlement line break, and the payout no longer nets to its delivered lines.",
  },
  {
    slug: "holiday-in-transit",
    title: "Holiday in transit",
    explanation: "A late payout falls on the holiday and reaches the bank on the next business day.",
    watchFor: "Payout in transit, then Auto-cleared after you advance a bank day.",
  },
  {
    slug: "payout-failed",
    title: "Payout failed",
    explanation: "A payout booked from its notification was reversed by MockPay and never reached the bank.",
    watchFor: "A SEV1 Payout reversal not booked break.",
  },
  {
    slug: "unexpected-bank-items",
    title: "Unexpected bank items",
    explanation: "The bank shows a customer ACH credit and a monthly service fee.",
    watchFor: "Unexpected bank credit (booked to suspense) and Unexpected bank debit.",
  },
  {
    slug: "ambiguous-payout",
    title: "Ambiguous payout",
    explanation: "Two payouts of the same amount arrive as two unreferenced MOCKPAY credits.",
    watchFor: "Two Ambiguous match breaks with two candidates each; the engine never picks one.",
  },
  {
    slug: "bank-file-resend",
    title: "Bank file resend",
    explanation: "The bank sends the same file twice, then a corrected one.",
    watchFor: "Advancing ignores the resend as a duplicate; the next advance supersedes the statement.",
  },
  {
    slug: "bad-day",
    title: "Bad day",
    explanation: "Every problem above at once, except the clean day and the file resend.",
    watchFor: "Sixteen breaks, one in transit, and every unexplained difference still $0.00.",
  },
];

export const BREAK_TYPE_LABEL: Record<BreakType, string> = {
  MISSING_IN_LEDGER: "Missing in ledger",
  MISSING_AT_PROCESSOR: "Missing at processor",
  AMOUNT_MISMATCH: "Amount mismatch",
  FEE_MISMATCH: "Fee mismatch",
  REFUND_NOT_BOOKED: "Refund not booked",
  DISPUTE_NOT_BOOKED: "Dispute not booked",
  PAYOUT_REVERSAL_NOT_BOOKED: "Payout reversal not booked",
  DUPLICATE_SETTLEMENT_LINE: "Duplicate settlement line",
  PAYOUT_NETTING_DIFFERENCE: "Payout netting difference",
  PAYOUT_IN_TRANSIT: "Payout in transit",
  PAYOUT_OVERDUE: "Payout overdue",
  PAYOUT_AMOUNT_MISMATCH: "Payout amount mismatch",
  AMBIGUOUS_MATCH: "Ambiguous match",
  UNEXPECTED_BANK_CREDIT: "Unexpected bank credit",
  UNEXPECTED_BANK_DEBIT: "Unexpected bank debit",
  CLEARING_NOT_EXPLAINED: "Clearing not explained",
  CASH_VARIANCE: "Cash variance",
  SUSPENSE_AGED: "Suspense aged",
};

export const BREAK_TYPES = Object.keys(BREAK_TYPE_LABEL) as BreakType[];

export const LAYER_LABEL: Record<BreakLayer, string> = {
  L1: "Ledger ↔ MockPay",
  L2: "MockPay payout ↔ Bank",
  L3: "Balance proof",
};

export const LAYERS = Object.keys(LAYER_LABEL) as BreakLayer[];

export const OWNER_LABEL: Record<OwnerTeam, string> = {
  PAYMENTS_OPS: "Payments ops",
  ENGINEERING: "Engineering",
  ACCOUNTING: "Accounting",
  RISK: "Risk",
};

export const OWNERS = Object.keys(OWNER_LABEL) as OwnerTeam[];

export const AGING_BUCKETS: AgingBucket[] = ["0-1", "2-3", "4-7", "8-30", ">30"];

const currencies = new Map<string, Intl.NumberFormat>();

/** Minor units to "$1,234.56" / "-$9.34". For display only: amounts stay integer cents everywhere else. */
export function formatMinor(minor: number, currency = "USD"): string {
  let format = currencies.get(currency);
  if (!format) {
    format = new Intl.NumberFormat("en-US", { style: "currency", currency });
    currencies.set(currency, format);
  }
  return format.format(minor / 100);
}

/** Basis points to a percentage with two decimals, in integer arithmetic: 9375 is "93.75%". */
export function formatBps(bps: number): string {
  const sign = bps < 0 ? "-" : "";
  const magnitude = Math.abs(Math.trunc(bps));
  return `${sign}${Math.trunc(magnitude / 100)}.${String(magnitude % 100).padStart(2, "0")}%`;
}

/** The synthetic chart of accounts (ADR 0007, D2), for ledger effects and balances. */
export const ACCOUNT_NAME: Record<string, string> = {
  "1000": "Cash - Operating Bank",
  "1010": "Cash in Transit",
  "1100": "Processor Receivable",
  "1900": "Suspense",
  "3000": "Opening Balance Equity",
  "4000": "Sales Revenue",
  "4900": "Refunds and Chargebacks",
  "6000": "Processor Fees",
  "6010": "Dispute Fees",
  "6020": "Bank Fees",
  "6900": "Reconciliation Write-offs",
};

export type ResolutionCode = NonNullable<ReconBreakDetail["resolutionCode"]>;

export const RESOLUTION_LABEL: Record<ResolutionCode, string> = {
  MATCHED_MANUALLY: "Matched manually",
  MATCHED_LATE: "Matched late",
  BOOKED_ADJUSTMENT: "Booked adjustment",
  WRITE_OFF: "Write off",
  PSP_ERROR_CLAIMED: "Claim from MockPay (PSP error)",
  BANK_ERROR_CLAIMED: "Claim from the bank (bank error)",
  DUPLICATE_IGNORED: "Ignore the duplicate",
};

/** A signed delta with an explicit sign: "+$0.11", "-$4.99", "$0.00". */
export function formatDelta(minor: number): string {
  return minor > 0 ? `+${formatMinor(minor)}` : formatMinor(minor);
}

/** Cents with a typographic minus for negatives ("−$0.33"), as in the ledger-effect lines. */
export function formatSignedMinor(minor: number): string {
  return minor < 0 ? `−${formatMinor(-minor)}` : formatMinor(minor);
}

const utc = new Intl.DateTimeFormat("en-GB", {
  day: "2-digit",
  month: "short",
  year: "numeric",
  hour: "2-digit",
  minute: "2-digit",
  timeZone: "UTC",
});

/** An instant as "28 Dec 2026, 15:00 UTC". */
export function formatUtc(instant: string): string {
  return `${utc.format(new Date(instant))} UTC`;
}

/** The statuses a break cannot leave. */
export const TERMINAL_BREAK_STATUSES = new Set(["RESOLVED", "AUTO_CLEARED", "WRITTEN_OFF"]);

/** An invariant's expected or actual figure: a count for I1, I2, I5, I6 and I10, money for the others, "—" if none. */
export function formatInvariantFigure(minor: number | null | undefined, code: string): string {
  if (minor === null || minor === undefined) return "—";
  return ["I1", "I2", "I5", "I6", "I10"].includes(code) ? String(minor) : formatMinor(minor);
}

/** Summary such as "9 of 10 pass · 1 not applicable". */
export function invariantSummary(results: InvariantResult[]): string {
  const count = (status: InvariantResult["status"]) => results.filter((r) => r.status === status).length;
  const parts = [`${count("PASS")} of ${results.length} pass`];
  if (count("FAIL") > 0) parts.push(`${count("FAIL")} fail`);
  if (count("NOT_APPLICABLE") > 0) parts.push(`${count("NOT_APPLICABLE")} not applicable`);
  return parts.join(" · ");
}
