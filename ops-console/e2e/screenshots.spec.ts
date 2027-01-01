import { expect, test, type Page } from "@playwright/test";
import { signIn } from "./support";

/**
 * README screenshots of the Reconciliation page. Skipped unless E2E_RECON_SCREENSHOTS is set, so CI never runs it:
 *   E2E_RECON_SCREENSHOTS=1 scripts/e2e-docker.sh --project=desktop e2e/screenshots.spec.ts
 * The PNGs land in test-results/recon-media/ (inside the container's mounted folder); copy them to docs/media/.
 */
const OUT = process.env.E2E_RECON_SCREENSHOTS_DIR ?? "test-results/recon-media";

test.skip(
  !process.env.E2E_RECON_SCREENSHOTS,
  "set E2E_RECON_SCREENSHOTS=1 to capture the README screenshots",
);
test.use({ colorScheme: "light", viewport: { width: 1280, height: 860 } });

async function shot(page: Page, name: string): Promise<void> {
  await page.screenshot({ path: `${OUT}/recon-${name}.png`, animations: "disabled", caret: "hide" });
}

test("capture the reconciliation screens", async ({ page }) => {
  test.setTimeout(120_000);
  await page.goto("/recon");
  await page.getByRole("combobox", { name: "Scenario" }).selectOption("bad-day");
  await page.getByRole("radio", { name: "BAI2" }).check();
  await page.getByRole("button", { name: "Run", exact: true }).click();
  await expect(page.getByTestId("kpi-invariants")).toHaveText("10/10 pass", { timeout: 30_000 });
  await signIn(page);
  await page.getByRole("region", { name: "Run figures" }).scrollIntoViewIfNeeded();
  await shot(page, "dashboard");

  await page.getByRole("tab", { name: "Break queue" }).click();
  await expect(page.getByTestId("break-row").first()).toBeVisible();
  await shot(page, "queue");

  await page.getByRole("combobox", { name: "Type" }).selectOption("FEE_MISMATCH");
  await expect(page.getByTestId("break-row")).toHaveCount(3);
  await page
    .getByTestId("break-row")
    .first()
    .getByRole("button", { name: /^Open break BRK-/ })
    .click();
  await expect(page.getByRole("dialog").getByTestId("evidence-diff").first()).toBeVisible();
  await shot(page, "drawer");
  await page.getByRole("button", { name: "Close break details" }).click();

  await page.getByRole("tab", { name: "Invariants" }).click();
  await expect(page.getByText("Debits equal credits")).toBeVisible();
  await shot(page, "invariants");

  await page.getByRole("tab", { name: "Report" }).click();
  await expect(page.getByRole("heading", { name: "9. Sign-off" })).toBeVisible();
  await shot(page, "report");
});
