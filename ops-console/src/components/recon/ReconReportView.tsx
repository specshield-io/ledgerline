import { CircleAlert, CircleCheck, Download, Lock } from "lucide-react";
import { useId, useState, type ReactNode } from "react";
import {
  type InvariantResult,
  type ReportAdjustment,
  type ReportAgingRow,
  type ReportItem,
  type ReportLayerResult,
  type ReportOpenBreak,
  type ReportProof,
  type ReportRollForward,
  type ReportSignOff,
} from "../../api/client";
import { useReconReport, useSignOff } from "../../api/queries";
import { formatBps, formatInvariantFigure, formatMinor, formatUtc } from "../../lib/recon";
import { downloadReport, REPORT_FORMATS } from "../../lib/reportDownload";
import { INVARIANT_STATUS } from "../../lib/status";
import { useAuth } from "../../state/auth";
import { useToast } from "../../state/toast";
import { ApiDownState } from "../ApiDownState";
import { CopyButton } from "../CopyButton";
import { StatusBadge } from "../StatusBadge";
import { actionError } from "./actionErrors";

function Section({ n, title, children }: { n: number; title: string; children: ReactNode }) {
  const id = useId();
  return (
    <section aria-labelledby={id} className="space-y-2">
      <h3 id={id} className="text-base font-semibold">
        {n}. {title}
      </h3>
      {children}
    </section>
  );
}

/** A compact table: the first column is the row header; `right` marks right-aligned (numeric) columns. */
function Table({
  caption,
  head,
  right = [],
  rows,
}: {
  caption: string;
  head: string[];
  right?: number[];
  rows: { key: string | number; cells: ReactNode[] }[];
}) {
  return (
    <div
      className="overflow-x-auto rounded-md border border-zinc-200 dark:border-zinc-800"
      tabIndex={0}
      role="region"
      aria-label={caption}
    >
      <table className="w-full text-left text-sm">
        <caption className="sr-only">{caption}</caption>
        <thead className="bg-zinc-50 text-xs text-zinc-700 dark:bg-zinc-900 dark:text-zinc-300">
          <tr>
            {head.map((h, i) => (
              <th
                key={h}
                scope="col"
                className={`px-3 py-1.5 font-semibold ${right.includes(i) ? "text-right" : ""}`}
              >
                {h}
              </th>
            ))}
          </tr>
        </thead>
        <tbody className="divide-y divide-zinc-200 dark:divide-zinc-800">
          {rows.length === 0 ? (
            <tr>
              <td colSpan={head.length} className="px-3 py-2 text-zinc-700 dark:text-zinc-300">
                None.
              </td>
            </tr>
          ) : (
            rows.map((r) => (
              <tr key={r.key}>
                {r.cells.map((c, i) =>
                  i === 0 ? (
                    <th key={i} scope="row" className="px-3 py-1.5 font-normal">
                      {c}
                    </th>
                  ) : (
                    <td
                      key={i}
                      className={`px-3 py-1.5 ${right.includes(i) ? "text-right tabular-nums" : ""}`}
                    >
                      {c}
                    </td>
                  ),
                )}
              </tr>
            ))
          )}
        </tbody>
      </table>
    </div>
  );
}

function Unexplained({ minor }: { minor: number }) {
  return minor === 0 ? (
    <span className="tabular-nums">{formatMinor(0)}</span>
  ) : (
    <span className="inline-flex items-center gap-1 font-semibold text-rose-800 dark:text-rose-300">
      <CircleAlert aria-hidden="true" className="size-3.5" />
      {formatMinor(minor)} unexplained
    </span>
  );
}

function SignOff({ runId, signOff }: { runId: string; signOff: ReportSignOff }) {
  const { session, isAdmin } = useAuth();
  const toast = useToast();
  const prepare = useSignOff("prepare");
  const review = useSignOff("review");
  const me = session ? `operator:${session.username}` : null;

  if (signOff.locked) {
    return (
      <div className="space-y-2 text-sm">
        <span className="inline-flex items-center gap-1 rounded-full bg-emerald-50 px-2 py-0.5 text-xs font-medium text-emerald-900 ring-1 ring-emerald-600/40 ring-inset dark:bg-emerald-950 dark:text-emerald-200">
          <Lock aria-hidden="true" className="size-3.5" />
          Locked
        </span>
        <p>
          Prepared by {signOff.preparedBy} on {formatUtc(signOff.preparedAt)}; reviewed by{" "}
          {signOff.reviewedBy} on {formatUtc(signOff.reviewedAt)}.
        </p>
        <p className="flex flex-wrap items-center gap-1">
          SHA-256 of the frozen Markdown:{" "}
          <code className="font-mono text-xs break-all" data-testid="report-sha256">
            {signOff.reportSha256}
          </code>
          <CopyButton value={signOff.reportSha256} label="report SHA-256" />
        </p>
      </div>
    );
  }

  const prepared = Boolean(signOff.preparedBy);
  return (
    <div className="space-y-2 text-sm">
      <p>
        {prepared
          ? `Prepared by ${signOff.preparedBy} on ${formatUtc(signOff.preparedAt)}. Waiting for review.`
          : "Not prepared yet."}
      </p>
      {!isAdmin ? (
        <p className="text-zinc-700 dark:text-zinc-300">
          Sign in as an ADMIN to {prepared ? "review" : "prepare"} the report.
        </p>
      ) : !prepared ? (
        <button
          type="button"
          className="btn btn-primary"
          disabled={prepare.isPending}
          onClick={() =>
            prepare.mutate(runId, {
              onSuccess: () =>
                toast({
                  variant: "success",
                  title: "Report prepared",
                  description: "A different admin can now review and lock it.",
                }),
              onError: (error) => toast(actionError("Could not prepare the report", error)),
            })
          }
        >
          Prepare
        </button>
      ) : signOff.preparedBy === me ? (
        <p className="font-medium text-amber-900 dark:text-amber-200">
          You prepared this report. A different admin must review and lock it (four-eyes).
        </p>
      ) : (
        <button
          type="button"
          className="btn btn-primary"
          disabled={review.isPending}
          onClick={() =>
            review.mutate(runId, {
              onSuccess: () => toast({ variant: "success", title: "Report reviewed and locked" }),
              onError: (error) => toast(actionError("Could not review the report", error)),
            })
          }
        >
          <Lock aria-hidden="true" className="size-4" />
          Review and lock
        </button>
      )}
    </div>
  );
}

