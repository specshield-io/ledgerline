import { expect, test, type Locator, type Page } from "@playwright/test";
import { ADMIN, CHECKER, signIn, signOut } from "./support";

/**
 * The bad-day scenario end to end: run it, resolve breaks with maker-checker, deliver the next bank day and sign the
 * report off. One test, because each step builds on the state the previous one left.
 */

async function openBreakOfType(page: Page, type: string): Promise<Locator> {
  await page.getByRole("tab", { name: "Break queue" }).click();
  await page.getByRole("combobox", { name: "Type" }).selectOption(type);
  await expect(page.getByTestId("break-row").first()).toBeVisible();
  await page
    .getByTestId("break-row")
    .first()
    .getByRole("button", { name: /^Open break BRK-/ })
    .click();
  const drawer = page.getByRole("dialog", { name: /^BRK-\d+$/ });
  await expect(drawer.getByRole("region", { name: "Evidence" })).toBeVisible();
  return drawer;
}

/** Closes the drawer with its button (Escape would first dismiss a toast, the topmost layer). */
async function closeDrawer(page: Page): Promise<void> {
  await page.getByRole("button", { name: "Close break details" }).click();
  await expect(page.getByRole("dialog")).toBeHidden();
}

test("reconciliation: bad day from run to locked report", async ({ page }) => {
  test.setTimeout(180_000);

  // 1. Run bad-day with a BAI2 statement: every difference is an explained reconciling item.
  await page.goto("/recon");
  await page.getByRole("combobox", { name: "Scenario" }).selectOption("bad-day");
  await page.getByRole("radio", { name: "BAI2" }).check();
  await page.getByRole("button", { name: "Run", exact: true }).click();
  await expect(page).toHaveURL(/run=/);
  await expect(page.getByTestId("kpi-invariants")).toHaveText("10/10 pass", { timeout: 30_000 });
  await expect(page.getByTestId("kpi-unexplained").getByText("$0.00", { exact: true })).toHaveCount(3);

  // 2. Match an ambiguous payout by hand: it resolves at once and its sibling keeps one candidate.
  await signIn(page, ADMIN);
  let drawer = await openBreakOfType(page, "AMBIGUOUS_MATCH");
  await drawer
    .getByRole("button", { name: /^Match this: / })
    .first()
    .click();
  const propose = page.getByRole("dialog", { name: /^Propose resolution for BRK-/ });
  await expect(propose.getByRole("combobox", { name: "Resolution" })).toHaveValue("MATCHED_MANUALLY");
  await propose
    .getByRole("textbox", { name: "Note (required)" })
    .fill("Matched to the deposit by its trace number");
  await propose.getByRole("button", { name: "Propose" }).click();
  await expect(drawer.getByTestId("break-status")).toHaveText("Resolved");
  await closeDrawer(page);
  await page.getByRole("combobox", { name: "Status" }).selectOption("OPEN");
  await expect(page.getByTestId("break-row")).toHaveCount(1);
  await page
    .getByTestId("break-row")
    .first()
    .getByRole("button", { name: /^Open break BRK-/ })
    .click();
  drawer = page.getByRole("dialog", { name: /^BRK-\d+$/ });
  await expect(drawer.getByTestId("candidate-row")).toHaveCount(1);
  await closeDrawer(page);
  await page.getByRole("combobox", { name: "Status" }).selectOption("");

  // 3. Propose a write-off of the amount mismatch: it waits for a second admin.
  drawer = await openBreakOfType(page, "AMOUNT_MISMATCH");
  await drawer.getByRole("button", { name: "Propose resolution" }).click();
  await propose.getByRole("combobox", { name: "Resolution" }).selectOption("WRITE_OFF");
  await expect(propose.getByText(/Requires approval/)).toBeVisible();
  await propose
    .getByRole("textbox", { name: "Note (required)" })
    .fill("Rounding difference below the threshold");
  await propose.getByRole("button", { name: "Propose" }).click();
  await expect(drawer.getByTestId("break-status")).toHaveText("Pending approval");
  await expect(drawer.getByRole("button", { name: "Approve" })).toBeDisabled();
  await expect(
    drawer.getByText("You proposed this resolution. A different admin must approve it (four-eyes)."),
  ).toBeVisible();
  await closeDrawer(page);

  // 4. The checker approves it.
  // Switching accounts keeps the page (a reload would drop the in-memory session).
  await signOut(page);
  await signIn(page, CHECKER);
  drawer = await openBreakOfType(page, "AMOUNT_MISMATCH");
  await drawer.getByRole("button", { name: "Approve" }).click();
  await expect(drawer.getByTestId("break-status")).toHaveText("Written off");
  await closeDrawer(page);

  // 5. The next bank day brings the held payout: the in-transit break clears itself.
  await page.getByRole("tab", { name: "Break queue" }).click();
  await page.getByRole("combobox", { name: "Type" }).selectOption("");
  await page.getByRole("combobox", { name: "Status" }).selectOption("IN_TRANSIT");
  await expect(page.getByTestId("break-row")).toHaveCount(1);
  const inTransitId =
    (await page.getByTestId("break-row").first().getByRole("button").textContent())?.trim() ?? "";
  await page.getByRole("tab", { name: "Dashboard" }).click();
  await page.getByRole("button", { name: "Advance bank day" }).click();
  await expect(page.getByRole("button", { name: "Advance bank day" })).toBeHidden();
  await page.getByRole("tab", { name: "Break queue" }).click();
  await page.getByRole("combobox", { name: "Status" }).selectOption("AUTO_CLEARED");
  const cleared = page.getByTestId("break-row").filter({ hasText: inTransitId });
  await expect(cleared).toHaveCount(1);
  await expect(cleared.getByText("Auto-cleared")).toBeVisible();

  // 6. Sign the report off: the checker cannot prepare and review, so admin prepares and the checker reviews.
  await signOut(page);
  await signIn(page, ADMIN);
  await page.getByRole("tab", { name: "Report" }).click();
  await page.getByRole("button", { name: "Prepare" }).click();
  await expect(page.getByText(/You prepared this report/)).toBeVisible();
  await signOut(page);
  await signIn(page, CHECKER);
  await page.getByRole("button", { name: "Review and lock" }).click();
  await expect(page.getByText("Locked", { exact: true })).toBeVisible();
  await expect(page.getByTestId("report-sha256")).toHaveText(/^[0-9a-f]{64}$/);
});
