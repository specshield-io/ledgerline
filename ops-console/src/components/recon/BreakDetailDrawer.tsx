import { Dialog } from "radix-ui";
import { Check, UserCog, X } from "lucide-react";
import { useId, useLayoutEffect, useRef, useState } from "react";
import { useSearchParams } from "react-router";
import type { OwnerTeam, ReconBreakView } from "../../api/client";
import { useBreakAction, useReconBreak } from "../../api/queries";
import {
  ACCOUNT_NAME,
  BREAK_TYPE_LABEL,
  formatMinor,
  formatSignedMinor,
  formatUtc,
  LAYER_LABEL,
  OWNER_LABEL,
  OWNERS,
  RESOLUTION_LABEL,
  TERMINAL_BREAK_STATUSES,
  type ResolutionCode,
} from "../../lib/recon";
import { RECON_BREAK_STATUS, SEVERITY } from "../../lib/status";
import { useAuth } from "../../state/auth";
import { useToast } from "../../state/toast";
import { ApiDownState } from "../ApiDownState";
import { StatusBadge } from "../StatusBadge";
import { actionError } from "./actionErrors";
import { EvidenceGrid } from "./EvidenceGrid";
import { ResolutionDialog } from "./ResolutionDialog";

function Section({ title, children }: { title: string; children: React.ReactNode }) {
  const id = useId();
  return (
    <section aria-labelledby={id} className="space-y-2">
      <h3 id={id} className="text-sm font-semibold">
        {title}
      </h3>
      {children}
    </section>
  );
}

function Header({ detail }: { detail: ReconBreakView }) {
  return (
    <div className="mt-2 space-y-2 text-sm">
      <div className="flex flex-wrap items-center gap-2" data-testid="break-badges">
        <span className="rounded-full px-2 py-0.5 text-xs font-medium ring-1 ring-zinc-300 ring-inset dark:ring-zinc-700">
          {detail.layer} · {LAYER_LABEL[detail.layer]}
        </span>
        <StatusBadge presentation={SEVERITY[detail.severity]} />
        <span data-testid="break-status">
          <StatusBadge presentation={RECON_BREAK_STATUS[detail.status]} />
        </span>
      </div>
      <dl className="grid grid-cols-[auto_minmax(0,1fr)] gap-x-3 gap-y-0.5">
        <dt className="text-zinc-700 dark:text-zinc-300">Owner</dt>
        <dd>{OWNER_LABEL[detail.ownerTeam]}</dd>
        <dt className="text-zinc-700 dark:text-zinc-300">Age</dt>
        <dd>
          {detail.ageBusinessDays} business days ({detail.agingBucket})
        </dd>
        <dt className="text-zinc-700 dark:text-zinc-300">SLA due</dt>
        <dd>
          {formatUtc(detail.slaDueAt)}
          {detail.slaBreached && (
            <span className="ml-2 font-medium text-rose-800 dark:text-rose-300">Breached</span>
          )}
        </dd>
        <dt className="text-zinc-700 dark:text-zinc-300">Amount</dt>
        <dd className="tabular-nums">{formatMinor(detail.amountMinor)}</dd>
      </dl>
    </div>
  );
}

