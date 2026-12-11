import { test, expect } from "../../support/page-guard.js";
import { ChainTabsPage } from "../../pages/ChainTabsPage.js";
import { TableView } from "../../pages/TableView.js";
import { ENGINE_CASE_TIMEOUT, MASKING_MARKER, SEED_LOGGING } from "../../support/corpus.js";
import { createStepsChain, markStep } from "../../support/deployable.js";
import { deployAndRecord, withBuilt } from "../../support/cleanup.js";
import { callChain, elementNames, HTTP_TRIGGER_STEPS, trace } from "../../support/sessions.js";
import { callToken } from "../../support/run.js";

const MASKED_FIELD = "uiSecret";

/** A value nothing else sends, so finding it in a trace is unambiguous. */
const SECRET = "5500000000000004";

test.describe("logging settings", () => {
  test("an applied masked field takes effect on a running chain", async ({ page, request, catalog, env, sessions, folder, run }) => {
    test.setTimeout(ENGINE_CASE_TIMEOUT);
    await withBuilt(catalog, async (built) => {
      const chain = await createStepsChain(
        catalog,
        run,
        {
          // A call token in the route keeps repeats of the case apart.
          what: callToken("ui-masking"),
          parentId: folder.id,
          steps: [markStep("masking")],
          logging: SEED_LOGGING,
        },
        built.chains,
      );
      const tabs = new ChainTabsPage(page);
      const table = new TableView(page);

      await deployAndRecord(catalog, env, sessions, chain);
      await tabs.goto(chain.id, "logging-settings");
      await expect(page.getByRole("checkbox", { name: "Override default properties" })).toBeChecked();
      await expect(page.getByText("No masked fields")).toBeVisible();
      await page.getByTestId("masking-create").click();
      // The new field has no name yet, so its inline editor's button is the row's only button.
      await expect(table.rows).toHaveCount(1);
      await table.rows.getByRole("button").click();
      const field = table.rows.getByRole("textbox");
      await expect(field).toBeFocused();
      await field.fill(MASKED_FIELD);
      await field.press("Enter");

      await expect(table.rows.getByRole("button", { name: MASKED_FIELD, exact: true })).toBeVisible();
      const saved = page.waitForResponse((response) => response.request().method() === "PUT" && response.url().endsWith("/runtime-configuration"));
      await tabs.apply.click();
      expect((await saved).ok()).toBe(true);
      await expect.poll(async () => (await catalog.getRuntimeConfiguration(chain.id)).custom?.maskedFields).toEqual([{ name: MASKED_FIELD }]);

      await expect(async () => {
        const call = await callChain(request, env.chainUrl(chain.contextPath), { data: { [MASKED_FIELD]: SECRET, note: "visible" } });
        expect(call.response.status()).toBe(200);
        const session = await sessions.byExternalId(call.token, { elements: HTTP_TRIGGER_STEPS.length + 1 });
        expect(elementNames(session)).toEqual([...HTTP_TRIGGER_STEPS, "Mark"]);
        const recorded = trace(session).flatMap((step) => [step.bodyBefore ?? "", step.bodyAfter ?? ""]);
        expect(recorded.filter((body) => body.includes(SECRET)), `"${MASKED_FIELD}" reached the session in the clear`).toEqual([]);
        expect(recorded.some((body) => body.includes(MASKING_MARKER))).toBe(true);
        expect(recorded.some((body) => body.includes("visible"))).toBe(true);
      }).toPass({ timeout: 30_000 });
    });
  });
});
