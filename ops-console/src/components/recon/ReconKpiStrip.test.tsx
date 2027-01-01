import { screen, within } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import { formatBps, formatMinor } from "../../lib/recon";
import { RECON_STATS, reconRun } from "../../test/fixtures";
import { renderWithProviders } from "../../test/render";
import { ReconKpiStrip } from "./ReconKpiStrip";

describe("reconciliation figures", () => {
  it("formats basis points as percentages and cents as dollars", () => {
    renderWithProviders(<ReconKpiStrip run={reconRun()} />);

    const figures = screen.getByRole("region", { name: "Run figures" });
    expect(within(figures).getByText("79.16%")).toBeInTheDocument();
    expect(within(figures).getByText("82.62%")).toBeInTheDocument();
    expect(within(figures).getByText("$1,234.56")).toBeInTheDocument();
    expect(within(figures).getByText("$474.42")).toBeInTheDocument();
    expect(within(figures).getByText("10/10 pass")).toBeInTheDocument();
    expect(within(figures).getByText("Explained")).toBeInTheDocument();
    expect(within(figures).queryByText("Unexplained", { selector: "span" })).not.toBeInTheDocument();
  });

  it("shows a non-zero unexplained difference in red, with the text Unexplained", () => {
    renderWithProviders(
      <ReconKpiStrip run={reconRun({ stats: { ...RECON_STATS, unexplainedCashMinor: -1_050 } })} />,
    );

    const badge = screen.getByText("Unexplained", { selector: "span" });
    expect(badge.className).toContain("rose");
    const amount = screen.getByText("-$10.50");
    expect(amount.className).toContain("text-rose-800");
  });

  it("formatting helpers use integer arithmetic for rates and en-US currency for display", () => {
    expect(formatBps(9375)).toBe("93.75%");
    expect(formatBps(5)).toBe("0.05%");
    expect(formatBps(-150)).toBe("-1.50%");
    expect(formatMinor(123_456)).toBe("$1,234.56");
    expect(formatMinor(-934)).toBe("-$9.34");
  });
});
