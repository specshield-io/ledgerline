import { screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { describe, expect, it } from "vitest";
import { RECON_RUN_ID } from "../../test/fixtures";
import { LocationProbe } from "../../test/LocationProbe";
import { renderWithProviders } from "../../test/render";
import { ReconPage } from "./ReconPage";

function renderPage(route: string) {
  return renderWithProviders(
    <>
      <ReconPage />
      <LocationProbe />
    </>,
    { route },
  );
}

describe("reconciliation page", () => {
  it("opens on the dashboard of the latest run, with its figures and sources", async () => {
    renderPage("/recon");

    const dashboard = screen.getByRole("tab", { name: "Dashboard" });
    expect(dashboard).toHaveAttribute("aria-selected", "true");
    expect(await screen.findByText("79.16%")).toBeInTheDocument();
    expect(screen.getByRole("region", { name: "MockPay settlement" })).toBeInTheDocument();
    expect(screen.getByText("mp_acct_7f3a9c21")).toBeInTheDocument();
    expect(await screen.findByRole("button", { name: "Advance bank day" })).toBeInTheDocument();
    const settlement = screen.getByRole("region", { name: "MockPay settlement" });
    expect(within(settlement).getByText("aaaaaaaaaaaa…")).toBeInTheDocument();
    expect(within(settlement).getByRole("link", { name: /View raw file/ })).toHaveAttribute(
      "href",
      `/api/v1/recon/runs/${RECON_RUN_ID}/files/settlement`,
    );
    expect(screen.getByRole("radio", { name: "BAI2" })).toBeChecked();
  });

  it("switching tabs keeps the run in the URL", async () => {
    const user = userEvent.setup();
    renderPage(`/recon?run=${RECON_RUN_ID}`);

    await user.click(screen.getByRole("tab", { name: "Break queue" }));

    expect(screen.getByTestId("location")).toHaveTextContent(`/recon?view=breaks&run=${RECON_RUN_ID}`);
    expect(screen.getByRole("tab", { name: "Break queue" })).toHaveAttribute("aria-selected", "true");
    expect(await screen.findAllByTestId("break-row")).toHaveLength(2);

    await user.click(screen.getByRole("tab", { name: "Invariants" }));
    expect(screen.getByTestId("location")).toHaveTextContent(`view=invariants&run=${RECON_RUN_ID}`);
    expect(await screen.findByText("9 of 10 pass · 1 not applicable")).toBeInTheDocument();

    await user.click(screen.getByRole("tab", { name: "Report" }));
    expect(await screen.findByRole("heading", { name: "9. Sign-off" })).toBeInTheDocument();
  });

  it("?break= opens the break drawer over any view", async () => {
    renderPage(`/recon?view=report&run=${RECON_RUN_ID}&break=1`);

    expect(await screen.findByRole("dialog", { name: "BRK-1" })).toBeInTheDocument();
  });

  it("an unknown view falls back to the dashboard", () => {
    renderPage(`/recon?view=nope&run=${RECON_RUN_ID}`);

    expect(screen.getByRole("tab", { name: "Dashboard" })).toHaveAttribute("aria-selected", "true");
  });
});
