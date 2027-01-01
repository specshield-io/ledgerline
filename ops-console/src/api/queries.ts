import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import {
  api,
  newIdempotencyKey,
  unwrap,
  type BankFormat,
  type BreakLayer,
  type BreakStatus,
  type BreakType,
  type InvariantReport,
  type JournalEntryList,
  type Meta,
  type ReconApproveRequest,
  type ReconAssignRequest,
  type ReconBankDayAdvanced,
  type ReconBreakDetail,
  type ReconBreakView,
  type ReconBreakRow,
  type ReconProposeRequest,
  type ReconRejectRequest,
  type ReconReportDto,
  type ReconRunAccepted,
  type ReconRunDetail,
  type ReconRunSummary,
  type ReconScenarioInfo,
  type Order,
  type OrderDelivery,
  type OrderStatus,
  type OutboxMessage,
  type OutboxStatus,
  type ScenarioRun,
  type ScenarioRunStarted,
  type Stats,
  type TrialBalance,
  type TimelineEntry,
} from "./client";

/** Polling: fast while a scenario runs (the timeline changes every few hundred ms), slow otherwise. */
export const FAST_POLL_MS = 1_000;
export const SLOW_POLL_MS = 5_000;

export function useOrders(status: OrderStatus | undefined) {
  return useQuery({
    queryKey: ["orders", status ?? "ALL"],
    queryFn: async () => {
      const page = await unwrap(
        api.GET("/api/v1/orders", { params: { query: { size: 100, ...(status ? { status } : {}) } } }),
      );
      return (page.items ?? []) as Order[];
    },
    refetchInterval: SLOW_POLL_MS,
  });
}

export function useOrder(id: string | null, fast: boolean) {
  return useQuery({
    queryKey: ["order", id],
    enabled: id !== null,
    queryFn: async () =>
      (await unwrap(api.GET("/api/v1/orders/{id}", { params: { path: { id: id ?? "" } } }))) as Order,
    refetchInterval: fast ? FAST_POLL_MS : SLOW_POLL_MS,
  });
}

export function useTimeline(id: string | null, fast: boolean) {
  return useQuery({
    queryKey: ["timeline", id],
    enabled: id !== null,
    queryFn: async () =>
      (await unwrap(
        api.GET("/api/v1/orders/{id}/timeline", { params: { path: { id: id ?? "" } } }),
      )) as TimelineEntry[],
    refetchInterval: fast ? FAST_POLL_MS : SLOW_POLL_MS,
  });
}

export function useDeliveries(id: string | null, fast: boolean) {
  return useQuery({
    queryKey: ["deliveries", id],
    enabled: id !== null,
    queryFn: async () =>
      (await unwrap(
        api.GET("/api/v1/orders/{id}/deliveries", { params: { path: { id: id ?? "" } } }),
      )) as OrderDelivery[],
    // Notifications change more slowly than the timeline; half the rate keeps a visitor well inside the limit.
    refetchInterval: fast ? 2 * FAST_POLL_MS : SLOW_POLL_MS,
  });
}

export function useStats() {
  return useQuery({
    queryKey: ["stats"],
    queryFn: async () => (await unwrap(api.GET("/api/v1/stats"))) as Stats,
    refetchInterval: SLOW_POLL_MS,
  });
}

export function useMeta() {
  return useQuery({
    queryKey: ["meta"],
    queryFn: async () => (await unwrap(api.GET("/api/v1/meta"))) as Meta,
    staleTime: Infinity,
  });
}

export function useScenarioRun(runId: string) {
  return useQuery({
    queryKey: ["run", runId],
    queryFn: async () =>
      (await unwrap(api.GET("/api/v1/chaos/runs/{id}", { params: { path: { id: runId } } }))) as ScenarioRun,
    refetchInterval: (query) => (query.state.data?.status === "RUNNING" ? 2 * FAST_POLL_MS : false),
  });
}

export function useStartScenario() {
  return useMutation({
    mutationFn: async (name: string) =>
      (await unwrap(
        api.POST("/api/v1/chaos/scenarios/{name}", {
          params: { path: { name }, header: { "Idempotency-Key": newIdempotencyKey() } },
        }),
      )) as ScenarioRunStarted,
  });
}

