import { screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { describe, expect, it } from "vitest";
import { breakDetail } from "../../test/fixtures";
import { renderWithProviders } from "../../test/render";
import { server } from "../../test/server";
import { BreakDetailDrawer } from "./BreakDetailDrawer";

const ADMIN = { username: "local-admin", roles: ["ADMIN" as const] };
const CHECKER = { username: "local-checker", roles: ["ADMIN" as const] };

function pendingWriteOff() {
  return breakDetail({
    id: 3,
    breakType: "AMOUNT_MISMATCH",
    status: "PENDING_APPROVAL",
    resolutionCode: "WRITE_OFF",
    resolutionNote: "Below the write-off threshold",
    proposedBy: "operator:local-admin",
    proposedAt: "2026-12-28T15:05:00Z",
    version: 2,
  });
}

function renderDrawer(id: number, session: typeof ADMIN | null = null) {
  return renderWithProviders(<BreakDetailDrawer />, { route: `/recon?view=breaks&break=${id}`, session });
}

describe("break detail drawer", () => {
  it("shows the three sides, marks the differing cell with ≠ and the signed delta, and the ledger effect", async () => {
    renderDrawer(1);

    const drawer = await screen.findByRole("dialog", { name: "BRK-1" });
    const evidence = await within(drawer).findByRole("table", {
      name: /ledger, the MockPay settlement file and the bank/,
    });
    for (const side of ["Ledger", "MockPay settlement", "Bank"]) {
      expect(within(evidence).getByRole("columnheader", { name: side })).toBeInTheDocument();
    }
    const fee = within(evidence).getByRole("row", { name: /^Fee/ });
    expect(within(fee).getByText("≠")).toBeInTheDocument();
    expect(within(fee).getByText("(+$0.49)")).toBeInTheDocument();
    expect(within(evidence).getByText("Not present")).toBeInTheDocument();
    expect(within(drawer).getByText("Fee mismatch")).toBeInTheDocument();
    expect(within(drawer).getByText("1100 Processor Receivable: −$0.49")).toBeInTheDocument();
    const rules = within(drawer).getByRole("region", { name: "Why it broke" });
    expect(within(rules).getAllByRole("listitem")).toHaveLength(2);
    // Signed out: evidence only, no actions.
    expect(within(drawer).queryByRole("heading", { name: "Actions" })).not.toBeInTheDocument();
  });

  it("disables Approve for the admin who proposed the resolution and says why", async () => {
    server.use(http.get("*/api/v1/recon/breaks/:id", () => HttpResponse.json(pendingWriteOff())));
    renderDrawer(3, ADMIN);

    const approve = await screen.findByRole("button", { name: "Approve" });
    expect(approve).toBeDisabled();
    expect(
      screen.getByText("You proposed this resolution. A different admin must approve it (four-eyes)."),
    ).toBeInTheDocument();
    expect(screen.getByTestId("break-status")).toHaveTextContent("Pending approval");
  });

  it("shows the server's four-eyes problem detail in a toast when it refuses an approval", async () => {
    server.use(
      http.get("*/api/v1/recon/breaks/:id", () => HttpResponse.json(pendingWriteOff())),
      http.post("*/api/v1/admin/recon/breaks/:id/approve", () =>
        HttpResponse.json(
          {
            type: "urn:ledgerline:problem:recon-four-eyes-violation",
            title: "Four-eyes rule",
            status: 409,
            detail: "operator:local-checker proposed this resolution, so a different admin must approve it",
          },
          { status: 409, headers: { "Content-Type": "application/problem+json" } },
        ),
      ),
    );
    const user = userEvent.setup();
    renderDrawer(3, CHECKER);

    const approve = await screen.findByRole("button", { name: "Approve" });
    expect(approve).toBeEnabled();
    await user.click(approve);

    expect(await screen.findByText("Could not approve")).toBeInTheDocument();
    expect(screen.getByText(/so a different admin must approve it/)).toBeInTheDocument();
  });

  it("Match this opens the resolution dialog prefilled with a manual match of that candidate", async () => {
    server.use(
      http.get("*/api/v1/recon/breaks/:id", () =>
        HttpResponse.json(
          breakDetail({
            id: 13,
            layer: "L2",
            breakType: "AMBIGUOUS_MATCH",
            allowedResolutionCodes: ["MATCHED_MANUALLY", "WRITE_OFF"],
            requiresApprovalFor: ["WRITE_OFF"],
            candidates: [
              { ref: "bank line 1", amountMinor: 23_721, date: "2026-12-28", score: 80, reasons: [] },
              { ref: "bank line 4", amountMinor: 23_721, date: "2026-12-28", score: 80, reasons: [] },
            ],
          }),
        ),
      ),
    );
    const user = userEvent.setup();
    renderDrawer(13, ADMIN);

    await user.click(await screen.findByRole("button", { name: "Match this: bank line 1" }));

    const dialog = await screen.findByRole("dialog", { name: "Propose resolution for BRK-13" });
    expect(within(dialog).getByRole("combobox", { name: "Resolution" })).toHaveValue("MATCHED_MANUALLY");
    expect(within(dialog).getByText("bank line 1")).toBeInTheDocument();
    expect(within(dialog).queryByText(/Requires approval/)).not.toBeInTheDocument();
    await user.selectOptions(within(dialog).getByRole("combobox", { name: "Resolution" }), "WRITE_OFF");
    expect(within(dialog).getByText(/Requires approval/)).toBeInTheDocument();
    expect(within(dialog).getByRole("button", { name: "Propose" })).toBeDisabled();

    // Closing hands focus back to the drawer, so Escape still reaches it even if the opening button is gone.
    await user.click(within(dialog).getByRole("button", { name: "Cancel" }));
    expect(screen.queryByRole("dialog", { name: "Propose resolution for BRK-13" })).not.toBeInTheDocument();
    expect(screen.getByRole("region", { name: "Break details" })).toHaveFocus();
  });
});
