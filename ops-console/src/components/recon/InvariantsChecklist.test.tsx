import { screen, within } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import { RECON_ACCOUNT } from "../../test/fixtures";
import { renderWithProviders } from "../../test/render";
import { InvariantsChecklist } from "./InvariantsChecklist";

describe("invariants checklist", () => {
  it("counts passes and not-applicable checks, and shows the trial balance totals", async () => {
    renderWithProviders(<InvariantsChecklist processorAccountId={RECON_ACCOUNT} />);

    expect(await screen.findByText("9 of 10 pass · 1 not applicable")).toBeInTheDocument();
    const list = screen.getByRole("region", { name: "Ledger invariants" });
    expect(within(list).getAllByTestId("invariant")).toHaveLength(10);
    const i9 = within(list).getAllByTestId("invariant")[8];
    expect(i9).toHaveTextContent("I9");
    expect(i9).toHaveTextContent("Not applicable");
    expect(await screen.findByText("Debits equal credits")).toBeInTheDocument();
    expect(screen.getByRole("rowheader", { name: "Totals" })).toBeInTheDocument();
  });
});
