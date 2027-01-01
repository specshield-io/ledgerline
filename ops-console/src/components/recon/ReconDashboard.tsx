import type { UseQueryResult } from "@tanstack/react-query";
import { ArrowRight, CircleX, LoaderCircle } from "lucide-react";
import type { ReconBreakRow, ReconReportDto, ReconRunDetail } from "../../api/client";
import { useReconBreaks, useReconReport, useTrialBalance } from "../../api/queries";
import { AGING_BUCKETS, LAYER_LABEL, LAYERS } from "../../lib/recon";
import { ApiDownState } from "../ApiDownState";
import { ReconKpiStrip } from "./ReconKpiStrip";
import { ReconScenarioPicker } from "./ReconScenarioPicker";
import { SourceTiles } from "./SourceTiles";

const OPEN = new Set(["OPEN", "IN_TRANSIT", "INVESTIGATING", "PENDING_APPROVAL"]);

/** L1 → L2 → L3 with each layer's auto-matches and open breaks. */
function LayerFlow({ report, breaks }: { report: ReconReportDto | undefined; breaks: ReconBreakRow[] }) {
  return (
    <section aria-labelledby="layer-flow-heading">
      <h3 id="layer-flow-heading" className="mb-2 text-sm font-semibold">
        Matching layers
      </h3>
      <ol className="flex flex-wrap items-stretch gap-2">
        {LAYERS.map((layer, index) => {
          const result = report?.matchResults.find((l) => l.layer === layer);
          const open = breaks.filter((b) => b.layer === layer && OPEN.has(b.status)).length;
          return (
            <li key={layer} className="flex items-center gap-2">
              {index > 0 && <ArrowRight aria-hidden="true" className="size-4 text-zinc-500" />}
              <div className="rounded-md border border-zinc-200 px-3 py-2 text-sm dark:border-zinc-800">
                <div className="font-medium">
                  {layer} · {LAYER_LABEL[layer]}
                </div>
                <div className="text-zinc-700 tabular-nums dark:text-zinc-300">
                  {layer === "L3" ? "Proved" : "Auto-matched"} {result?.autoMatchedCount ?? "–"} of{" "}
                  {result?.eligibleCount ?? "–"} · open breaks {open}
                </div>
              </div>
            </li>
          );
        })}
      </ol>
    </section>
  );
}

/** Open breaks per aging bucket, with the count written out next to each bar. */
function AgingBar({ breaks }: { breaks: ReconBreakRow[] }) {
  const open = breaks.filter((b) => OPEN.has(b.status));
  const counts = AGING_BUCKETS.map((bucket) => ({
    bucket,
    count: open.filter((b) => b.agingBucket === bucket).length,
  }));
  const max = Math.max(1, ...counts.map((c) => c.count));
  return (
    <section aria-labelledby="aging-heading">
      <h3 id="aging-heading" className="mb-2 text-sm font-semibold">
        Open breaks by age (business days)
      </h3>
      <ul className="space-y-1">
        {counts.map(({ bucket, count }) => (
          <li key={bucket} className="grid grid-cols-[4rem_minmax(0,1fr)_3rem] items-center gap-2 text-sm">
            <span>{bucket} days</span>
            <span className="h-3 rounded bg-zinc-100 dark:bg-zinc-800">
              <span
                className="block h-3 rounded bg-zinc-600 dark:bg-zinc-300"
                style={{ width: `${(count / max) * 100}%` }}
              />
            </span>
            <span className="text-right tabular-nums">{count}</span>
          </li>
        ))}
      </ul>
    </section>
  );
}

export function ReconDashboard({
  runId,
  run,
}: {
  runId: string | null;
  run: UseQueryResult<ReconRunDetail>;
}) {
  const detail = run.data;
  const done = detail?.status === "COMPLETED";
  const breaks = useReconBreaks(done ? runId : null);
  const report = useReconReport(runId, done);
  const trialBalance = useTrialBalance(done ? (detail?.processorAccountId ?? null) : null);

  return (
    <div className="space-y-4">
      <ReconScenarioPicker />
      {runId === null && !run.isLoading && (
        <p className="rounded-md border border-dashed border-zinc-300 p-6 text-sm text-zinc-700 dark:border-zinc-700 dark:text-zinc-300">
          No reconciliation run yet. Pick a scenario above and run it.
        </p>
      )}
      {run.isError && !detail && (
        <ApiDownState error={run.error} onRetry={() => void run.refetch()} what="the reconciliation run" />
      )}
      {detail?.status === "RUNNING" && (
        <p role="status" className="flex items-center gap-2 text-sm">
          <LoaderCircle aria-hidden="true" className="size-4 animate-spin motion-reduce:animate-none" />
          Seeding the day, generating the files and matching them…
        </p>
      )}
      {detail?.status === "FAILED" && (
        <p role="alert" className="flex items-center gap-2 text-sm text-rose-800 dark:text-rose-300">
          <CircleX aria-hidden="true" className="size-4" />
          The run failed: {detail.failureDetail ?? "no detail"}
        </p>
      )}
      {detail && done && (
        <>
          <ReconKpiStrip run={detail} />
          <SourceTiles run={detail} report={report.data} trialBalance={trialBalance.data} />
          <div className="grid gap-4 lg:grid-cols-2">
            <LayerFlow report={report.data} breaks={breaks.data ?? []} />
            <AgingBar breaks={breaks.data ?? []} />
          </div>
        </>
      )}
    </div>
  );
}
