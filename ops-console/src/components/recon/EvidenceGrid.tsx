import { CircleSlash, TriangleAlert } from "lucide-react";
import type { ReactNode } from "react";
import type { ReconBreakView } from "../../api/client";
import { formatDelta, formatMinor, formatUtc } from "../../lib/recon";
import { CopyButton } from "../CopyButton";

type Side = "ledger" | "processor" | "bank";
const SIDES: { side: Side; title: string }[] = [
  { side: "ledger", title: "Ledger" },
  { side: "processor", title: "MockPay settlement" },
  { side: "bank", title: "Bank" },
];

/** A money cell; when it differs from the side it is compared with, a "≠" marker and the signed delta say so. */
function Money({ minor, delta }: { minor: number | null | undefined; delta?: number }) {
  if (minor === null || minor === undefined) {
    return <span className="text-zinc-600 dark:text-zinc-400">–</span>;
  }
  if (delta === undefined || delta === 0) {
    return <span className="tabular-nums">{formatMinor(minor)}</span>;
  }
  return (
    <span
      data-testid="evidence-diff"
      className="inline-flex flex-wrap items-center justify-end gap-1 rounded bg-amber-100 px-1 font-semibold text-amber-950 ring-1 ring-amber-500 dark:bg-amber-950 dark:text-amber-100"
    >
      <TriangleAlert aria-hidden="true" className="size-3.5" />
      <span aria-hidden="true">≠</span>
      <span className="tabular-nums">{formatMinor(minor)}</span>
      <span className="tabular-nums">({formatDelta(delta)})</span>
      <span className="sr-only">differs by {formatDelta(delta)}</span>
    </span>
  );
}

function Ref({ value, label }: { value: string; label: string }) {
  return (
    <span className="inline-flex items-center gap-1">
      <span className="font-mono text-xs break-all">{value}</span>
      <CopyButton value={value} label={label} />
    </span>
  );
}

function NotPresent() {
  return (
    <span className="inline-flex items-center gap-1 text-zinc-700 dark:text-zinc-300">
      <CircleSlash aria-hidden="true" className="size-3.5" />
      Not present
    </span>
  );
}

/** Delta of {@code value} against {@code reference}, or undefined when either is missing. */
function diff(value: number | null | undefined, reference: number | null | undefined): number | undefined {
  return value === null || value === undefined || reference === null || reference === undefined
    ? undefined
    : value - reference;
}

/**
 * The break's three sides next to each other. Gross and fee compare MockPay with the ledger; the amount compares MockPay
 * with the ledger, and the bank with MockPay (or the ledger), by size, since a payout is a debit at MockPay and a credit
 * at the bank.
 */
export function EvidenceGrid({ detail }: { detail: ReconBreakView }) {
  const { ledgerSide: l, processorSide: p, bankSide: b } = detail;
  const bankSigned = b ? (b.direction === "DEBIT" ? -b.amount : b.amount) : null;
  const amountReference = p ? p.net : (l?.net ?? null);
  const abs = (n: number | null | undefined) => (n === null || n === undefined ? n : Math.abs(n));

  const rows: { label: string; cells: Record<Side, ReactNode> }[] = [
    {
      label: "Reference",
      cells: {
        ledger: l ? <Ref value={l.entryId} label="ledger entry id" /> : <NotPresent />,
        processor: p ? (
          <Ref value={p.balanceTransactionId} label="MockPay balance transaction id" />
        ) : detail.payoutId ? (
          // A payout-level break names the payout but no single settlement line.
          <Ref value={detail.payoutId} label="MockPay payout id" />
        ) : (
          <NotPresent />
        ),
        bank: b ? <Ref value={b.bankRef} label="bank reference" /> : <NotPresent />,
      },
    },
    {
      label: "Category or type",
      cells: {
        ledger: l?.entryType ?? null,
        processor: p?.category ?? (detail.payoutId ? "payout" : null),
        bank: b ? `${b.typeCode} ${b.direction === "DEBIT" ? "debit" : "credit"}` : null,
      },
    },
    {
      label: "Gross",
      cells: {
        ledger: <Money minor={l?.gross} />,
        processor: <Money minor={p?.gross} delta={l ? diff(p?.gross, l.gross) : undefined} />,
        bank: null,
      },
    },
    {
      label: "Fee",
      cells: {
        ledger: <Money minor={l?.fee} />,
        processor: <Money minor={p?.fee} delta={l ? diff(p?.fee, l.fee) : undefined} />,
        bank: null,
      },
    },
    {
      label: "Net or amount",
      cells: {
        ledger: <Money minor={l?.net} />,
        processor: <Money minor={p?.net} delta={l ? diff(p?.net, l.net) : undefined} />,
        bank: <Money minor={bankSigned} delta={diff(abs(bankSigned), abs(amountReference))} />,
      },
    },
    {
      label: "Date",
      cells: {
        ledger: l ? formatUtc(l.effectiveAt) : null,
        processor: p ? formatUtc(p.createdAt) : null,
        bank: b?.valueDate ?? null,
      },
    },
    {
      label: "Reference / trace",
      cells: {
        ledger: detail.paymentId ?? detail.orderId ?? null,
        processor: p?.payoutId ?? null,
        bank: b ? (b.customerRef ?? b.text) : null,
      },
    },
  ];

  return (
    <div
      className="overflow-x-auto rounded-md border border-zinc-200 dark:border-zinc-800"
      tabIndex={0}
      role="region"
      aria-label="Evidence"
    >
      <table className="w-full text-left text-sm">
        <caption className="sr-only">
          The break's record in the ledger, the MockPay settlement file and the bank statement
        </caption>
        <thead className="bg-zinc-50 text-xs text-zinc-700 dark:bg-zinc-900 dark:text-zinc-300">
          <tr>
            <th scope="col" className="px-2 py-1.5 font-semibold">
              <span className="sr-only">Field</span>
            </th>
            {SIDES.map(({ side, title }) => (
              <th key={side} scope="col" className="px-2 py-1.5 font-semibold">
                {title}
              </th>
            ))}
          </tr>
        </thead>
        <tbody className="divide-y divide-zinc-200 dark:divide-zinc-800">
          {rows.map((row) => (
            <tr key={row.label}>
              <th scope="row" className="px-2 py-1.5 text-xs font-medium text-zinc-700 dark:text-zinc-300">
                {row.label}
              </th>
              {SIDES.map(({ side }) => (
                <td key={side} className="px-2 py-1.5 align-top">
                  {row.cells[side] ?? <span className="text-zinc-600 dark:text-zinc-400">–</span>}
                </td>
              ))}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}
