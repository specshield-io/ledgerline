import { screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { ReconReportDto } from "../../api/client";
import { RECON_REPORT, RECON_RUN_ID } from "../../test/fixtures";
import { renderWithProviders } from "../../test/render";
import { server } from "../../test/server";
import { ReconReportView } from "./ReconReportView";

const ADMIN = { username: "local-admin", roles: ["ADMIN" as const] };
const CHECKER = { username: "local-checker", roles: ["ADMIN" as const] };

function withSignOff(signOff: Record<string, unknown>) {
  server.use(
    http.get("*/api/v1/recon/runs/:id/report", () =>
      HttpResponse.json({ ...RECON_REPORT, signOff } as ReconReportDto),
    ),
  );
}

function renderReport(session: typeof ADMIN | null = null) {
  return renderWithProviders(<ReconReportView runId={RECON_RUN_ID} completed />, { session });
}

describe("report view", () => {
  beforeEach(() => {
    URL.createObjectURL = vi.fn(() => "blob:report");
    URL.revokeObjectURL = vi.fn();
    vi.spyOn(HTMLAnchorElement.prototype, "click").mockImplementation(() => undefined);
  });
  afterEach(() => vi.restoreAllMocks());

  it("renders the sections in the Markdown order", async () => {
    renderReport();

    await screen.findByRole("heading", { name: "1. Three-way proof" });
    const headings = screen.getAllByRole("heading", { level: 3 }).map((h) => h.textContent);
    expect(headings).toEqual([
      "1. Three-way proof",
      "2. MockPay balance roll-forward",
      "3. Match results",
      "4. Breaks by type and age",
      "5. Reconciling items",
      "6. Top 10 open breaks",
      "7. Adjustments and write-offs",
      "8. Ledger invariants",
      "9. Sign-off",
    ]);
    expect(screen.getByText("Auto-match rate: 79.16% by count, 82.62% by value.")).toBeInTheDocument();
  });

  it("each download asks for its representation with the Accept header and saves it", async () => {
    const accepts: (string | null)[] = [];
    server.use(
      http.get("*/api/v1/recon/runs/:id/report", ({ request }) => {
        const accept = request.headers.get("Accept");
        if (accept === "application/json" && accepts.length === 0) {
          return HttpResponse.json(RECON_REPORT);
        }
        accepts.push(accept);
        return new HttpResponse("# report", { headers: { "Content-Type": accept ?? "text/plain" } });
      }),
    );
    const user = userEvent.setup();
    renderReport();

    await user.click(await screen.findByRole("button", { name: "Download Markdown" }));
    await user.click(screen.getByRole("button", { name: "Download CSV" }));
    await user.click(screen.getByRole("button", { name: "Download JSON" }));

    await vi.waitFor(() => expect(accepts).toEqual(["text/markdown", "text/csv", "application/json"]));
    expect(URL.createObjectURL).toHaveBeenCalledTimes(3);
    expect(HTMLAnchorElement.prototype.click).toHaveBeenCalledTimes(3);
  });

  it("signed out: no sign-off buttons, only how to get them", async () => {
    renderReport();

    expect(await screen.findByText("Sign in as an ADMIN to prepare the report.")).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Prepare" })).not.toBeInTheDocument();
  });

  it("an admin can prepare a report nobody prepared yet", async () => {
    renderReport(ADMIN);

    expect(await screen.findByRole("button", { name: "Prepare" })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Review and lock" })).not.toBeInTheDocument();
  });

  it("the preparer cannot review; a different admin can", async () => {
    withSignOff({ locked: false, preparedBy: "operator:local-admin", preparedAt: "2026-12-28T15:10:00Z" });
    const { unmount } = renderReport(ADMIN);

    expect(await screen.findByText(/You prepared this report/)).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Review and lock" })).not.toBeInTheDocument();
    unmount();

    renderReport(CHECKER);
    expect(await screen.findByRole("button", { name: "Review and lock" })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Prepare" })).not.toBeInTheDocument();
  });

  it("a locked report shows the badge, the reviewer and the full SHA-256", async () => {
    const sha = "0123456789abcdef".repeat(4);
    withSignOff({
      locked: true,
      preparedBy: "operator:local-admin",
      preparedAt: "2026-12-28T15:10:00Z",
      reviewedBy: "operator:local-checker",
      reviewedAt: "2026-12-28T15:20:00Z",
      reportSha256: sha,
    });
    renderReport(CHECKER);

    expect(await screen.findByText("Locked")).toBeInTheDocument();
    expect(screen.getByText(/reviewed by operator:local-checker/)).toBeInTheDocument();
    expect(screen.getByTestId("report-sha256")).toHaveTextContent(sha);
    expect(screen.getByRole("button", { name: "Copy report SHA-256" })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /Prepare|Review and lock/ })).not.toBeInTheDocument();
  });
});