const AGING_KEYS = ["days0to1", "days2to3", "days4to7", "days8to30", "over30"] as const;

/** The run's daily report, in the same section order as its Markdown. */
export function ReconReportView({ runId, completed }: { runId: string | null; completed: boolean }) {
  const report = useReconReport(runId, completed);
  const toast = useToast();
  const [busy, setBusy] = useState<string | null>(null);

  if (runId === null)
    return <p className="text-sm">No reconciliation run yet. Start a scenario from the dashboard.</p>;
  if (!completed) return <p className="text-sm">The report is available once the run has completed.</p>;
  if (report.isError && !report.data) {
    return <ApiDownState error={report.error} what="the report" onRetry={() => void report.refetch()} />;
  }
  if (!report.data) return <p className="text-sm">Loading report…</p>;

  const r = report.data;
  const h = r.header;
  const proofs = r.proofs as ReportProof[];
  const roll = r.processorRollForward as ReportRollForward;
  const layers = r.matchResults as ReportLayerResult[];
  const aging = r.breaksByTypeAndAge as ReportAgingRow[];
  const items = r.reconcilingItems as ReportItem[];
  const top = r.topOpenBreaks as ReportOpenBreak[];
  const adjustments = r.adjustments as ReportAdjustment[];
  const invariants = r.invariants as Required<InvariantResult>[];
  const stem = `ledgerline-recon-${h.businessDate ?? "report"}-${runId.slice(0, 8)}`;
  const totalUnexplained = proofs.reduce((sum, p) => sum + Math.abs(p.unexplainedMinor), 0);

  return (
    <article aria-labelledby="report-heading" className="space-y-6">
      <header className="space-y-2">
        <h2 id="report-heading" className="text-lg font-semibold">
          Daily reconciliation: <span className="font-mono">{h.processorAccountId}</span>, business date{" "}
          {h.businessDate}
        </h2>
        <p className="text-sm text-zinc-700 dark:text-zinc-300">
          Synthetic demo data. Scenario <span className="font-mono">{h.scenario}</span> · status {h.status} ·
          generated {h.generatedAt ? formatUtc(h.generatedAt) : "–"}
        </p>
        <div className="flex flex-wrap gap-2" role="group" aria-label="Download the report">
          {REPORT_FORMATS.map((f) => (
            <button
              key={f.ext}
              type="button"
              className="btn"
              disabled={busy !== null}
              onClick={() => {
                setBusy(f.ext);
                downloadReport(runId, f, stem)
                  .catch((error: unknown) =>
                    toast(actionError(`Could not download the ${f.label} report`, error)),
                  )
                  .finally(() => setBusy(null));
              }}
            >
              <Download aria-hidden="true" className="size-4" />
              {busy === f.ext ? "Downloading…" : `Download ${f.label}`}
            </button>
          ))}
        </div>
      </header>

      <Section n={1} title="Three-way proof">
        <Table
          caption="Three-way proof per clearing account"
          head={[
            "Account",
            "Ledger balance",
            "Outside figure",
            "Outside amount",
            "Explained by open breaks",
            "Open breaks",
            "Unexplained",
          ]}
          right={[1, 3, 4, 5, 6]}
          rows={proofs.map((p) => ({
            key: p.accountCode,
            cells: [
              `${p.accountCode} ${p.name}`,
              formatMinor(p.ledgerBalanceMinor),
              p.externalLabel,
              formatMinor(p.externalMinor),
              formatMinor(p.explainedByOpenBreaksMinor),
              p.openBreakCount,
              <Unexplained key="u" minor={p.unexplainedMinor} />,
            ],
          }))}
        />
        <p className="flex items-center gap-1.5 text-sm">
          {totalUnexplained === 0 ? (
            <>
              <CircleCheck aria-hidden="true" className="size-4 text-emerald-700 dark:text-emerald-400" />
              Every difference on the clearing accounts is explained by an open break.
            </>
          ) : (
            <>
              <CircleAlert aria-hidden="true" className="size-4 text-rose-800 dark:text-rose-300" />
              Some differences are not explained by open breaks.
            </>
          )}
        </p>
      </Section>

      <Section n={2} title="MockPay balance roll-forward">
        <Table
          caption="MockPay balance roll-forward"
          head={[
            "Starting balance",
            "Activity",
            "Payouts",
            "Ending balance",
            "Starting + activity − payouts = ending",
          ]}
          right={[1, 2, 3]}
          rows={[
            {
              key: "roll",
              cells: [
                formatMinor(roll.startingMinor),
                formatMinor(roll.activityMinor),
                formatMinor(roll.payoutsMinor),
                formatMinor(roll.endingMinor),
                roll.identityHolds ? "holds" : "does not hold",
              ],
            },
          ]}
        />
      </Section>

      <Section n={3} title="Match results">
        <Table
          caption="Match results per layer"
          head={[
            "Layer",
            "Eligible",
            "Auto-matched",
            "Auto-matched amount",
            "Manual",
            "Open breaks",
            "Open amount",
          ]}
          right={[1, 2, 3, 4, 5, 6]}
          rows={layers.map((l) => ({
            key: l.layer,
            cells: [
              l.layer,
              l.eligibleCount,
              l.autoMatchedCount,
              formatMinor(l.autoMatchedMinor),
              l.manualCount,
              l.openBreakCount,
              formatMinor(l.openBreakMinor),
            ],
          }))}
        />
        <p className="text-sm">
          Auto-match rate: {formatBps(r.autoMatchRateCountBps)} by count, {formatBps(r.autoMatchRateValueBps)}{" "}
          by value.
        </p>
      </Section>

      <Section n={4} title="Breaks by type and age">
        <Table
          caption="Open breaks by type and age in business days"
          head={["Type", "0-1", "2-3", "4-7", "8-30", ">30", "Total"]}
          right={[1, 2, 3, 4, 5, 6]}
          rows={aging.map((a) => ({
            key: String(a.type),
            cells: [
              <span key="t" className="font-mono text-xs">
                {a.type}
              </span>,
              ...AGING_KEYS.map((k) => a[k]),
              AGING_KEYS.reduce((sum, k) => sum + a[k], 0),
            ],
          }))}
        />
      </Section>

      <Section n={5} title="Reconciling items">
        <Table
          caption="Reconciling items"
          head={["Kind", "Reference", "Amount", "Expected by"]}
          right={[2]}
          rows={items.map((i) => ({
            key: `${i.kind}-${i.ref}`,
            cells: [
              i.kind,
              <span key="r" className="font-mono text-xs">
                {i.ref}
              </span>,
              formatMinor(i.amountMinor),
              i.expectedBy,
            ],
          }))}
        />
      </Section>

      <Section n={6} title="Top 10 open breaks">
        <Table
          caption="The ten largest open breaks"
          head={[
            "Break",
            "Type",
            "Severity",
            "Status",
            "Reference",
            "Amount",
            "Age (business days)",
            "SLA due",
          ]}
          right={[5, 6]}
          rows={top.map((b) => ({
            key: b.id,
            cells: [
              `BRK-${b.id}`,
              <span key="t" className="font-mono text-xs">
                {b.type}
              </span>,
              b.severity,
              b.status,
              <span key="r" className="font-mono text-xs">
                {b.ref}
              </span>,
              formatMinor(b.amountMinor),
              b.ageBusinessDays,
              formatUtc(b.slaDueAt),
            ],
          }))}
        />
      </Section>

      <Section n={7} title="Adjustments and write-offs">
        <Table
          caption="Adjustments and write-offs"
          head={["Break", "Type", "Resolution", "Entry", "Amount", "Proposed by", "Approved by"]}
          right={[4]}
          rows={adjustments.map((a) => ({
            key: a.breakId,
            cells: [
              `BRK-${a.breakId}`,
              <span key="t" className="font-mono text-xs">
                {a.type}
              </span>,
              a.resolutionCode,
              a.entryType,
              formatMinor(a.amountMinor),
              a.proposedBy,
              a.approvedBy,
            ],
          }))}
        />
      </Section>

      <Section n={8} title="Ledger invariants">
        <Table
          caption="Ledger invariants I1 to I10"
          head={["Code", "Check", "Status", "Expected", "Actual"]}
          right={[3, 4]}
          rows={invariants.map((i) => ({
            key: i.code,
            cells: [
              i.code,
              i.title,
              <StatusBadge key="s" presentation={INVARIANT_STATUS[i.status]} />,
              formatInvariantFigure(i.expectedMinor, i.code),
              formatInvariantFigure(i.actualMinor, i.code),
            ],
          }))}
        />
      </Section>

      <Section n={9} title="Sign-off">
        <SignOff runId={runId} signOff={r.signOff as ReportSignOff} />
      </Section>
    </article>
  );
}