function Actions({ detail, onMatch }: { detail: ReconBreakView; onMatch: () => void }) {
  const { session } = useAuth();
  const toast = useToast();
  const assign = useBreakAction("assign");
  const approve = useBreakAction("approve");
  const reject = useBreakAction("reject");
  const [team, setTeam] = useState<OwnerTeam>(detail.ownerTeam);
  const [rejectNote, setRejectNote] = useState("");
  const teamId = useId();
  const rejectId = useId();
  const fourEyesId = useId();
  const terminal = TERMINAL_BREAK_STATUSES.has(detail.status);
  const pending = detail.status === "PENDING_APPROVAL";
  const ownProposal = session !== null && detail.proposedBy === `operator:${session.username}`;

  if (terminal) {
    return (
      <p className="text-sm text-zinc-700 dark:text-zinc-300">
        Closed{detail.resolutionCode ? `: ${RESOLUTION_LABEL[detail.resolutionCode as ResolutionCode]}` : ""}.
        No further action.
      </p>
    );
  }

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-end gap-2">
        <label htmlFor={teamId} className="flex flex-col gap-1 text-sm">
          <span>Owner team</span>
          <select
            id={teamId}
            value={team}
            onChange={(e) => setTeam(e.target.value as OwnerTeam)}
            className="field"
          >
            {OWNERS.map((o) => (
              <option key={o} value={o}>
                {OWNER_LABEL[o]}
              </option>
            ))}
          </select>
        </label>
        <button
          type="button"
          className="btn"
          disabled={assign.isPending || team === detail.ownerTeam}
          onClick={() =>
            assign.mutate(
              { id: detail.id, body: { ownerTeam: team, version: detail.version } },
              {
                onSuccess: () => toast({ variant: "success", title: `Assigned to ${OWNER_LABEL[team]}` }),
                onError: (error) => toast(actionError("Could not assign the break", error)),
              },
            )
          }
        >
          <UserCog aria-hidden="true" className="size-4" />
          Assign
        </button>
        {!pending && detail.allowedResolutionCodes.length > 0 && (
          <button type="button" className="btn btn-primary" onClick={onMatch}>
            Propose resolution
          </button>
        )}
      </div>
      {pending && (
        <div className="space-y-2 rounded-md border border-amber-300 p-3 dark:border-amber-800">
          <p className="text-sm">
            Proposed{" "}
            <strong>
              {detail.resolutionCode
                ? RESOLUTION_LABEL[detail.resolutionCode as ResolutionCode]
                : "resolution"}
            </strong>{" "}
            by {detail.proposedBy ?? "an operator"}
            {detail.resolutionNote ? `: “${detail.resolutionNote}”` : "."}
          </p>
          {ownProposal && (
            <p id={fourEyesId} className="text-sm font-medium text-amber-900 dark:text-amber-200">
              You proposed this resolution. A different admin must approve it (four-eyes).
            </p>
          )}
          <div className="flex flex-wrap items-end gap-2">
            <button
              type="button"
              className="btn btn-primary"
              disabled={ownProposal || approve.isPending}
              aria-describedby={ownProposal ? fourEyesId : undefined}
              onClick={() =>
                approve.mutate(
                  { id: detail.id, body: { version: detail.version } },
                  {
                    onSuccess: () => toast({ variant: "success", title: `BRK-${detail.id} approved` }),
                    onError: (error) => toast(actionError("Could not approve", error)),
                  },
                )
              }
            >
              <Check aria-hidden="true" className="size-4" />
              Approve
            </button>
            <label htmlFor={rejectId} className="flex min-w-48 flex-1 flex-col gap-1 text-sm">
              <span>Reason for rejecting</span>
              <input
                id={rejectId}
                value={rejectNote}
                maxLength={500}
                onChange={(e) => setRejectNote(e.target.value)}
                className="field"
              />
            </label>
            <button
              type="button"
              className="btn"
              disabled={reject.isPending || rejectNote.trim() === ""}
              onClick={() =>
                reject.mutate(
                  { id: detail.id, body: { note: rejectNote.trim(), version: detail.version } },
                  {
                    onSuccess: () => {
                      setRejectNote("");
                      toast({ variant: "info", title: `BRK-${detail.id} sent back for investigation` });
                    },
                    onError: (error) => toast(actionError("Could not reject", error)),
                  },
                )
              }
            >
              Reject
            </button>
          </div>
        </div>
      )}
    </div>
  );
}

