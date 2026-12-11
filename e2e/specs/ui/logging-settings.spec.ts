import { test, expect } from "../../support/page-guard.js";
import { ChainTabsPage } from "../../pages/ChainTabsPage.js";
import { pickOption } from "../../support/pick-option.js";
import type { Catalog, ChainRuntimeConfiguration } from "../../support/catalog.js";
import { tokenized } from "../../support/run.js";
import { leftBehind } from "../../support/teardown.js";

/** The custom layer once the cache shows it, or `undefined` once it shows none. */
async function settledCustom(catalog: Catalog, chainId: string, present: boolean): Promise<ChainRuntimeConfiguration | undefined> {
  let custom: ChainRuntimeConfiguration | undefined;
  await expect
    .poll(async () => (custom = (await catalog.getRuntimeConfiguration(chainId)).custom) !== undefined, {
      message: `waiting for the custom logging layer of ${chainId} to be ${present ? "written" : "gone"}`,
    })
    .toBe(present);
  return custom;
}

/** `logPayload` is a set on the server, so its order changes between catalog boots. */
function sorted(properties: ChainRuntimeConfiguration | undefined): ChainRuntimeConfiguration | undefined {
  return properties?.logPayload ? { ...properties, logPayload: [...properties.logPayload].sort() } : properties;
}

/** Picks `option` in the select labelled `label`. */
async function choose(tabs: ChainTabsPage, label: string, option: string): Promise<void> {
  await tabs.field("combobox", label).click();
  await pickOption(tabs.page, option);
}

/** Clicks Apply and returns once the page has the answer, so the next change starts from the saved form. */
async function apply(tabs: ChainTabsPage): Promise<void> {
  const answered = tabs.page.waitForResponse(
    (response) => response.request().method() === "PUT" && response.url().endsWith("/runtime-configuration"),
  );
  await tabs.apply.click();
  expect((await answered).ok()).toBe(true);
}

test.describe("logging settings", () => {
  test("an override is saved, and unchecking it drops the override", async ({ page, catalog, folder, run }) => {
    const chain = await catalog.createChain(tokenized(run, "ui-logging"), folder.id);
    const tabs = new ChainTabsPage(page);
    const override = page.getByRole("checkbox", { name: "Override default properties" });
    const sessionLevel = tabs.field("combobox", "Session level");

    try {
      const initial = await catalog.getRuntimeConfiguration(chain.id);
      expect(initial.custom, "a new chain has no custom logging layer").toBeUndefined();
      const defaultSource = initial.consulDefault ? "Default (Consul)" : "Default (Fallback)";
      const defaults = initial.consulDefault ?? initial.fallbackDefault;

      await tabs.goto(chain.id, "logging-settings");
      await expect(page.getByText(defaultSource, { exact: true })).toBeVisible();
      await expect(override).not.toBeChecked();
      await expect(sessionLevel).toBeDisabled();

      await override.check();
      await expect(sessionLevel).toBeEnabled();
      await choose(tabs, "Session level", "Debug");
      await choose(tabs, "Log level", "Warning");
      await apply(tabs);

      // The fields the case did not touch keep the defaults the form was filled with.
      expect(sorted(await settledCustom(catalog, chain.id, true))).toEqual(
        sorted({ ...defaults, sessionsLoggingLevel: "DEBUG", logLoggingLevel: "WARN" }),
      );
      await expect(page.getByText("Custom", { exact: true })).toBeVisible();

      await override.uncheck();
      await expect(sessionLevel).toBeDisabled();
      await apply(tabs);

      expect(await settledCustom(catalog, chain.id, false)).toBeUndefined();
      await expect(page.getByText(defaultSource, { exact: true })).toBeVisible();
      await expect(page.getByText("Custom", { exact: true })).toBeHidden();
    } finally {
      await catalog.saveRuntimeConfiguration(chain.id, {}).catch(leftBehind(`the logging properties of ${chain.name}`));
    }
  });
});
