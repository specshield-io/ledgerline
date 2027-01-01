import type {
  Order,
  OutboxMessage,
  ReconBreakRow,
  ReconReportDto,
  ReconRunDetail,
  ReconRunSummary,
  TimelineEntry,
  TrialBalance,
} from "../api/client";

const NOW = new Date().toISOString();

export function order(overrides: Partial<Order> & Pick<Order, "id" | "status">): Order {
  return {
    merchantRef: `demo-${overrides.id.slice(-4)}`,
    amountMinor: 2599,
    currency: "USD",
    refundedMinor: 0,
    version: 1,
    createdAt: NOW,
    updatedAt: NOW,
    lastProviderEventAt: null,
    ...overrides,
  };
}

export const ORDERS: Order[] = [
  order({
    id: "019bc119-0100-7000-8000-00000000a001",
    status: "PAID",
    merchantRef: "demo-1001",
    amountMinor: 4599,
  }),
  order({ id: "019bc119-0100-7000-8000-00000000a002", status: "PAYMENT_PENDING", merchantRef: "demo-1002" }),
  order({
    id: "019bc119-0100-7000-8000-00000000a003",
    status: "CANCELLED",
    merchantRef: "demo-1003",
    amountMinor: 999,
  }),
];

export function entry(overrides: Partial<TimelineEntry> & Pick<TimelineEntry, "kind">): TimelineEntry {
  return {
    at: "2026-01-15T10:00:00Z",
    source: "AUDIT",
    detail: {},
    actor: "provider:mockpay",
    correlationId: null,
    providerEventId: null,
    outcome: null,
    ...overrides,
  };
}

export function outboxMessage(
  overrides: Partial<OutboxMessage> & Pick<OutboxMessage, "id" | "status">,
): OutboxMessage {
  return {
    aggregateId: "019bc119-0100-7000-8000-00000000a001",
    eventType: "order.paid",
    payload: {},
    attempts: 8,
    nextAttemptAt: NOW,
    lastError: "HTTP 500 from merchant endpoint",
    createdAt: NOW,
    deliveredAt: null,
    ...overrides,
  };
}

// ---- Reconciliation: synthetic processor account, payouts and SYNTHETIC BANK statement ----------------------------

export const RECON_RUN_ID = "0194a1b2-c3d4-7e5f-8a6b-00000000c001";
export const RECON_ACCOUNT = "mp_acct_7f3a9c21";

export const RECON_STATS: Record<string, number> = {
  ledgerItems: 42,
  settlementLines: 45,
  bankLines: 3,
  eligibleCount: 48,
  autoMatchedCount: 38,
  autoMatchRateCountBps: 7916,
  autoMatchRateValueBps: 8262,
  openBreaks: 2,
  openBreaksMinor: 123_456,
  inTransitMinor: 47_442,
  unexplainedProcessorMinor: 0,
  unexplainedInTransitMinor: 0,
  unexplainedCashMinor: 0,
  invariantsPassed: 10,
  invariantsFailed: 0,
  invariantsNotApplicable: 0,
  settlementReceivedAtEpochMs: Date.parse("2026-12-28T15:00:00Z"),
  bankReceivedAtEpochMs: Date.parse("2026-12-28T15:00:00Z"),
};

export function reconRun(overrides: Partial<ReconRunDetail> = {}): ReconRunDetail {
  return {
    id: RECON_RUN_ID,
    scenario: "bad-day",
    processorAccountId: RECON_ACCOUNT,
    businessDate: "2026-12-24",
    status: "COMPLETED",
    startedAt: "2026-12-28T15:00:00Z",
    finishedAt: "2026-12-28T15:00:02Z",
    stats: RECON_STATS,
    failureDetail: null,
    settlementFileName: `mockpay_settlement_${RECON_ACCOUNT}_20261224.csv`,
    bankFileName: "synthetic_bank_000123456789_20261224.bai2",
    bankFormat: "BAI2",
    bankStatementAsOf: "2026-12-24",
    bankDaysDelivered: 1,
    bankDaysTotal: 2,
    reconcilingItems: [],
    preparedBy: null,
    preparedAt: null,
    reviewedBy: null,
    reviewedAt: null,
    reportSha256: null,
    ...overrides,
  };
}

export function reconRunSummary(run: ReconRunDetail = reconRun()): ReconRunSummary {
  return {
    id: run.id,
    scenario: run.scenario,
    processorAccountId: run.processorAccountId,
    businessDate: run.businessDate,
    status: run.status,
    startedAt: run.startedAt,
    finishedAt: run.finishedAt,
    stats: run.stats,
  };
}