function Body({ detail, focusHome }: { detail: ReconBreakView; focusHome: () => HTMLElement | null }) {
  const { isAdmin } = useAuth();
  // Stays mounted while it closes, so Radix can finish closing and hand focus back; `n` starts a fresh form per opening.
  const [dialog, setDialog] = useState<{
    n: number;
    open: boolean;
    code?: ResolutionCode;
    candidateRef?: string;
  }>({
    n: 0,
    open: false,
  });
  const openDialog = (code?: ResolutionCode, candidateRef?: string) =>
    setDialog((d) => ({ n: d.n + 1, open: true, code, candidateRef }));
  const canAct =
    isAdmin && !TERMINAL_BREAK_STATUSES.has(detail.status) && detail.status !== "PENDING_APPROVAL";
  const effects = Object.entries(detail.ledgerEffects).sort(([a], [b]) => a.localeCompare(b));

  return (
    <div className="space-y-6">
      <EvidenceGrid detail={detail} />
      <Section title="Why it broke">
        <ol className="list-decimal space-y-1 pl-5 text-sm">
          {detail.rulesTried.map((r, i) => (
            <li key={`${r.rule}-${i}`}>
              <span className="font-mono">{r.rule}</span> · {r.result}
              {r.detail && <span className="text-zinc-700 dark:text-zinc-300"> · {r.detail}</span>}
            </li>
          ))}
        </ol>
      </Section>
      {detail.candidates.length > 0 && (
        <Section title="Candidates">
          <div className="overflow-x-auto">
            <table className="w-full text-left text-sm">
              <caption className="sr-only">Possible matches for this break, best first</caption>
              <thead className="text-xs text-zinc-700 dark:text-zinc-300">
                <tr>
                  <th scope="col" className="py-1 pr-2 font-semibold">
                    Reference
                  </th>
                  <th scope="col" className="py-1 pr-2 text-right font-semibold">
                    Amount
                  </th>
                  <th scope="col" className="py-1 pr-2 font-semibold">
                    Date
                  </th>
                  <th scope="col" className="py-1 pr-2 text-right font-semibold">
                    Score
                  </th>
                  {canAct && (
                    <th scope="col" className="py-1 font-semibold">
                      <span className="sr-only">Action</span>
                    </th>
                  )}
                </tr>
              </thead>
              <tbody className="divide-y divide-zinc-200 dark:divide-zinc-800">
                {detail.candidates.map((c) => (
                  <tr key={c.ref} data-testid="candidate-row">
                    <td className="py-1 pr-2 font-mono text-xs break-all">{c.ref}</td>
                    <td className="py-1 pr-2 text-right tabular-nums">{formatMinor(c.amountMinor)}</td>
                    <td className="py-1 pr-2 whitespace-nowrap">{c.date}</td>
                    <td className="py-1 pr-2 text-right tabular-nums">{c.score}</td>
                    {canAct && (
                      <td className="py-1">
                        <button
                          type="button"
                          className="btn"
                          aria-label={`Match this: ${c.ref}`}
                          onClick={() => openDialog("MATCHED_MANUALLY", c.ref)}
                        >
                          Match this
                        </button>
                      </td>
                    )}
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </Section>
      )}
      <Section title="Ledger effect">
        {effects.length === 0 ? (
          <p className="text-sm">None: the ledger is not affected.</p>
        ) : (
          <ul className="space-y-0.5 text-sm tabular-nums">
            {effects.map(([code, minor]) => (
              <li key={code}>
                {code} {ACCOUNT_NAME[code] ?? "Account"}: {formatSignedMinor(minor)}
              </li>
            ))}
          </ul>
        )}
      </Section>
      {isAdmin && (
        <Section title="Actions">
          <Actions detail={detail} onMatch={() => openDialog()} />
        </Section>
      )}
      <Section title="Trail">
        <ol className="space-y-2 border-l border-zinc-300 pl-4 text-sm dark:border-zinc-700">
          {detail.events.map((e, i) => (
            <li key={`${e.createdAt}-${i}`} data-testid="break-event">
              <div className="font-medium">
                {e.event}
                {e.fromStatus ? ` · ${e.fromStatus} → ${e.toStatus}` : ` · ${e.toStatus}`}
              </div>
              <div className="text-zinc-700 dark:text-zinc-300">
                {e.actor} · <time dateTime={e.createdAt}>{formatUtc(e.createdAt)}</time>
              </div>
              {e.note && <div>{e.note}</div>}
            </li>
          ))}
        </ol>
      </Section>
      {dialog.n > 0 && (
        <ResolutionDialog
          key={dialog.n}
          detail={detail}
          open={dialog.open}
          onOpenChange={(open) => setDialog((d) => ({ ...d, open }))}
          initialCode={dialog.code}
          candidateRef={dialog.candidateRef}
          returnFocusTo={focusHome}
        />
      )}
    </div>
  );
}

/** The break in ?break=<id>: its evidence, why it broke, candidates, ledger effect, actions and trail. */
export function BreakDetailDrawer() {
  const [params, setParams] = useSearchParams();
  const raw = params.get("break");
  const id = raw !== null && /^\d+$/.test(raw) ? Number(raw) : null;
  const detail = useReconBreak(id);
  const home = useRef<HTMLDivElement | null>(null);

  // Opened from a URL parameter, not a Radix trigger: remember what had focus and give it back on close.
  const returnFocus = useRef<HTMLElement | null>(null);
  useLayoutEffect(() => {
    if (id !== null && document.activeElement instanceof HTMLElement && !returnFocus.current) {
      returnFocus.current = document.activeElement;
    }
  }, [id]);

  const close = () =>
    setParams((p) => {
      p.delete("break");
      return p;
    });

  return (
    <Dialog.Root open={id !== null} onOpenChange={(open) => !open && close()}>
      <Dialog.Portal>
        <Dialog.Overlay className="fixed inset-0 z-40 bg-zinc-950/40" />
        <Dialog.Content
          className="fixed inset-y-0 right-0 z-50 flex w-full max-w-2xl flex-col bg-white shadow-xl focus:outline-none dark:bg-zinc-950"
          onCloseAutoFocus={(event) => {
            const target = returnFocus.current;
            returnFocus.current = null;
            if (target?.isConnected) {
              event.preventDefault();
              target.focus();
            }
          }}
        >
          <header className="flex items-start justify-between gap-3 border-b border-zinc-200 p-4 dark:border-zinc-800">
            <div className="min-w-0">
              <Dialog.Title className="text-lg font-semibold">
                <span className="font-mono">BRK-{id ?? ""}</span>
              </Dialog.Title>
              <Dialog.Description className="text-sm text-zinc-700 dark:text-zinc-300">
                {detail.data ? BREAK_TYPE_LABEL[detail.data.breakType] : "Reconciliation break"}
              </Dialog.Description>
              {detail.data && <Header detail={detail.data} />}
            </div>
            <Dialog.Close aria-label="Close break details" className="btn-icon">
              <X aria-hidden="true" className="size-5" />
            </Dialog.Close>
          </header>
          <div
            ref={home}
            className="flex-1 overflow-y-auto p-4"
            tabIndex={0}
            role="region"
            aria-label="Break details"
          >
            {detail.isError && !detail.data ? (
              <ApiDownState error={detail.error} what="this break" onRetry={() => void detail.refetch()} />
            ) : detail.data ? (
              <Body detail={detail.data} focusHome={() => home.current} />
            ) : (
              <p className="text-sm">Loading break…</p>
            )}
          </div>
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}
