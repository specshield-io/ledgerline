import { BookOpen, CalendarPlus, ExternalLink, FileText, Landmark } from "lucide-react";
import type { ReactNode } from "react";
import { ApiError, type ReconReportDto, type ReconRunDetail, type TrialBalance } from "../../api/client";
import { useAdvanceBankDay } from "../../api/queries";
import { formatMinor } from "../../lib/recon";
import { useToast } from "../../state/toast";

function Card({
  title,
  icon,
  children,
  footer,
}: {
  title: string;
  icon: ReactNode;
  children: ReactNode;
  footer?: ReactNode;
}) {
  return (
    <section aria-label={title} className="rounded-md border border-zinc-200 p-4 dark:border-zinc-800">
      <h3 className="flex items-center gap-2 text-sm font-semibold">
        {icon}
        {title}
      </h3>
      <dl className="mt-2 space-y-1 text-sm">{children}</dl>
      {footer && <div className="flex flex-wrap items-center gap-3">{footer}</div>}
    </section>
  );
}

function Row({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div className="flex items-baseline justify-between gap-3">
      <dt className="text-zinc-700 dark:text-zinc-300">{label}</dt>
      <dd className="min-w-0 truncate text-right tabular-nums">{children}</dd>
    </div>
  );
}

function RawLink({ href, what }: { href: string; what: string }) {
  return (
    <a
      href={href}
      target="_blank"
      rel="noopener noreferrer"
      className="link mt-2 inline-flex items-center gap-1 text-sm"
    >
      <ExternalLink aria-hidden="true" className="size-3.5" />
      View raw file<span className="sr-only"> ({what}, opens in a new tab)</span>
    </a>
  );
}

function AdvanceBankDay({ run }: { run: ReconRunDetail }) {
  const advance = useAdvanceBankDay(run.id);
  const toast = useToast();
  return (
    <button
      type="button"
      className="btn mt-3"
      disabled={advance.isPending}
      onClick={() =>
        advance.mutate(undefined, {
          onSuccess: (result) =>
            toast({
              variant: "success",
              title: `Bank day ${result.bankDaysDelivered} of ${run.bankDaysTotal ?? "?"} delivered`,
              description:
                result.outcome === "DUPLICATE"
                  ? "The bank resent a file already received; it was ignored as a duplicate."
                  : "The bank layer was reconciled again against the new statement.",
            }),
          onError: (error) =>
            toast({
              variant: "error",
              title: "Could not advance the bank day",
              description: error instanceof ApiError ? error.message : "The API is not reachable.",
            }),
        })
      }
    >
      <CalendarPlus aria-hidden="true" className="size-4" />
      {advance.isPending ? "Delivering…" : "Advance bank day"}
    </button>
  );
}

/** The three sources reconciled: the ledger, MockPay's settlement file and the bank statement. */
export function SourceTiles({
  run,
  report,
  trialBalance,
}: {
  run: ReconRunDetail;
  report: ReconReportDto | undefined;
  trialBalance: TrialBalance | undefined;
}) {
  const s = run.stats ?? {};
  const balance = (code: string) => trialBalance?.rows?.find((r) => r.accountCode === code)?.balanceMinor;
  const settlementSha = report?.header.settlementFile?.sha256;
  const bank = report?.header.bankFile;
  const closing = report?.proofs.find((p) => p.accountCode === "1000")?.externalMinor;
  const payouts = report?.matchResults.find((l) => l.layer === "L2")?.eligibleCount;
  const moreDays = run.bankDaysTotal !== null && run.bankDaysDelivered < run.bankDaysTotal;

  return (
    <div className="grid gap-3 lg:grid-cols-3">
      <Card title="Ledger" icon={<BookOpen aria-hidden="true" className="size-4" />}>
        <Row label="Journal items reconciled">{s.ledgerItems ?? "–"}</Row>
        {["1000", "1010", "1100"].map((code) => {
          const minor = balance(code);
          return (
            <Row key={code} label={`Balance ${code}`}>
              {minor === undefined ? "–" : formatMinor(minor)}
            </Row>
          );
        })}
      </Card>
      <Card
        title="MockPay settlement"
        icon={<FileText aria-hidden="true" className="size-4" />}
        footer={
          run.settlementFileName && (
            <RawLink href={`/api/v1/recon/runs/${run.id}/files/settlement`} what="MockPay settlement CSV" />
          )
        }
      >
        <Row label="File">
          <span className="font-mono text-xs" title={run.settlementFileName ?? undefined}>
            {run.settlementFileName ?? "–"}
          </span>
        </Row>
        <Row label="Rows">{s.settlementLines ?? "–"}</Row>
        <Row label="PAID payouts">{payouts ?? "–"}</Row>
        <Row label="SHA-256">
          <span className="font-mono text-xs">{settlementSha ? `${settlementSha.slice(0, 12)}…` : "–"}</span>
        </Row>
      </Card>
      <Card
        title="Bank"
        icon={<Landmark aria-hidden="true" className="size-4" />}
        footer={
          <>
            {run.bankFileName && (
              <RawLink href={`/api/v1/recon/runs/${run.id}/files/bank`} what="bank statement" />
            )}
            {run.status === "COMPLETED" && moreDays && <AdvanceBankDay run={run} />}
          </>
        }
      >
        <Row label="Format">{run.bankFormat ?? "–"}</Row>
        <Row label="Account">{bank?.accountRef ?? "–"}</Row>
        <Row label="As of">
          {run.bankStatementAsOf ?? "–"}
          {bank?.asOfModifier === 2 ? " (final)" : ""}
        </Row>
        <Row label="Closing ledger">{closing === undefined ? "–" : formatMinor(closing)}</Row>
        <Row label="Bank days">
          {run.bankDaysDelivered} of {run.bankDaysTotal ?? "–"}
        </Row>
      </Card>
    </div>
  );
}
