import { CircleCheck, CircleX } from "lucide-react";
import type { TrialBalance, TrialBalanceRow } from "../../api/client";
import { ACCOUNT_NAME, formatMinor } from "../../lib/recon";

/** The processor account's trial balance, with totals and whether debits equal credits. */
export function TrialBalanceTable({ trialBalance }: { trialBalance: TrialBalance }) {
  const rows = trialBalance.rows as TrialBalanceRow[];
  const balanced = trialBalance.totalDebitsMinor === trialBalance.totalCreditsMinor;
  return (
    <section aria-labelledby="trial-balance-heading" className="space-y-2">
      <h3 id="trial-balance-heading" className="text-base font-semibold">
        Trial balance
      </h3>
      <div
        className="overflow-x-auto rounded-md border border-zinc-200 dark:border-zinc-800"
        tabIndex={0}
        role="region"
        aria-labelledby="trial-balance-heading"
      >
        <table className="w-full text-left text-sm">
          <caption className="sr-only">Debits, credits and balance per ledger account, in US dollars</caption>
          <thead className="bg-zinc-50 text-xs text-zinc-700 uppercase dark:bg-zinc-900 dark:text-zinc-300">
            <tr>
              <th scope="col" className="px-3 py-2 font-semibold">
                Code
              </th>
              <th scope="col" className="px-3 py-2 font-semibold">
                Name
              </th>
              <th scope="col" className="px-3 py-2 font-semibold">
                Type
              </th>
              <th scope="col" className="px-3 py-2 text-right font-semibold">
                Debits
              </th>
              <th scope="col" className="px-3 py-2 text-right font-semibold">
                Credits
              </th>
              <th scope="col" className="px-3 py-2 text-right font-semibold">
                Balance
              </th>
            </tr>
          </thead>
          <tbody className="divide-y divide-zinc-200 dark:divide-zinc-800">
            {rows.map((r) => (
              <tr key={r.accountCode}>
                <td className="px-3 py-1.5 font-mono">{r.accountCode}</td>
                <td className="px-3 py-1.5">{r.name || ACCOUNT_NAME[r.accountCode] || ""}</td>
                <td className="px-3 py-1.5">{r.accountType}</td>
                <td className="px-3 py-1.5 text-right tabular-nums">{formatMinor(r.debitsMinor)}</td>
                <td className="px-3 py-1.5 text-right tabular-nums">{formatMinor(r.creditsMinor)}</td>
                <td className="px-3 py-1.5 text-right tabular-nums">{formatMinor(r.balanceMinor)}</td>
              </tr>
            ))}
          </tbody>
          <tfoot className="border-t-2 border-zinc-300 font-semibold dark:border-zinc-700">
            <tr>
              <th scope="row" colSpan={3} className="px-3 py-1.5 text-left">
                Totals
              </th>
              <td className="px-3 py-1.5 text-right tabular-nums">
                {formatMinor(trialBalance.totalDebitsMinor)}
              </td>
              <td className="px-3 py-1.5 text-right tabular-nums">
                {formatMinor(trialBalance.totalCreditsMinor)}
              </td>
              <td className="px-3 py-1.5" />
            </tr>
          </tfoot>
        </table>
      </div>
      <p
        className={`flex items-center gap-1.5 text-sm ${balanced ? "" : "text-rose-800 dark:text-rose-300"}`}
      >
        {balanced ? (
          <CircleCheck aria-hidden="true" className="size-4 text-emerald-700 dark:text-emerald-400" />
        ) : (
          <CircleX aria-hidden="true" className="size-4" />
        )}
        {balanced ? "Debits equal credits" : "Debits do not equal credits"}
      </p>
    </section>
  );
}