export function breakRow(overrides: Partial<ReconBreakRow> & Pick<ReconBreakRow, "id">): ReconBreakRow {
  return {
    layer: "L1",
    breakType: "FEE_MISMATCH",
    severity: "SEV3",
    status: "OPEN",
    ownerTeam: "ACCOUNTING",
    orderId: null,
    paymentId: "mp_2cc9f9508b915ced9a14823b",
    payoutId: "po_6f1a21ff3ffed394c9c90f42",
    expectedMinor: 733,
    actualMinor: 782,
    amountMinor: 49,
    ledgerEffects: { "1100": -49 },
    openedAt: "2026-12-28T15:00:00Z",
    ageBusinessDays: 0,
    agingBucket: "0-1",
    slaDueAt: "2027-01-04T23:59:59Z",
    slaBreached: false,
    expectedBy: null,
    suggestedAction: null,
    topCandidateScore: null,
    resolutionCode: null,
    version: 0,
    ...overrides,
  };
}

export const BREAKS: ReconBreakRow[] = [
  breakRow({ id: 1 }),
  breakRow({
    id: 2,
    layer: "L2",
    breakType: "AMBIGUOUS_MATCH",
    status: "PENDING_APPROVAL",
    ownerTeam: "PAYMENTS_OPS",
    paymentId: null,
    payoutId: "po_07518bc8267bc3ffd8272f89",
    expectedMinor: 23_721,
    actualMinor: null,
    amountMinor: 23_721,
    ledgerEffects: { "1000": 23_721 },
    ageBusinessDays: 5,
    agingBucket: "4-7",
    slaDueAt: "2026-12-30T23:59:59Z",
    slaBreached: true,
    suggestedAction: "PICK_CANDIDATE",
    topCandidateScore: 80,
  }),
];

export const RECON_REPORT = {
  header: {
    runId: RECON_RUN_ID,
    scenario: "bad-day",
    processorAccountId: RECON_ACCOUNT,
    businessDate: "2026-12-24",
    status: "COMPLETED",
    generatedAt: "2026-12-28T15:00:00Z",
    settlementFile: {
      name: `mockpay_settlement_${RECON_ACCOUNT}_20261224.csv`,
      sha256: "a".repeat(64),
      receivedAt: "2026-12-28T15:00:00Z",
    },
    bankFile: {
      name: "synthetic_bank_000123456789_20261224.bai2",
      format: "BAI2",
      accountRef: "000123456789",
      asOfDate: "2026-12-24",
      asOfModifier: 2,
      sha256: "b".repeat(64),
      receivedAt: "2026-12-28T15:00:00Z",
    },
  },
  proofs: [
    {
      accountCode: "1000",
      name: "Cash",
      ledgerBalanceMinor: 1,
      externalLabel: "Bank closing ledger balance",
      externalMinor: 1_917_549,
      explainedByOpenBreaksMinor: 0,
      openBreakCount: 0,
      unexplainedMinor: 0,
    },
  ],
  matchResults: [
    {
      layer: "L1",
      eligibleCount: 44,
      autoMatchedCount: 36,
      autoMatchedMinor: 1,
      manualCount: 0,
      openBreakCount: 1,
      openBreakMinor: 49,
    },
    {
      layer: "L2",
      eligibleCount: 4,
      autoMatchedCount: 2,
      autoMatchedMinor: 1,
      manualCount: 0,
      openBreakCount: 1,
      openBreakMinor: 1,
    },
    {
      layer: "L3",
      eligibleCount: 4,
      autoMatchedCount: 4,
      autoMatchedMinor: 0,
      manualCount: 0,
      openBreakCount: 0,
      openBreakMinor: 0,
    },
  ],
  autoMatchRateCountBps: 7916,
  autoMatchRateValueBps: 8262,
  breaksByTypeAndAge: [],
  reconcilingItems: [],
  topOpenBreaks: [],
  adjustments: [],
  invariants: [],
  signOff: { locked: false },
} as unknown as ReconReportDto;

export const TRIAL_BALANCE = {
  processorAccountId: RECON_ACCOUNT,
  rows: [
    {
      accountCode: "1000",
      name: "Cash",
      accountType: "ASSET",
      normalSide: "D",
      debitsMinor: 1_873_607,
      creditsMinor: 0,
      balanceMinor: 1_873_607,
    },
    {
      accountCode: "1010",
      name: "Cash in transit",
      accountType: "ASSET",
      normalSide: "D",
      debitsMinor: 84_831,
      creditsMinor: 0,
      balanceMinor: 84_831,
    },
    {
      accountCode: "1100",
      name: "Receivable",
      accountType: "ASSET",
      normalSide: "D",
      debitsMinor: 75_721,
      creditsMinor: 0,
      balanceMinor: 75_721,
    },
  ],
  totalDebitsMinor: 2_034_159,
  totalCreditsMinor: 2_034_159,
} as TrialBalance;
