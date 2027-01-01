import { AlarmClock } from "lucide-react";
import { useState } from "react";
import { useSearchParams } from "react-router";
import type { BreakLayer, BreakStatus, BreakType, OwnerTeam, ReconBreakRow } from "../../api/client";
import { useReconBreaks } from "../../api/queries";
import {
  BREAK_TYPE_LABEL,
  BREAK_TYPES,
  formatMinor,
  LAYER_LABEL,
  LAYERS,
  OWNER_LABEL,
  OWNERS,
} from "../../lib/recon";
import { RECON_BREAK_STATUS, RECON_BREAK_STATUSES } from "../../lib/status";
import { ApiDownState } from "../ApiDownState";
import { StatusBadge } from "../StatusBadge";

const dateTime = new Intl.DateTimeFormat("en-GB", {
  day: "2-digit",
  month: "short",
  hour: "2-digit",
  minute: "2-digit",
  timeZone: "UTC",
});

function delta(b: ReconBreakRow): string {
  if (b.expectedMinor === null && b.actualMinor === null) {
    return "–";
  }
  const side = (minor: number | null) => (minor === null ? "–" : formatMinor(minor));
  return `${side(b.expectedMinor)} → ${side(b.actualMinor)}`;
}

function Select<T extends string>({
  label,
  value,
  options,
  all,
  onChange,
}: {
  label: string;
  value: T | undefined;
  options: readonly { value: T; label: string }[];
  all: string;
  onChange: (value: T | undefined) => void;
}) {
  return (
    <label className="flex flex-col gap-1 text-sm">
      <span>{label}</span>
      <select
        value={value ?? ""}
        onChange={(e) => onChange((e.target.value || undefined) as T | undefined)}
        className="field"
      >
        <option value="">{all}</option>
        {options.map((o) => (
          <option key={o.value} value={o.value}>
            {o.label}
          </option>
        ))}
      </select>
    </label>
  );
}

/**
 * The run's breaks. Status, type and layer filter on the server; owner and "SLA breached only" filter the rows already
 * loaded. A row opens its break (?break=), whose drawer comes with the break detail view.
 */
