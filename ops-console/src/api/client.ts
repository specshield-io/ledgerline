import createClient from "openapi-fetch";
import type { components, paths } from "./schema";

/** API types with every field present (springdoc does not mark them required; the API always sends them). */
type Schema<K extends keyof components["schemas"]> = Required<components["schemas"][K]>;
export type Order = Schema<"Order">;
export type OrderStatus = Order["status"];
/** JSON objects the generator types as empty (Record<string, never>): their shape depends on the kind. */
type Json = Record<string, unknown>;
export type TimelineEntry = Omit<Schema<"TimelineEntry">, "detail"> & { detail: Json };
export type OrderDelivery = Schema<"OrderDelivery">;
export type OutboxMessage = Omit<Schema<"OutboxMessage">, "payload"> & { payload: Json };
export type OutboxStatus = OutboxMessage["status"];
export type Stats = Schema<"Stats">;
export type BrowserMonitoring = Schema<"BrowserMonitoring">;
/** sentry is null when browser error reporting is off (the OpenAPI 3.1 document does not say so). */
export type Meta = Omit<Schema<"Meta">, "sentry"> & { sentry: BrowserMonitoring | null };
export type ScenarioRun = Schema<"ScenarioRun">;
export type ScenarioRunStarted = Schema<"ScenarioRunStarted">;

// Reconciliation and ledger (ADR 0007). The names on the left are the console's; on the right, the generated schemas.
export type ReconScenarioInfo = Schema<"ReconScenario">;
export type ReconRunAccepted = Schema<"ReconRunAccepted">;
export type ReconRunSummary = Schema<"ReconRunSummary">;
export type ReconRunDetail = Schema<"ReconRunDetail">;
export type ReconRunStatus = ReconRunDetail["status"];
export type ReconcilingItem = Schema<"ReconcilingItem">;
export type ReconBankDayAdvanced = Schema<"ReconBankDayAdvanced">;
export type ReconBreakRow = Schema<"ReconBreakRow">;
export type ReconBreakDetail = Schema<"ReconBreakDetail">;
export type BreakStatus = ReconBreakRow["status"];
export type BreakType = ReconBreakRow["breakType"];
export type BreakLayer = ReconBreakRow["layer"];
export type Severity = ReconBreakRow["severity"];
export type OwnerTeam = ReconBreakRow["ownerTeam"];
export type AgingBucket = ReconBreakRow["agingBucket"];
export type BankFormat = NonNullable<ReconRunDetail["bankFormat"]>;
export type InvariantReport = Schema<"InvariantReport">;
export type InvariantResult = Schema<"InvariantResult">;
export type InvariantStatus = InvariantResult["status"];
export type TrialBalance = Schema<"TrialBalance">;
export type JournalEntryList = Schema<"JournalEntryList">;
export type ReconReportDto = Schema<"ReconReport">;
export type ReconLedgerSide = Schema<"ReconLedgerSide">;
export type ReconProcessorSide = Schema<"ReconProcessorSide">;
export type ReconBankSide = Schema<"ReconBankSide">;
export type ReconMatchCandidate = Schema<"ReconMatchCandidate">;
export type ReconRuleAttempt = Schema<"ReconRuleAttempt">;
export type ReconBreakEvent = Schema<"ReconBreakEvent">;
/** The break detail with its nested parts complete; a side the break has no record for is null. */
export type ReconBreakView = Omit<
  ReconBreakDetail,
  "ledgerSide" | "processorSide" | "bankSide" | "candidates" | "rulesTried" | "events"
> & {
  ledgerSide: ReconLedgerSide | null;
  processorSide: ReconProcessorSide | null;
  bankSide: ReconBankSide | null;
  candidates: ReconMatchCandidate[];
  rulesTried: ReconRuleAttempt[];
  events: ReconBreakEvent[];
};
export type ReportProof = Schema<"ReportProof">;
export type ReportLayerResult = Schema<"ReportLayerResult">;
export type ReportAgingRow = Schema<"ReportAgingRow">;
export type ReportItem = Schema<"ReportItem">;
export type ReportOpenBreak = Schema<"ReportOpenBreak">;
export type ReportAdjustment = Schema<"ReportAdjustment">;
export type ReportSignOff = Schema<"ReportSignOff">;
export type ReportRollForward = Schema<"ReportRollForward">;
export type TrialBalanceRow = Schema<"TrialBalanceRow">;
export type JournalEntry = Schema<"JournalEntry">;
export type ReconAssignRequest = components["schemas"]["ReconAssignRequest"];
export type ReconProposeRequest = components["schemas"]["ReconProposeRequest"];
export type ReconApproveRequest = components["schemas"]["ReconApproveRequest"];
export type ReconRejectRequest = components["schemas"]["ReconRejectRequest"];

export interface Credentials {
  username: string;
  password: string;
}

/** Only kept in memory: a reload signs the operator out. */
let credentials: Credentials | null = null;

export function setCredentials(next: Credentials | null): void {
  credentials = next;
}

export const api = createClient<paths>({
  baseUrl: typeof window === "undefined" ? "http://localhost" : window.location.origin,
  // Looked up per request rather than captured once, so instrumentation (MSW in tests) is always honoured.
  fetch: (request) => globalThis.fetch(request),
});

api.use({
  onRequest({ request }) {
    // Tells the API not to send a Basic challenge, so the browser never opens its own login prompt.
    request.headers.set("X-Requested-With", "XMLHttpRequest");
    if (credentials && new URL(request.url).pathname.startsWith("/api/v1/admin/")) {
      const token = btoa(`${credentials.username}:${credentials.password}`);
      request.headers.set("Authorization", `Basic ${token}`);
    }
    return request;
  },
});

/** An HTTP error answer from the API (problem+json), as opposed to the API being unreachable. */
export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly type: string | undefined,
    readonly title: string,
    readonly detail: string | undefined,
    readonly retryAfterSeconds: number | undefined,
  ) {
    super(detail ?? title);
    this.name = "ApiError";
  }
}

/** The API could not be reached at all (network error, proxy down, 502/503/504). */
export function isApiDown(error: unknown): boolean {
  if (error instanceof ApiError) {
    return error.status === 502 || error.status === 503 || error.status === 504;
  }
  return error instanceof TypeError;
}

interface Problem {
  type?: string;
  title?: string;
  detail?: string;
}

/** Returns the data of a successful answer, or throws {@link ApiError}. */
export async function unwrap<T>(
  call: Promise<{ data?: T; error?: unknown; response: Response }>,
): Promise<NonNullable<T>> {
  const { data, error, response } = await call;
  if (response.ok && data !== undefined && data !== null) {
    return data as NonNullable<T>;
  }
  const problem = (error ?? {}) as Problem;
  const retryAfter = response.headers.get("Retry-After");
  throw new ApiError(
    response.status,
    problem.type,
    problem.title ?? response.statusText ?? "Request failed",
    problem.detail,
    retryAfter ? Number(retryAfter) : undefined,
  );
}

/**
 * A fresh Idempotency-Key. Built from crypto.getRandomValues, which works on any origin; crypto.randomUUID exists only in
 * secure contexts (HTTPS or localhost), so it would fail when the console is opened over plain HTTP by host name.
 */
export function newIdempotencyKey(): string {
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  return `console-${Array.from(bytes, (b) => b.toString(16).padStart(2, "0")).join("")}`;
}
