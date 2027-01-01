import { useState } from "react";
import { useSearchParams } from "react-router";
import type { InvariantResult, JournalEntry } from "../../api/client";
import { useLedgerEntries, useLedgerInvariants, useTrialBalance } from "../../api/queries";
import {
  ACCOUNT_NAME,
  formatInvariantFigure,
  formatMinor,
  formatUtc,
  invariantSummary,
} from "../../lib/recon";
import { INVARIANT_STATUS } from "../../lib/status";
import { ApiDownState } from "../ApiDownState";
import { StatusBadge } from "../StatusBadge";
import { TrialBalanceTable } from "./TrialBalanceTable";

/** I5 and I6 name orders; the other invariants name journal entries. */
const ORDER_REF_CODES = new Set(["I5", "I6"]);
const BREAK_REF = /^(?:BRK-)?(\d+)$/;

function EntriesTable({
  entryRef,
  orderRef,
  processorAccountId,
}: {
  entryRef?: string;
  orderRef?: string;
  processorAccountId: string;
}) {
  const entries = useLedgerEntries(orderRef ? { orderId: orderRef } : { processorAccountId });
  const rows = ((entries.data?.entries ?? []) as JournalEntry[]).filter(
    (e) => !entryRef || e.id === entryRef,
  );
  if (entries.isError)
    return (
      <ApiDownState error={entries.error} what="the journal entries" onRetry={() => void entries.refetch()} />
    );
  if (!entries.data) return <p className="text-sm">Loading entries…</p>;
  if (rows.length === 0) return <p className="text-sm">No journal entries found for this reference.</p>;
  return (
    <div className="overflow-x-auto">
      <table className="w-full text-left text-xs">
        <caption className="sr-only">Journal entries for {entryRef ?? orderRef}</caption>
        <thead>
          <tr>
            <th scope="col" className="py-1 pr-2">
              Entry
            </th>
            <th scope="col" className="py-1 pr-2">
              Type
            </th>
            <th scope="col" className="py-1 pr-2">
              When
            </th>
            <th scope="col" className="py-1 pr-2">
              Lines
            </th>
          </tr>
        </thead>
        <tbody>
          {rows.map((e) => (
            <tr key={e.id} className="align-top">
              <td className="py-1 pr-2 font-mono break-all">{e.id}</td>
              <td className="py-1 pr-2">{e.entryType}</td>
              <td className="py-1 pr-2 whitespace-nowrap">{formatUtc(e.effectiveAt)}</td>
              <td className="py-1 pr-2">
                <ul>
                  {(e.lines ?? []).map((l) => (
                    <li key={l.lineNo} className="tabular-nums">
                      {l.side} {l.accountCode} {ACCOUNT_NAME[l.accountCode ?? ""] ?? ""}{" "}
                      {formatMinor(l.amountMinor ?? 0)}
                    </li>
                  ))}
                </ul>
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

/** The ten ledger invariants of the run's processor account, then its trial balance. */
export function InvariantsChecklist({ processorAccountId }: { processorAccountId: string | null }) {
  const invariants = useLedgerInvariants(processorAccountId);
  const trialBalance = useTrialBalance(processorAccountId);
  const [, setParams] = useSearchParams();
  const [openRef, setOpenRef] = useState<{ code: string; ref: string } | null>(null);

  if (processorAccountId === null) {
    return <p className="text-sm">No reconciliation run yet. Start a scenario from the dashboard.</p>;
  }
  if (invariants.isError && !invariants.data) {
    return (
      <ApiDownState
        error={invariants.error}
        what="the ledger invariants"
        onRetry={() => void invariants.refetch()}
      />
    );
  }
  if (!invariants.data) {
    return <p className="text-sm">Checking the ledger…</p>;
  }
  const results = (invariants.data.results ?? []) as Required<InvariantResult>[];

  return (
    <div className="space-y-6">
      <section aria-labelledby="invariants-heading" className="space-y-3">
        <h3 id="invariants-heading" className="text-base font-semibold">
          Ledger invariants
        </h3>
        <p className="text-sm font-medium" data-testid="invariant-summary">
          {invariantSummary(results)}
        </p>
        <ol className="space-y-3">
          {results.map((r) => (
            <li
              key={r.code}
              className="rounded-md border border-zinc-200 p-3 dark:border-zinc-800"
              data-testid="invariant"
            >
              <div className="flex flex-wrap items-center gap-2">
                <span className="font-mono text-sm font-semibold">{r.code}</span>
                <span className="text-sm font-medium">{r.title}</span>
                <StatusBadge presentation={INVARIANT_STATUS[r.status]} />
              </div>
              <dl className="mt-1 grid grid-cols-[auto_minmax(0,1fr)] gap-x-3 text-sm">
                <dt className="text-zinc-700 dark:text-zinc-300">Expected</dt>
                <dd className="tabular-nums">{formatInvariantFigure(r.expectedMinor, r.code)}</dd>
                <dt className="text-zinc-700 dark:text-zinc-300">Actual</dt>
                <dd className="tabular-nums">{formatInvariantFigure(r.actualMinor, r.code)}</dd>
                <dt className="text-zinc-700 dark:text-zinc-300">Result</dt>
                <dd>{r.detail}</dd>
              </dl>
              <p className="mt-1 text-sm text-zinc-700 dark:text-zinc-300">{r.howChecked}</p>
              {r.offendingRefs.length > 0 && (
                <div className="mt-2 text-sm">
                  <span className="font-medium">Offending references: </span>
                  <ul className="inline-flex flex-wrap gap-2">
                    {r.offendingRefs.map((ref) => {
                      const breakId = BREAK_REF.exec(ref)?.[1];
                      return (
                        <li key={ref}>
                          <button
                            type="button"
                            className="link font-mono text-xs"
                            aria-expanded={breakId ? undefined : openRef?.ref === ref}
                            onClick={() =>
                              breakId
                                ? setParams((p) => {
                                    p.set("break", breakId);
                                    return p;
                                  })
                                : setOpenRef(openRef?.ref === ref ? null : { code: r.code, ref })
                            }
                          >
                            {breakId ? `BRK-${breakId}` : ref}
                          </button>
                        </li>
                      );
                    })}
                  </ul>
                  {openRef && openRef.code === r.code && (
                    <div className="mt-2">
                      <EntriesTable
                        processorAccountId={processorAccountId}
                        orderRef={ORDER_REF_CODES.has(r.code) ? openRef.ref : undefined}
                        entryRef={ORDER_REF_CODES.has(r.code) ? undefined : openRef.ref}
                      />
                    </div>
                  )}
                </div>
              )}
            </li>
          ))}
        </ol>
      </section>
      {trialBalance.data && <TrialBalanceTable trialBalance={trialBalance.data} />}
    </div>
  );
}