export function BreakQueue({ runId }: { runId: string | null }) {
  const [status, setStatus] = useState<BreakStatus | undefined>(undefined);
  const [type, setType] = useState<BreakType | undefined>(undefined);
  const [layer, setLayer] = useState<BreakLayer | undefined>(undefined);
  const [owner, setOwner] = useState<OwnerTeam | undefined>(undefined);
  const [breachedOnly, setBreachedOnly] = useState(false);
  const breaks = useReconBreaks(runId, { status, type, layer });
  const [, setParams] = useSearchParams();

  const rows = (breaks.data ?? []).filter(
    (b) => (owner === undefined || b.ownerTeam === owner) && (!breachedOnly || b.slaBreached),
  );
  const open = (id: number) =>
    setParams((p) => {
      p.set("break", String(id));
      return p;
    });

  if (runId === null) {
    return (
      <p className="rounded-md border border-dashed border-zinc-300 p-6 text-sm text-zinc-700 dark:border-zinc-700 dark:text-zinc-300">
        No reconciliation run yet. Start a scenario from the dashboard to see its breaks.
      </p>
    );
  }

  return (
    <section aria-labelledby="break-queue-heading" className="min-w-0">
      <h3 id="break-queue-heading" className="mb-3 text-base font-semibold">
        Break queue
      </h3>
      <div className="mb-3 flex flex-wrap items-end gap-3">
        <Select
          label="Status"
          value={status}
          all="All statuses"
          options={RECON_BREAK_STATUSES.map((s) => ({ value: s, label: RECON_BREAK_STATUS[s].label }))}
          onChange={setStatus}
        />
        <Select
          label="Type"
          value={type}
          all="All types"
          options={BREAK_TYPES.map((t) => ({ value: t, label: BREAK_TYPE_LABEL[t] }))}
          onChange={setType}
        />
        <Select
          label="Layer"
          value={layer}
          all="All layers"
          options={LAYERS.map((l) => ({ value: l, label: `${l} · ${LAYER_LABEL[l]}` }))}
          onChange={setLayer}
        />
        <Select
          label="Owner"
          value={owner}
          all="All owners"
          options={OWNERS.map((o) => ({ value: o, label: OWNER_LABEL[o] }))}
          onChange={setOwner}
        />
        <label className="flex items-center gap-2 pb-2 text-sm">
          <input
            type="checkbox"
            checked={breachedOnly}
            onChange={(e) => setBreachedOnly(e.target.checked)}
            className="focus-ring"
          />
          SLA breached only
        </label>
      </div>
      {breaks.isError && !breaks.data ? (
        <ApiDownState error={breaks.error} onRetry={() => void breaks.refetch()} what="the breaks" />
      ) : (
        <div
          className="overflow-x-auto rounded-md border border-zinc-200 dark:border-zinc-800"
          tabIndex={0}
          role="region"
          aria-labelledby="break-queue-heading"
        >
          <table className="w-full text-left text-sm">
            <caption className="sr-only">Reconciliation breaks of the run, by id</caption>
            <thead className="bg-zinc-50 text-xs text-zinc-700 uppercase dark:bg-zinc-900 dark:text-zinc-300">
              <tr>
                <th scope="col" className="px-3 py-2 font-semibold">
                  Break
                </th>
                <th scope="col" className="px-3 py-2 font-semibold">
                  Type
                </th>
                <th scope="col" className="px-3 py-2 font-semibold">
                  Layer
                </th>
                <th scope="col" className="px-3 py-2 text-right font-semibold">
                  Amount
                </th>
                <th scope="col" className="hidden px-3 py-2 text-right font-semibold lg:table-cell">
                  Delta
                </th>
                <th scope="col" className="px-3 py-2 font-semibold">
                  Age
                </th>
                <th scope="col" className="hidden px-3 py-2 font-semibold md:table-cell">
                  SLA due
                </th>
                <th scope="col" className="hidden px-3 py-2 font-semibold md:table-cell">
                  Owner
                </th>
                <th scope="col" className="px-3 py-2 font-semibold">
                  Status
                </th>
                <th scope="col" className="hidden px-3 py-2 text-right font-semibold xl:table-cell">
                  Top suggestion
                </th>
                <th scope="col" className="hidden px-3 py-2 font-semibold xl:table-cell">
                  Suggested action
                </th>
              </tr>
            </thead>
            <tbody className="divide-y divide-zinc-200 dark:divide-zinc-800">
              {breaks.isLoading && (
                <tr>
                  <td colSpan={11} className="px-3 py-6 text-center text-zinc-600 dark:text-zinc-400">
                    Loading breaks…
                  </td>
                </tr>
              )}
              {breaks.data && rows.length === 0 && (
                <tr>
                  <td colSpan={11} className="px-3 py-6 text-center text-zinc-600 dark:text-zinc-400">
                    No breaks match these filters.
                  </td>
                </tr>
              )}
              {rows.map((b) => (
                <tr
                  key={b.id}
                  data-testid="break-row"
                  onClick={() => open(b.id)}
                  className="cursor-pointer hover:bg-zinc-50 dark:hover:bg-zinc-900"
                >
                  <td className="px-3 py-2">
                    <button
                      type="button"
                      className="link font-mono"
                      aria-label={`Open break BRK-${b.id}`}
                      onClick={(e) => {
                        e.stopPropagation();
                        open(b.id);
                      }}
                    >
                      BRK-{b.id}
                    </button>
                  </td>
                  <td className="px-3 py-2">{BREAK_TYPE_LABEL[b.breakType]}</td>
                  <td className="px-3 py-2" title={LAYER_LABEL[b.layer]}>
                    {b.layer}
                  </td>
                  <td className="px-3 py-2 text-right tabular-nums">{formatMinor(b.amountMinor)}</td>
                  <td className="hidden px-3 py-2 text-right whitespace-nowrap tabular-nums lg:table-cell">
                    {delta(b)}
                  </td>
                  <td className="px-3 py-2 whitespace-nowrap">
                    <span className="tabular-nums">{b.ageBusinessDays} bd</span>{" "}
                    <span className="rounded bg-zinc-100 px-1.5 py-0.5 text-xs dark:bg-zinc-800">
                      {b.agingBucket}
                    </span>
                  </td>
                  <td className="hidden px-3 py-2 whitespace-nowrap md:table-cell">
                    <time dateTime={b.slaDueAt}>{dateTime.format(new Date(b.slaDueAt))} UTC</time>
                    {b.slaBreached && (
                      <span className="ml-2 inline-flex items-center gap-1 text-xs font-medium text-rose-800 dark:text-rose-300">
                        <AlarmClock aria-hidden="true" className="size-3.5" />
                        Breached
                      </span>
                    )}
                  </td>
                  <td className="hidden px-3 py-2 md:table-cell">{OWNER_LABEL[b.ownerTeam]}</td>
                  <td className="px-3 py-2">
                    <StatusBadge presentation={RECON_BREAK_STATUS[b.status]} />
                  </td>
                  <td className="hidden px-3 py-2 text-right tabular-nums xl:table-cell">
                    {b.topCandidateScore ?? "–"}
                  </td>
                  <td className="hidden px-3 py-2 font-mono text-xs xl:table-cell">
                    {b.suggestedAction ?? "–"}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </section>
  );
}
