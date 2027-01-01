import { api, unwrap } from "../api/client";

export const REPORT_FORMATS = [
  { accept: "text/markdown", label: "Markdown", ext: "md" },
  { accept: "text/csv", label: "CSV", ext: "csv" },
  { accept: "application/json", label: "JSON", ext: "json" },
] as const;

export type ReportFormat = (typeof REPORT_FORMATS)[number];

/** Fetches the report in one representation (by Accept) and saves it through a Blob URL. */
export async function downloadReport(runId: string, format: ReportFormat, fileStem: string): Promise<void> {
  const text = await unwrap(
    api.GET("/api/v1/recon/runs/{id}/report", {
      params: { path: { id: runId } },
      headers: { Accept: format.accept },
      parseAs: "text",
    }),
  );
  const url = URL.createObjectURL(new Blob([text], { type: format.accept }));
  const link = document.createElement("a");
  link.href = url;
  link.download = `${fileStem}.${format.ext}`;
  document.body.append(link);
  link.click();
  link.remove();
  URL.revokeObjectURL(url);
}
