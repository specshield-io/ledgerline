import { Play } from "lucide-react";
import { useId, useState } from "react";
import { useSearchParams } from "react-router";
import { ApiError, type BankFormat } from "../../api/client";
import { useStartReconScenario } from "../../api/queries";
import { DEFAULT_RECON_SCENARIO, RECON_SCENARIOS } from "../../lib/recon";
import { useToast } from "../../state/toast";

/** Pick a scenario and a bank statement format, run it on a fresh synthetic processor account, and open the run. */
export function ReconScenarioPicker() {
  const [slug, setSlug] = useState(DEFAULT_RECON_SCENARIO.slug);
  const [format, setFormat] = useState<BankFormat>("BAI2");
  const start = useStartReconScenario();
  const toast = useToast();
  const [, setParams] = useSearchParams();
  const id = useId();
  const scenario = RECON_SCENARIOS.find((s) => s.slug === slug) ?? DEFAULT_RECON_SCENARIO;

  const run = () =>
    start.mutate(
      { slug, bankFormat: format },
      {
        onSuccess: (accepted) =>
          setParams((p) => {
            p.set("run", accepted.runId);
            p.delete("break");
            return p;
          }),
        onError: (error) =>
          toast({
            variant: "error",
            title: "Could not start the scenario",
            description: error instanceof ApiError ? error.message : "The API is not reachable.",
          }),
      },
    );

  return (
    <section
      aria-labelledby={`${id}-heading`}
      className="rounded-md border border-zinc-200 p-4 dark:border-zinc-800"
    >
      <h3 id={`${id}-heading`} className="text-sm font-semibold">
        Run a reconciliation scenario
      </h3>
      <div className="mt-3 flex flex-wrap items-end gap-4">
        <label className="flex flex-col gap-1 text-sm">
          <span>Scenario</span>
          <select value={slug} onChange={(e) => setSlug(e.target.value)} className="field">
            {RECON_SCENARIOS.map((s) => (
              <option key={s.slug} value={s.slug}>
                {s.title}
              </option>
            ))}
          </select>
        </label>
        <fieldset className="flex items-center gap-3 text-sm">
          <legend className="mb-1">Bank statement format</legend>
          {(["BAI2", "CSV"] as const).map((f) => (
            <label key={f} className="flex items-center gap-1">
              <input
                type="radio"
                name={`${id}-format`}
                value={f}
                checked={format === f}
                onChange={() => setFormat(f)}
                className="focus-ring"
              />
              {f}
            </label>
          ))}
        </fieldset>
        <button type="button" className="btn btn-primary" onClick={run} disabled={start.isPending}>
          <Play aria-hidden="true" className="size-4" />
          {start.isPending ? "Starting…" : "Run"}
        </button>
      </div>
      <p className="mt-3 text-sm text-zinc-700 dark:text-zinc-300">{scenario.explanation}</p>
      <p className="mt-1 text-sm">
        <span className="font-medium">Watch for: </span>
        {scenario.watchFor}
      </p>
    </section>
  );
}