export function useOutbox(status: OutboxStatus | undefined, enabled: boolean) {
  return useQuery({
    queryKey: ["outbox", status ?? "ALL"],
    enabled,
    queryFn: async () => {
      const page = await unwrap(
        api.GET("/api/v1/admin/outbox", {
          params: { query: { size: 100, ...(status ? { status } : {}) } },
        }),
      );
      return (page.items ?? []) as OutboxMessage[];
    },
    refetchInterval: SLOW_POLL_MS,
  });
}

export function useReplay() {
  const queries = useQueryClient();
  return useMutation({
    mutationFn: async (id: number) =>
      (await unwrap(
        api.POST("/api/v1/admin/outbox/{id}/replay", {
          params: { path: { id }, header: { "Idempotency-Key": newIdempotencyKey() } },
        }),
      )) as OutboxMessage,
    onSuccess: () => queries.invalidateQueries({ queryKey: ["outbox"] }),
  });
}

// ---- Reconciliation (ADR 0007) -------------------------------------------------------------------------------------
//
// Polling budget: of the hooks below only useReconRun polls, every FAST_POLL_MS and only while its run is RUNNING (a
// few seconds per scenario start). Everything else loads once and is refreshed by invalidation: when the run leaves
// RUNNING, and after every mutation. The steady-state budget (about 150 requests a minute) is therefore unchanged.

export function useReconScenarios() {
  return useQuery({
    queryKey: ["recon", "scenarios"],
    queryFn: async () => (await unwrap(api.GET("/api/v1/recon/scenarios"))) as ReconScenarioInfo[],
    staleTime: Infinity,
  });
}

export function useStartReconScenario() {
  const queries = useQueryClient();
  return useMutation({
    mutationFn: async ({ slug, bankFormat }: { slug: string; bankFormat: BankFormat }) =>
      (await unwrap(
        api.POST("/api/v1/recon/scenarios/{slug}", {
          params: {
            path: { slug },
            query: { bankFormat },
            header: { "Idempotency-Key": newIdempotencyKey() },
          },
        }),
      )) as ReconRunAccepted,
    onSuccess: () => queries.invalidateQueries({ queryKey: ["recon", "runs"] }),
  });
}

export function useReconRuns() {
  return useQuery({
    queryKey: ["recon", "runs"],
    queryFn: async () => (await unwrap(api.GET("/api/v1/recon/runs"))) as ReconRunSummary[],
  });
}

/** Polls only while the run is RUNNING (seeding, files and matching take a few seconds). */
export function useReconRun(id: string | null) {
  return useQuery({
    queryKey: ["recon", "run", id],
    enabled: id !== null,
    queryFn: async () =>
      (await unwrap(
        api.GET("/api/v1/recon/runs/{id}", { params: { path: { id: id ?? "" } } }),
      )) as ReconRunDetail,
    refetchInterval: (query) => (query.state.data?.status === "RUNNING" ? FAST_POLL_MS : false),
  });
}

/** Everything a run's change can move: the run, its breaks, its report and the ledger views. */
function invalidateRecon(queries: ReturnType<typeof useQueryClient>) {
  return Promise.all([
    queries.invalidateQueries({ queryKey: ["recon"] }),
    queries.invalidateQueries({ queryKey: ["ledger"] }),
  ]);
}

export function useAdvanceBankDay(runId: string) {
  const queries = useQueryClient();
  return useMutation({
    mutationFn: async () =>
      (await unwrap(
        api.POST("/api/v1/recon/runs/{id}/advance-bank-day", {
          params: { path: { id: runId }, header: { "Idempotency-Key": newIdempotencyKey() } },
        }),
      )) as ReconBankDayAdvanced,
    onSuccess: () => invalidateRecon(queries),
  });
}

export interface BreakFilters {
  status?: BreakStatus;
  type?: BreakType;
  layer?: BreakLayer;
}

/** No polling: refreshed when the run leaves RUNNING (ReconPage) and after break or bank-day mutations. */
export function useReconBreaks(runId: string | null, filters: BreakFilters = {}) {
  return useQuery({
    queryKey: ["recon", "breaks", runId, filters.status ?? "", filters.type ?? "", filters.layer ?? ""],
    enabled: runId !== null,
    queryFn: async () =>
      (await unwrap(
        api.GET("/api/v1/recon/runs/{id}/breaks", {
          params: {
            path: { id: runId ?? "" },
            query: {
              ...(filters.status ? { status: filters.status } : {}),
              ...(filters.type ? { type: filters.type } : {}),
              ...(filters.layer ? { layer: filters.layer } : {}),
            },
          },
        }),
      )) as ReconBreakRow[],
  });
}

