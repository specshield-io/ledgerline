import { CircleAlert, CircleCheck } from "lucide-react";
import type { ReactNode } from "react";
import type { ReconRunDetail } from "../../api/client";
import { formatClock } from "../../lib/format";
import { formatBps, formatMinor } from "../../lib/recon";
import { StatusBadge } from "../StatusBadge";

function Tile({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div className="rounded-md border border-zinc-200 p-3 dark:border-zinc-800">
      <dt className="text-xs font-medium text-zinc-700 uppercase dark:text-zinc-300">{label}</dt>
      <dd
        className="mt-1 text-right text-lg font-semibold tabular-nums"
        data-testid={`kpi-${label
          .toLowerCase()
          .replace(/[^a-z0-9]+/g, "-")
          .replace(/-$/, "")}`}
      >
        {children}
      </dd>
    </div>
  );
}

function Amount({ label, minor }: { label: string; minor: number }) {
  return (
    <span className="flex items-baseline justify-between gap-2 text-sm font-normal">
      <span className="text-zinc-700 dark:text-zinc-300">{label}</span>
      <span className={`tabular-nums ${minor === 0 ? "" : "font-semibold text-rose-800 dark:text-rose-300"}`}>
        {formatMinor(minor)}
      </span>
    </span>
  );
}

function fresh(epochMs: number | undefined): string {
  return epochMs ? formatClock(new Date(epochMs).toISOString()) : "–";
}

/** The run's headline figures, from its stats. Amounts are cents formatted for display only. */
export function ReconKpiStrip({ run }: { run: ReconRunDetail }) {
  const s = run.stats ?? {};
  const n = (key: string) => s[key] ?? 0;
  const unexplained = [
    { label: "Processor", minor: n("unexplainedProcessorMinor") },
    { label: "In transit", minor: n("unexplainedInTransitMinor") },
    { label: "Cash", minor: n("unexplainedCashMinor") },
  ];
  const anyUnexplained = unexplained.some((u) => u.minor !== 0);
  const invariants = n("invariantsPassed") + n("invariantsFailed") + n("invariantsNotApplicable");

  return (
    <section aria-label="Run figures">
      <dl className="grid grid-cols-2 gap-3 md:grid-cols-4 xl:grid-cols-8">
        <Tile label="Auto-match (count)">{formatBps(n("autoMatchRateCountBps"))}</Tile>
        <Tile label="Auto-match (value)">{formatBps(n("autoMatchRateValueBps"))}</Tile>
        <Tile label="Open breaks">
          <span className="block">{n("openBreaks")}</span>
          <span className="block text-sm font-normal">{formatMinor(n("openBreaksMinor"))}</span>
        </Tile>
        <Tile label="In transit">{formatMinor(n("inTransitMinor"))}</Tile>
        <div className="col-span-2 rounded-md border border-zinc-200 p-3 dark:border-zinc-800">
          <dt className="flex items-center justify-between gap-2 text-xs font-medium text-zinc-700 uppercase dark:text-zinc-300">
            Unexplained
            <StatusBadge
              presentation={
                anyUnexplained
                  ? { label: "Unexplained", icon: CircleAlert, tone: "danger" }
                  : { label: "Explained", icon: CircleCheck, tone: "success" }
              }
            />
          </dt>
          <dd className="mt-1 space-y-0.5" data-testid="kpi-unexplained">
            {unexplained.map((u) => (
              <Amount key={u.label} label={u.label} minor={u.minor} />
            ))}
          </dd>
        </div>
        <Tile label="Invariants">
          {n("invariantsPassed")}/{invariants || 10} pass
        </Tile>
        <Tile label="Data freshness">
          <span className="block text-sm font-normal">MockPay {fresh(s.settlementReceivedAtEpochMs)}</span>
          <span className="block text-sm font-normal">Bank {fresh(s.bankReceivedAtEpochMs)}</span>
        </Tile>
      </dl>
    </section>
  );
}
