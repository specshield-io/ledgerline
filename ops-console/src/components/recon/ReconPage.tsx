import { useQueryClient } from "@tanstack/react-query";
import { Hammer } from "lucide-react";
import { useEffect, useRef } from "react";
import { Link, useSearchParams } from "react-router";
import { useReconRun, useReconRuns } from "../../api/queries";
import { BreakQueue } from "./BreakQueue";
import { ReconDashboard } from "./ReconDashboard";

const VIEWS = [
  { id: "dashboard", label: "Dashboard" },
  { id: "breaks", label: "Break queue" },
  { id: "invariants", label: "Invariants" },
  { id: "report", label: "Report" },
] as const;

type View = (typeof VIEWS)[number]["id"];

function isView(value: string | null): value is View {
  return VIEWS.some((v) => v.id === value);
}

/**
 * Three-way reconciliation: ledger ↔ MockPay settlement file ↔ bank statement. The view, the run and the open break
 * live in the URL (?view=&run=&break=), so a reload or a shared link shows the same thing. Without ?run= the latest
 * run is shown.
 */
export function ReconPage() {
  const [params] = useSearchParams();
  const requested = params.get("view");
  const view: View = isView(requested) ? requested : "dashboard";
  const runs = useReconRuns();
  const runId = params.get("run") ?? runs.data?.[0]?.id ?? null;
  const run = useReconRun(runId);
  const queries = useQueryClient();

  // A run that leaves RUNNING has new breaks, a report and ledger balances: refresh them once (no polling).
  const status = run.data?.status;
  const previous = useRef(status);
  useEffect(() => {
    if (previous.current === "RUNNING" && status !== undefined && status !== "RUNNING") {
      void queries.invalidateQueries({ queryKey: ["recon", "breaks", runId] });
      void queries.invalidateQueries({ queryKey: ["recon", "report", runId] });
      void queries.invalidateQueries({ queryKey: ["recon", "runs"] });
      void queries.invalidateQueries({ queryKey: ["ledger"] });
    }
    previous.current = status;
  }, [status, runId, queries]);

  const href = (target: View) => {
    const next = new URLSearchParams();
    next.set("view", target);
    if (runId) {
      next.set("run", runId);
    }
    return `?${next.toString()}`;
  };

  return (
    <section aria-labelledby="recon-heading" className="min-w-0 space-y-4">
      <div className="flex flex-wrap items-end justify-between gap-2">
        <div>
          <h2 id="recon-heading" className="text-lg font-semibold">
            Reconciliation
          </h2>
          <p className="text-sm text-zinc-700 dark:text-zinc-300">
            Ledger ↔ MockPay settlement file ↔ SYNTHETIC BANK statement, for one synthetic business day.
          </p>
        </div>
        {run.data && (
          <p className="font-mono text-xs text-zinc-700 dark:text-zinc-300">{run.data.processorAccountId}</p>
        )}
      </div>
      <div role="tablist" aria-label="Reconciliation views" className="flex flex-wrap gap-1">
        {VIEWS.map((v) => (
          <Link
            key={v.id}
            id={`recon-tab-${v.id}`}
            role="tab"
            aria-selected={view === v.id}
            aria-controls="recon-panel"
            to={href(v.id)}
            className={`rounded-md px-3 py-1.5 text-sm font-medium focus-ring ${
              view === v.id
                ? "bg-zinc-900 text-white dark:bg-zinc-100 dark:text-zinc-900"
                : "text-zinc-700 hover:bg-zinc-100 dark:text-zinc-300 dark:hover:bg-zinc-800"
            }`}
          >
            {v.label}
          </Link>
        ))}
      </div>
      <div id="recon-panel" role="tabpanel" aria-labelledby={`recon-tab-${view}`}>
        {view === "dashboard" && <ReconDashboard runId={runId} run={run} />}
        {view === "breaks" && <BreakQueue runId={runId} />}
        {(view === "invariants" || view === "report") && (
          <div className="flex items-center gap-2 rounded-md border border-dashed border-zinc-300 p-6 text-sm text-zinc-700 dark:border-zinc-700 dark:text-zinc-300">
            <Hammer aria-hidden="true" className="size-4" />
            {view === "invariants" ? "The invariants view" : "The report view"}: added in step 12.
          </div>
        )}
      </div>
    </section>
  );
}
