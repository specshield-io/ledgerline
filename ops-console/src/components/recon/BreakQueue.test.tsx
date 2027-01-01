import { screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { describe, expect, it } from "vitest";
import { BREAKS, RECON_RUN_ID } from "../../test/fixtures";
import { LocationProbe } from "../../test/LocationProbe";
import { renderWithProviders } from "../../test/render";
import { server } from "../../test/server";
import { BreakQueue } from "./BreakQueue";

/** The row at an index, failing the test when it is missing. */
function rowAt(rows: HTMLElement[], index: number): HTMLElement {
  const row = rows[index];
  if (!row) {
    throw new Error(`no break row ${index}`);
  }
  return row;
}

function renderQueue() {
  return renderWithProviders(
    <>
      <BreakQueue runId={RECON_RUN_ID} />
      <LocationProbe />
    </>,
    { route: `/recon?view=breaks&run=${RECON_RUN_ID}` },
  );
}

describe("break queue", () => {
  it("status, type and layer filters go to the API; owner and SLA filter the loaded rows", async () => {
    const queries: string[] = [];
    server.use(
      http.get("*/api/v1/recon/runs/:id/breaks", ({ request }) => {
        const query = new URL(request.url).searchParams;
        queries.push(query.toString());
        return HttpResponse.json(
          BREAKS.filter((b) => !query.get("status") || b.status === query.get("status")),
        );
      }),
    );
    const user = userEvent.setup();
    renderQueue();
    expect(await screen.findAllByTestId("break-row")).toHaveLength(2);

    await user.selectOptions(screen.getByRole("combobox", { name: "Status" }), "OPEN");
    await user.selectOptions(screen.getByRole("combobox", { name: "Layer" }), "L1");
    await user.selectOptions(screen.getByRole("combobox", { name: "Type" }), "FEE_MISMATCH");

    expect(queries).toContain("status=OPEN");
    expect(queries).toContain("status=OPEN&layer=L1");
    expect(queries.at(-1)).toBe("status=OPEN&type=FEE_MISMATCH&layer=L1");
    expect(await screen.findAllByTestId("break-row")).toHaveLength(1);

    await user.selectOptions(screen.getByRole("combobox", { name: "Status" }), "");
    await user.selectOptions(screen.getByRole("combobox", { name: "Type" }), "");
    await user.selectOptions(screen.getByRole("combobox", { name: "Layer" }), "");
    await user.selectOptions(screen.getByRole("combobox", { name: "Owner" }), "PAYMENTS_OPS");
    expect(await screen.findAllByTestId("break-row")).toHaveLength(1);
    await user.selectOptions(screen.getByRole("combobox", { name: "Owner" }), "");
    await user.click(screen.getByRole("checkbox", { name: "SLA breached only" }));
    const rows = await screen.findAllByTestId("break-row");
    expect(rows).toHaveLength(1);
    expect(within(rowAt(rows, 0)).getByText("BRK-2")).toBeInTheDocument();
    expect(within(rowAt(rows, 0)).getByText("Breached")).toBeInTheDocument();
  });

  it("a row opens its break through ?break=, and every status is text as well as colour", async () => {
    const user = userEvent.setup();
    renderQueue();

    const rows = await screen.findAllByTestId("break-row");
    expect(within(rowAt(rows, 0)).getByText("Open")).toBeInTheDocument();
    expect(within(rowAt(rows, 1)).getByText("Pending approval")).toBeInTheDocument();
    expect(within(rowAt(rows, 0)).getByText("$0.49")).toBeInTheDocument();
    expect(within(rowAt(rows, 0)).getByText("$7.33 → $7.82")).toBeInTheDocument();
    expect(within(rowAt(rows, 1)).getByText("80")).toBeInTheDocument();
    expect(within(rowAt(rows, 1)).getByText("PICK_CANDIDATE")).toBeInTheDocument();

    await user.click(within(rowAt(rows, 1)).getByText("Ambiguous match"));
    expect(screen.getByTestId("location")).toHaveTextContent("break=2");

    await user.click(screen.getByRole("button", { name: "Open break BRK-1" }));
    expect(screen.getByTestId("location")).toHaveTextContent("break=1");
  });

  it("shows the API-down state when the breaks cannot be loaded", async () => {
    server.use(http.get("*/api/v1/recon/runs/:id/breaks", () => HttpResponse.error()));
    renderQueue();

    expect(await screen.findByText("Could not load the breaks.")).toBeInTheDocument();
  });

  it("without a run it explains how to get one", () => {
    renderWithProviders(<BreakQueue runId={null} />);

    expect(screen.getByText(/No reconciliation run yet/)).toBeInTheDocument();
  });
});