export function useReconBreak(id: number | null) {
  return useQuery({
    queryKey: ["recon", "break", id],
    enabled: id !== null,
    queryFn: async () =>
      (await unwrap(
        api.GET("/api/v1/recon/breaks/{id}", { params: { path: { id: id ?? 0 } } }),
      )) as unknown as ReconBreakView,
  });
}

export function useLedgerInvariants(processorAccountId: string | null) {
  return useQuery({
    queryKey: ["ledger", "invariants", processorAccountId],
    enabled: processorAccountId !== null,
    queryFn: async () =>
      (await unwrap(
        api.GET("/api/v1/ledger/invariants", {
          params: { query: { processorAccountId: processorAccountId ?? undefined } },
        }),
      )) as InvariantReport,
  });
}

export function useTrialBalance(processorAccountId: string | null) {
  return useQuery({
    queryKey: ["ledger", "trial-balance", processorAccountId],
    enabled: processorAccountId !== null,
    queryFn: async () =>
      (await unwrap(
        api.GET("/api/v1/ledger/trial-balance", {
          params: { query: { processorAccountId: processorAccountId ?? undefined } },
        }),
      )) as TrialBalance,
  });
}

/** Journal entries of an order, or of the processor account; loaded on demand (no polling). */
export function useLedgerEntries(filter: { orderId?: string; processorAccountId?: string } | null) {
  return useQuery({
    queryKey: ["ledger", "entries", filter?.orderId ?? "", filter?.processorAccountId ?? ""],
    enabled: filter !== null,
    queryFn: async () =>
      (await unwrap(
        api.GET("/api/v1/ledger/entries", { params: { query: { ...filter, limit: 50 } } }),
      )) as JournalEntryList,
  });
}

/** The JSON report (the default representation). */
export function useReconReport(runId: string | null, enabled = true) {
  return useQuery({
    queryKey: ["recon", "report", runId],
    enabled: runId !== null && enabled,
    queryFn: async () =>
      (await unwrap(
        api.GET("/api/v1/recon/runs/{id}/report", {
          params: { path: { id: runId ?? "" } },
          headers: { Accept: "application/json" },
        }),
      )) as unknown as ReconReportDto,
  });
}

export type BreakActionKind = "assign" | "propose" | "approve" | "reject";

type BreakActionBody<K extends BreakActionKind> = K extends "assign"
  ? ReconAssignRequest
  : K extends "propose"
    ? ReconProposeRequest
    : K extends "approve"
      ? ReconApproveRequest
      : ReconRejectRequest;

/** ADMIN break actions; the client middleware adds Basic auth to /api/v1/admin/ calls. */
export function useBreakAction<K extends BreakActionKind>(kind: K) {
  const queries = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, body }: { id: number; body: BreakActionBody<K> }) => {
      const params = { path: { id }, header: { "Idempotency-Key": newIdempotencyKey() } };
      switch (kind) {
        case "assign":
          return (await unwrap(
            api.POST("/api/v1/admin/recon/breaks/{id}/assign", { params, body: body as ReconAssignRequest }),
          )) as ReconBreakDetail;
        case "propose":
          return (await unwrap(
            api.POST("/api/v1/admin/recon/breaks/{id}/propose", {
              params,
              body: body as ReconProposeRequest,
            }),
          )) as ReconBreakDetail;
        case "approve":
          return (await unwrap(
            api.POST("/api/v1/admin/recon/breaks/{id}/approve", {
              params,
              body: body as ReconApproveRequest,
            }),
          )) as ReconBreakDetail;
        default:
          return (await unwrap(
            api.POST("/api/v1/admin/recon/breaks/{id}/reject", { params, body: body as ReconRejectRequest }),
          )) as ReconBreakDetail;
      }
    },
    onSuccess: () => invalidateRecon(queries),
  });
}

/** ADMIN report sign-off: the preparer, then a different reviewer. */
export function useSignOff(kind: "prepare" | "review") {
  const queries = useQueryClient();
  return useMutation({
    mutationFn: async (runId: string) => {
      const params = { path: { id: runId }, header: { "Idempotency-Key": newIdempotencyKey() } };
      return (await unwrap(
        kind === "prepare"
          ? api.POST("/api/v1/admin/recon/runs/{id}/prepare", { params })
          : api.POST("/api/v1/admin/recon/runs/{id}/review", { params }),
      )) as ReconRunDetail;
    },
    onSuccess: () => invalidateRecon(queries),
  });
}
