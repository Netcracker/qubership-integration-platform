/**
 * Creating services, importing specifications and deleting versions through the UI.
 * Shown failing: send the raw version ID. The browser deletes 1.0.0 and leaves 1.0.0#blue in the table.
 *
 * The creation cases use the dialogs. The deletion case checks which version the browser deletes.
 * The service dialog prefills a name and, for an internal service, sends a second
 * request that creates an environment. The import dialog names the group after the chosen file,
 * and the API tab redraws the group from its own refresh.
 *
 * The environment switch sends a partial service update. A PUT without the description clears it.
 */
import path from "node:path";
import { test, expect } from "../../support/page-guard.js";
import { ServicesPage } from "../../pages/ServicesPage.js";
import { TableView } from "../../pages/TableView.js";
import { readSpecificationFixture, SPECIFICATION_FIXTURE_DIR } from "../../fixtures/templating.js";
import { tokenized } from "../../support/run.js";
import { triggerProperties } from "../../support/chain-builder.js";
import { leftBehind } from "../../support/teardown.js";

test.describe("services", () => {
  test("switching environments preserves the service description", async ({ page, catalog, run }) => {
    const service = await catalog.createSystem(tokenized(run, "ui-switch"), "EXTERNAL", "Retail orders");
    try {
      const dev = await catalog.createEnvironment(service.id, { name: "dev", address: "https://example.org/dev" });
      const prod = await catalog.createEnvironment(service.id, { name: "prod", address: "https://example.org/prod" });
      const services = new ServicesPage(page);
      await page.goto(`/services/systems/${service.id}/parameters`);
      await expect(page.getByRole("textbox", { name: "Description" })).toHaveValue("Retail orders");
      await page.getByRole("tab", { name: "Environments" }).click();
      for (const [target, description] of [[prod, "Retail orders"], [dev, "Updated orders"]] as const) {
        if (target === dev) {
          await page.getByRole("tab", { name: "Parameters" }).click();
          await page.getByRole("textbox", { name: "Description" }).fill(description);
          await page.getByRole("button", { name: "Save", exact: true }).click();
          await expect.poll(() => catalog.getSystem(service.id)).toMatchObject({ description, activeEnvironmentId: prod.id });
          await page.getByRole("tab", { name: "Environments" }).click();
        }
        const radio = services.row(target.name).getByRole("radio");
        await radio.click();
        await page.getByRole("dialog").getByRole("button", { name: "OK" }).click();
        await expect(radio).toBeChecked();
        expect(await catalog.getSystem(service.id)).toMatchObject({ activeEnvironmentId: target.id, description });
      }
    } finally {
      await catalog.deleteSystem(service.id).catch(leftBehind(`service ${service.name}`));
    }
  });

  test("an internal service made in the dialog gets an environment", async ({ page, catalog, run }) => {
    const services = new ServicesPage(page);
    const name = tokenized(run, "ui-service-create");
    const description = `created by ${run}`;

    await services.goto("internal");
    await services.createService.click();
    const nameField = services.createDialog.getByRole("textbox", { name: "Name" });
    await expect(nameField).toBeFocused();
    await expect(nameField).toHaveValue("New internal service");
    await nameField.fill(name);
    await services.createDialog.getByRole("textbox", { name: "Description" }).fill(description);
    const created = page.waitForResponse((response) => response.request().method() === "POST" && response.url().endsWith("/systems-catalog/systems"));
    await services.createDialog.getByRole("button", { name: "Create" }).click();
    const { id } = (await (await created).json()) as { id: string };

    try {
      await expect(page).toHaveURL(`/services/systems/${id}/parameters`);
      expect(await catalog.getSystem(id)).toMatchObject({ name, type: "INTERNAL", description });
      // `ServicesList.handleCreate` follows an internal or implemented service with an environment
      // of its own name at `/`; the catalog's create adds none.
      const environments = await catalog.listEnvironments(id);
      expect(environments.map((each) => ({ name: each.name, address: each.address }))).toEqual([{ name, address: "/" }]);
    } finally {
      await catalog.deleteSystem(id).catch(leftBehind(`service ${name}`));
    }
  });

  test("deleting an API version keeps the version before the hash", async ({ page, catalog, run }) => {
    const service = await catalog.createSystem(tokenized(run, "ui-delete-version"), "EXTERNAL");
    const services = new ServicesPage(page);
    try {
      const file = readSpecificationFixture("widgets.openapi.yaml");
      const group = await catalog.importSpecificationGroup(service.id, "Widgets", file);
      const first = await catalog.awaitSpecificationImport(group);
      const groupId = group.specificationGroupId!;
      const second = await catalog.awaitSpecificationImport(await catalog.importSpecification(groupId, {
        ...file, buffer: Buffer.from(file.buffer.toString().replace("version: 1.0.0", 'version: "1.0.0#blue"')),
      }));
      const original = first.specifications[0].id;
      const selected = second.specifications.find((model) => model.id !== original)!.id;
      expect(selected).toBe(`${original}#blue`);
      await catalog.deprecateModel(original);
      await catalog.deprecateModel(selected);

      await services.gotoSpecificationGroups(service.id);
      await services.open("Widgets");
      const modelRequests: string[] = [];
      page.on("request", (request) => {
        if (new URL(request.url()).pathname.endsWith("/systems-catalog/models")) modelRequests.push(request.url());
      });
      await services.open("1.0.0#blue");
      await expect(services.row("listWidgets")).toBeVisible();
      await expect(page).toHaveTitle("1.0.0#blue");
      expect(modelRequests.length).toBeLessThanOrEqual(1);
      await page.goBack();
      const row = services.row("1.0.0#blue");
      await row.getByTestId("services-row-actions").click();
      await page.getByRole("menuitem", { name: "Delete" }).click();
      await page.getByRole("dialog", { name: "Delete this API version?" }).getByRole("button", { name: "Delete" }).click();

      await expect(row).toHaveCount(0);
      await expect(services.row("1.0.0")).toBeVisible();
      await page.getByRole("button", { name: "To API Groups" }).click();
      await services.row("Widgets").getByTestId("services-row-actions").click();
      await page.getByRole("menuitem", { name: "Expand" }).click();
      await expect(services.row("1.0.0")).toBeVisible();
      await expect(row).toHaveCount(0);
      expect((await catalog.listModels(groupId)).map((model) => model.id)).toEqual([original]);
    } finally {
      await catalog.deleteSystem(service.id).catch(leftBehind(`service ${service.name}`));
    }
  });

  test("the trigger uses the new API version in the selected group", async ({ page, catalog, run }) => {
    const service = await catalog.createSystem(tokenized(run, "generated-api"), "IMPLEMENTED");
    const chain = await catalog.createChain(tokenized(run, "api-trigger"));
    try {
      await catalog.createEnvironment(service.id, { name: service.name, address: "/" });
      const trigger = await catalog.createElement(chain.id, "http-trigger");
      await catalog.patchElementProperties(chain.id, trigger.id, triggerProperties(chain.name, true));
      const file = readSpecificationFixture("widgets.openapi.yaml");
      const group = await catalog.importSpecificationGroup(service.id, "Widgets", {
        ...file, buffer: Buffer.from(file.buffer.toString().replace("version: 1.0.0", "version: 0.9.0")),
      });
      const first = await catalog.awaitSpecificationImport(group);
      const groupId = group.specificationGroupId!;
      const services = new ServicesPage(page);
      await services.gotoSpecificationGroups(service.id);
      await services.open("Widgets");
      await page.getByTestId("api-specs-add-specification").click();
      const dialog = page.getByRole("dialog", { name: "Add API Version" });
      await dialog.getByRole("tab", { name: "From Chain" }).click();
      await dialog.getByRole("checkbox", { name: chain.name }).check();
      await dialog.getByRole("button", { name: "Add", exact: true }).click();
      await expect(dialog).toBeHidden({ timeout: 15000 });
      const versions = await catalog.listModels(groupId);
      expect(versions).toHaveLength(2);
      const added = versions.find((version) => version.id !== first.specifications[0].id)!;
      expect((await catalog.getElement(chain.id, trigger.id)).properties).toMatchObject({
        integrationSpecificationGroupId: groupId,
        integrationSpecificationId: added.id,
        integrationOperationId: expect.any(String),
      });
    } finally {
      await catalog.deleteChain(chain.id).catch(leftBehind(`chain ${chain.name}`));
      await catalog.deleteSystem(service.id).catch(leftBehind(`service ${service.name}`));
    }
  });

  test("a specification imported from a file shows its operations", async ({ page, catalog, run }) => {
    const service = await catalog.createSystem(tokenized(run, "ui-spec-import"), "EXTERNAL");
    const services = new ServicesPage(page);
    const table = new TableView(page);
    try {
      await services.gotoSpecificationGroups(service.id);
      await services.addSpecificationGroup.click();
      await services.chooseSpecificationFile(path.join(SPECIFICATION_FIXTURE_DIR, "widgets.openapi.yaml"));
      // The group name comes from the file name when the field was left alone.
      await expect(services.importGroupDialog.getByRole("textbox", { name: "Name" })).toHaveValue("widgets.openapi");
      await services.importGroupDialog.getByRole("button", { name: "Add", exact: true }).click();
      // The dialog polls the import and closes once it is done, and the groups table reloads with no
      // page reload.
      await expect(services.importGroupDialog).toBeHidden();
      await expect(services.row("widgets.openapi")).toBeVisible();
      await expect(page).toHaveTitle(service.name);

      await services.open("widgets.openapi");
      await expect(page).toHaveURL(new RegExp(`/services/systems/${service.id}/specificationGroups/[^/]+/specifications$`));
      await expect(page).toHaveTitle("widgets.openapi");
      await services.open("1.0.0");
      await expect(page).toHaveURL(/\/specifications\/[^/]+\/operations$/);

      // Name, method badge and path of each row, as the operations table draws them.
      const operations = async () => {
        const found: string[] = [];
        for (const row of await table.rows.all()) {
          const [operation, method, url] = (await row.getByRole("cell").allInnerTexts()).map((each) => each.trim());
          found.push(`${method} ${url} ${operation}`);
        }
        return found.sort();
      };
      await expect
        .poll(operations)
        .toEqual(["GET /widgets listWidgets", "GET /widgets/{id} getWidget", "POST /widgets createWidget"]);
    } finally {
      await catalog.deleteSystem(service.id).catch(leftBehind(`service ${service.name}`));
    }
  });
});
