import { Dialog } from "radix-ui";
import { X } from "lucide-react";
import { useId, useState, type FormEvent } from "react";
import type { ReconBreakView } from "../../api/client";
import { useBreakAction } from "../../api/queries";
import { RESOLUTION_LABEL, type ResolutionCode } from "../../lib/recon";
import { useToast } from "../../state/toast";
import { actionError } from "./actionErrors";

/** Proposes a resolution for a break: a code the break allows, a required note and, for a manual match, the candidate. */
export function ResolutionDialog({
  detail,
  open,
  onOpenChange,
  initialCode,
  candidateRef,
  returnFocusTo,
}: {
  detail: ReconBreakView;
  open: boolean;
  onOpenChange: (open: boolean) => void;
  initialCode?: ResolutionCode;
  candidateRef?: string;
  /** Where focus goes on close, since the button that opened the dialog may be gone by then (a resolved break). */
  returnFocusTo?: () => HTMLElement | null;
}) {
  const allowed = detail.allowedResolutionCodes as ResolutionCode[];
  const [code, setCode] = useState<ResolutionCode | "">(initialCode ?? allowed[0] ?? "");
  const [note, setNote] = useState("");
  const propose = useBreakAction("propose");
  const toast = useToast();
  const codeId = useId();
  const noteId = useId();
  const approvalId = useId();
  const needsApproval = code !== "" && (detail.requiresApprovalFor as string[]).includes(code);

  const submit = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (code === "" || note.trim() === "") {
      return;
    }
    propose.mutate(
      {
        id: detail.id,
        body: {
          resolutionCode: code,
          note: note.trim(),
          candidateRef: candidateRef ?? null,
          version: detail.version,
        },
      },
      {
        onSuccess: (result) => {
          toast({
            variant: "success",
            title: result.status === "PENDING_APPROVAL" ? "Sent for approval" : "Break resolved",
            description: `BRK-${detail.id}: ${RESOLUTION_LABEL[code]}.`,
          });
          onOpenChange(false);
        },
        onError: (error) => toast(actionError("Could not propose the resolution", error)),
      },
    );
  };

  return (
    <Dialog.Root open={open} onOpenChange={onOpenChange}>
      <Dialog.Portal>
        <Dialog.Overlay className="fixed inset-0 z-[60] bg-zinc-950/40" />
        <Dialog.Content
          onCloseAutoFocus={(event) => {
            const target = returnFocusTo?.();
            if (target) {
              event.preventDefault();
              target.focus();
            }
          }}
          className="fixed top-1/2 left-1/2 z-[70] w-[calc(100%-2rem)] max-w-md -translate-x-1/2 -translate-y-1/2 rounded-lg bg-white p-5 shadow-xl dark:bg-zinc-900"
        >
          <div className="flex items-start justify-between">
            <Dialog.Title className="text-base font-semibold">
              Propose resolution for BRK-{detail.id}
            </Dialog.Title>
            <Dialog.Close aria-label="Close" className="btn-icon">
              <X aria-hidden="true" className="size-4" />
            </Dialog.Close>
          </div>
          <Dialog.Description className="mt-1 text-sm text-zinc-700 dark:text-zinc-300">
            {candidateRef ? (
              <>
                Match with <span className="font-mono">{candidateRef}</span>.
              </>
            ) : (
              "Choose how this break is resolved and say why."
            )}
          </Dialog.Description>
          <form onSubmit={submit} className="mt-4 space-y-3">
            <div className="space-y-1">
              <label htmlFor={codeId} className="block text-sm font-medium">
                Resolution
              </label>
              <select
                id={codeId}
                value={code}
                onChange={(e) => setCode(e.target.value as ResolutionCode)}
                className="field w-full"
                aria-describedby={needsApproval ? approvalId : undefined}
              >
                {allowed.map((c) => (
                  <option key={c} value={c}>
                    {RESOLUTION_LABEL[c]}
                  </option>
                ))}
              </select>
              {needsApproval && (
                <p id={approvalId} className="text-sm text-amber-900 dark:text-amber-200">
                  Requires approval: a different admin must approve it before it takes effect.
                </p>
              )}
            </div>
            <div className="space-y-1">
              <label htmlFor={noteId} className="block text-sm font-medium">
                Note (required)
              </label>
              <textarea
                id={noteId}
                required
                rows={3}
                maxLength={500}
                value={note}
                onChange={(e) => setNote(e.target.value)}
                className="field w-full"
              />
            </div>
            <div className="flex justify-end gap-2">
              <Dialog.Close className="btn">Cancel</Dialog.Close>
              <button
                type="submit"
                className="btn btn-primary"
                disabled={propose.isPending || code === "" || note.trim() === ""}
              >
                {propose.isPending ? "Sending…" : "Propose"}
              </button>
            </div>
          </form>
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}
