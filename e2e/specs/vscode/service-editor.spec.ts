/**
 * The service editor in VS Code: the Parameters, API Groups, and Environments tabs of a
 * service file, and what each edit writes to the service's files.
 *
 * The tables are read again from the extension after every edit, so a row that changes shows the
 * file the extension wrote. A case reads a file as text where the file holds more than a row shows.
 * The Payments workspace files come from the export checked by specs/api/extension-output.spec.ts.
 *
 * Three types stay uncovered, since no screen of the extension sends them: `createService` comes
 * from the services list, which is not among the extension's routes, and the editor moves between
 * its tables with its own router rather than through `navigateToSpecifications` or
 * `navigateToOperations`.
 *
 * Shown failing, each by an edit in `vscode-extension/src/web/response/` run alone:
 * - `getOperationInfo` answering `{}`: the details dialog showed no specification;
 * - `updateService` skipping its write: the file read timed out on the old name;
 * - `createEnvironment` skipping its write: the edit after it failed with `EnvironmentId not
 *   found`, which the guard caught too;
 * - `updateEnvironment` skipping its write: the file kept the added address;
 * - `deleteEnvironment` skipping its write: the file read timed out on two environments;
 * - `getSpecApiFiles` answering `[]`: the dialog offered no contract to pick;
 * - `readSpecificationFileContent` answering `""`: the import failed on an unknown format, and the
 *   guard caught the extension host's error;
 * - `importSpecificationGroup` and `importSpecification` each throwing, and
 *   `getImportSpecificationResult` never reporting done: the import dialog stayed open;
 * - the import writing no specification file (`SpecificationImportService`): the group showed no
 *   `1.0.0` row, since the tables read the files the extension wrote;
 * - `updateApiSpecificationGroup` and `updateSpecificationModel` each skipping its write: the row
 *   never showed the label;
 * - `deprecateModel` skipping its write: the status stayed `In use`, in both cases that deprecate;
 * - Deleting a version or group while the saved checkout chain uses it removed the row.
 *
 * Shown failing: return a flat service list from `CipExplorerProvider.getServices`. The CIP Explorer has no External folder.
 * Shown failing: change the service glob in `ApiOwnershipDiagnostics.initialize`. Problems omits the saved orphan when the workspace opens.
 * Shown failing: skipping diagnostic deletion in `ApiOwnershipDiagnostics.refresh` left the
 * orphan diagnostic in Problems after the group link was restored.
 * Shown failing: returning empty response schemas for typed APIs in `getOperationInfo` left the
 * Response schemas tab without the exported operation's `id` property.
 * Shown failing: opening the historical caller by ID on `6215c8649` left the service tab active.
 * Restoring the caller lookup from `8af69b08` left the service tab active after a folder rename.
 */
import type { Locator } from "@playwright/test";
import { load } from "js-yaml";
import { zipOf } from "../../support/zip.js";
import { test, expect, extensionHostErrors, withAnyStack } from "../../support/vscode-guard.js";
import { ChainGraphPage } from "../../pages/ChainGraphPage.js";
import { TableView } from "../../pages/TableView.js";
import type { VsCodePage } from "../../pages/VsCodePage.js";
import { waitForDialogReady } from "../../support/dialog-ready.js";
import { addTag } from "../../support/pick-option.js";
import {
  chainFile,
  EXPORTED_API_CHAIN_ID,
  EXPORTED_API_SERVICE_CALL,
  EXPORTED_API_SERVICE_ID,
  fixture,
  fixturePath,
  parseService,
  serviceFile,
  specificationFile,
  specificationGroupFile,
  SERVICE_CALL,
  SERVICES_CHAIN_ID,
  type ServiceFile,
} from "../../support/vscode-workspace.js";

/** The mocha workspace's internal service: one group, `orders`, with one specification, `1.0.0`. */
const INTERNAL_ID = "3b2e9742-139c-4750-bb76-adaf1cc9e3f0";
const INTERNAL = serviceFile(INTERNAL_ID);
const GROUP_FILE = specificationGroupFile(INTERNAL_ID, "orders");
const SPEC_FILE = specificationFile(INTERNAL_ID, "orders", "1.0.0");

/** An external service with one environment and no specification. Only an external service offers Add Environment. */
const EXTERNAL = serviceFile("e2e2000a-0000-4000-8000-000000000001");

/** The second version of the API contract's document: 2.0.0, with `listWidgets` only. */
const WIDGETS_V2 = fixturePath("apis/widgets-v2.openapi.yaml");

interface SpecificationFile {
  content: { labels?: string[]; deprecated?: boolean };
}

/** Opens `relativePath` as text and returns its parsed YAML once `until` holds for it. */
async function readYaml<T>(vscode: VsCodePage, relativePath: string, until: (parsed: T) => boolean): Promise<T> {
  await vscode.openFile(relativePath);
  return load(await vscode.readText((text) => until(load(text) as T))) as T;
}

test.describe("service editor", () => {
  test("CIP Explorer groups services by type", async ({ vscode }) => {
    await vscode.open();
    await vscode.page.getByRole("button", { name: /^Explorer Section:/, expanded: true }).click();
    await vscode.page.getByRole("button", { name: "CIP Section", expanded: false }).click();
    const explorer = vscode.page.getByRole("tree", { name: "CIP" });
    const services = explorer.getByRole("treeitem", { name: /^Services(?:,|$)/ });
    const setExpanded = async (item: Locator, expanded: boolean) => {
      await item.click();
      if (await item.getAttribute("aria-expanded") !== String(expanded)) {
        await item.press(expanded ? "ArrowRight" : "ArrowLeft");
      }
      await expect(item).toHaveAttribute("aria-expanded", String(expanded));
    };
    await setExpanded(services, true);

    const examples = {
      External: "vsc-fixture-external",
      Internal: "e2e-service-roundtrip-internal",
      Implemented: "vsc-fixture-implemented",
      Context: "vsc-fixture-context",
      MCP: "vsc-fixture-mcp",
    };
    for (const [type, name] of Object.entries(examples)) {
      await test.step(`Find ${name} under ${type}`, async () => {
        const folder = explorer.getByRole("treeitem", { name: type, exact: true });
        const service = explorer.getByRole("treeitem", { level: 3 }).filter({ hasText: name });
        await expect(service).toBeHidden();
        await setExpanded(folder, true);
        await expect(service).toBeVisible();
        await setExpanded(folder, false);
        await expect(service).toBeHidden();
      });
    }
  });

  test("the API tab opens a group down to an operation's details", async ({ vscode, messages }) => {
    await vscode.open();
    await vscode.openFile(INTERNAL);
    const { webview } = vscode;
    const table = new TableView(webview);
    await expect(webview.getByRole("textbox", { name: "* Name" })).toHaveValue("e2e-service-roundtrip-internal");

    await webview.getByRole("tab", { name: "API Groups" }).click();
    await table.row("orders").getByText("orders", { exact: true }).click();
    await table.row("1.0.0").getByText("1.0.0", { exact: true }).click();
    const operation = table.row("createOrder");
    await expect(operation).toHaveText(/createOrder\s*POST\s*\/orders/);

    await operation.getByText("createOrder", { exact: true }).click();
    const details = webview.getByRole("dialog", { name: "Operation info" });
    await expect(details.getByRole("tabpanel", { name: "Operation definition" })).toContainText('"operationId": "createOrder"');
    await details.getByRole("tab", { name: "Request schema" }).click();
    await expect(details.getByRole("tabpanel", { name: "Request schema" })).toContainText('"quantity"');
    expect(messages.answered()).toEqual(expect.arrayContaining(["getService", "getApiSpecifications", "getOperationInfo"]));
    expect(messages.answered()).not.toContain("getSpecificationModel");
  });

  test("saved parameters are written to the service file", async ({ vscode, messages }) => {
    await vscode.open();
    await vscode.openFile(INTERNAL);
    const { webview } = vscode;

    await webview.getByRole("textbox", { name: "* Name" }).fill("vsc-renamed-service");
    await webview.getByRole("textbox", { name: "Description" }).fill("set in VS Code");
    const labels = webview.getByRole("combobox", { name: "Labels" });
    await addTag(webview, labels, "e2e-label");
    // The tag list stays open over the Save button.
    await labels.press("Escape");
    const save = webview.getByRole("button", { name: "Save" });
    await save.click();
    await expect(save).toBeDisabled();

    const service = parseService(await vscode.readAsText((text) => parseService(text).name === "vsc-renamed-service"));
    expect({ name: service.name, description: service.content.description, labels: service.content.labels }).toEqual({
      name: "vsc-renamed-service",
      description: "set in VS Code",
      labels: ["e2e-label"],
    });
    expect(messages.answered()).toContain("updateService");
  });

  test("an environment is added and edited, and another is deleted", async ({ vscode, messages }) => {
    await vscode.open();
    await vscode.openFile(EXTERNAL);
    const { webview } = vscode;
    const table = new TableView(webview);
    await webview.getByRole("tab", { name: "Environments" }).click();

    await webview.getByRole("button", { name: "Add Environment" }).click();
    const added = webview.getByRole("dialog", { name: "Add Environment" });
    await added.getByRole("textbox", { name: "Name" }).fill("e2e-added");
    await added.getByRole("textbox", { name: "* Address" }).fill("http://e2e-added.invalid");
    await added.getByRole("button", { name: "Save" }).click();
    await expect(added).toBeHidden();
    await expect(table.row("e2e-added")).toContainText("http://e2e-added.invalid");

    await table.row("e2e-added").getByRole("button", { name: "e2e-added" }).click();
    const edited = webview.getByRole("dialog", { name: "Edit Environment" });
    await edited.getByRole("textbox", { name: "* Address" }).fill("http://e2e-edited.invalid");
    await edited.getByRole("button", { name: "Save" }).click();
    await expect(edited).toBeHidden();
    await expect(table.row("e2e-added")).toContainText("http://e2e-edited.invalid");

    await table.row("primary").getByTestId("environments-delete").click();
    const confirm = webview.getByRole("dialog", { name: "Are you sure you want to delete this Environment?" });
    await waitForDialogReady(confirm);
    await confirm.getByRole("button", { name: "OK" }).click();
    await expect(table.row("primary")).toHaveCount(0);

    const environments = (each: ServiceFile) => (each.content.environments ?? []).map(({ name, address }) => ({ name, address }));
    const service = parseService(await vscode.readAsText((text) => environments(parseService(text)).length === 1));
    expect(environments(service)).toEqual([{ name: "e2e-added", address: "http://e2e-edited.invalid" }]);
    // The deleted environment was the active one.
    expect(service.content.activeEnvironmentId).toBe("");
    expect(messages.answered()).toEqual(expect.arrayContaining(["createEnvironment", "updateEnvironment", "deleteEnvironment"]));
  });

  test("a group imported from an API contract, then a second version", async ({ vscode, messages }) => {
    await vscode.open();
    await vscode.openFile(EXTERNAL);
    const { webview } = vscode;
    const table = new TableView(webview);
    await webview.getByRole("tab", { name: "API Groups" }).click();

    await webview.getByTestId("api-specs-add-group").click();
    const groupImport = webview.getByRole("dialog", { name: "Add API Group" });
    // The contract list filters by the start of a name, and Enter picks the one option left.
    const contract = groupImport.getByRole("combobox");
    await contract.fill("vsc-fixture-widgets");
    await contract.press("Enter");
    await expect(groupImport.getByRole("textbox", { name: "Enter group name" })).toHaveValue("vsc-fixture-widgets-api");
    await groupImport.getByRole("button", { name: "Add", exact: true }).click();
    await expect(groupImport).toBeHidden();

    await table.row("vsc-fixture-widgets-api").getByText("vsc-fixture-widgets-api", { exact: true }).click();
    await table.row("1.0.0").getByText("1.0.0", { exact: true }).click();
    await expect(table.rows).toHaveCount(3);
    for (const operation of ["listWidgets", "createWidget", "getWidget"]) await expect(table.row(operation)).toBeVisible();

    await webview.getByRole("button", { name: "To API Versions" }).click();
    await webview.getByTestId("api-specs-add-specification").click();
    const fileImport = webview.getByRole("dialog", { name: "Add API Version" });
    await fileImport.locator("input[type=file]").setInputFiles(WIDGETS_V2);
    await fileImport.getByRole("button", { name: "Add", exact: true }).click();
    await expect(fileImport).toBeHidden();

    await table.row("2.0.0").getByText("2.0.0", { exact: true }).click();
    await expect(table.rows).toHaveCount(1);
    await expect(table.row("listWidgets")).toBeVisible();
    expect(messages.answered()).toEqual(
      expect.arrayContaining(["getSpecApiFiles", "readSpecificationFileContent", "importSpecificationGroup", "importSpecification", "getImportSpecificationResult"]),
    );
  });

  test("a mixed-format import can be corrected in the same dialog", async ({ vscode, expectConsoleError }) => {
    const group = "widgets-openapi-32";
    const openapi = {
      name: "widgets-32.openapi.yaml",
      mimeType: "text/yaml",
      buffer: Buffer.from(fixture("apis/widgets-v2.openapi.yaml").replace("openapi: 3.0.3", "openapi: 3.2.0")),
    };
    const graphql = {
      name: "status.graphql",
      mimeType: "text/plain",
      buffer: Buffer.from(fixture("services/fae20000-0000-4000-8000-000000000000/resources/source-status/status.graphql")),
    };
    const reason = 'Files "widgets-32.openapi.yaml" and "status.graphql" use different API formats. Import each format separately.';
    for (const error of extensionHostErrors("[SpecificationImportService] Specification import failed:", `Error: ${reason}`)) {
      expectConsoleError(withAnyStack(error));
    }

    await vscode.open();
    await vscode.openFile(EXTERNAL);
    const { webview } = vscode;
    const table = new TableView(webview);
    await webview.getByRole("tab", { name: "API Groups" }).click();
    await webview.getByTestId("api-specs-add-group").click();
    const dialog = webview.getByRole("dialog", { name: "Add API Group" });
    await dialog.getByRole("tab", { name: "From File" }).click();
    const input = dialog.locator("input[type=file]");
    await input.setInputFiles([openapi, graphql]);
    const name = dialog.getByRole("textbox", { name: "Enter group name" });
    await name.fill(group);
    const add = dialog.getByRole("button", { name: "Add", exact: true });
    await add.click();
    await expect(webview.getByText(reason, { exact: true })).toBeVisible();
    await expect(webview.getByText("Request failed", { exact: true })).toHaveCount(1);
    await expect(name).toHaveValue(group);
    await expect(table.row(group)).toHaveCount(0);

    await input.setInputFiles({
      name: "widgets.zip",
      mimeType: "application/zip",
      buffer: await zipOf([[openapi.name, openapi.buffer.toString()]]),
    });
    await add.click();
    await expect(dialog).toBeHidden();
    await expect(webview.getByText("Import completed with warnings", { exact: true })).toBeVisible();
    await expect(webview.getByText("OpenAPI 3.2.0 imported with the 3.1 parser. 3.2-only features may be dropped.", { exact: true })).toBeVisible();
    await table.row(group).getByText(group, { exact: true }).click();
    await table.row("2.0.0").getByText("2.0.0", { exact: true }).click();
    await expect(table.row("listWidgets")).toBeVisible();
  });

  test("an OpenAPI ZIP resolves same-named schemas by path", async ({ vscode }) => {
    const version = "3.0.0";
    const operation = "createOrderFromZip";
    const api = `openapi: 3.0.3
info:
  title: Order API
  version: ${version}
paths:
  /orders:
    post:
      operationId: ${operation}
      requestBody:
        content:
          application/json:
            schema:
              type: object
              properties:
                quantity:
                  $ref: ./quantity/value.yaml
                status:
                  $ref: ./status/value.yaml
      responses:
        "201":
          description: Order created
`;

    await vscode.open();
    await vscode.openFile(INTERNAL);
    const { webview } = vscode;
    const table = new TableView(webview);
    await webview.getByRole("tab", { name: "API Groups" }).click();
    await table.row("orders").getByText("orders", { exact: true }).click();
    await webview.getByTestId("api-specs-add-specification").click();

    const dialog = webview.getByRole("dialog", { name: "Add API Version" });
    await expect(dialog.getByRole("button", { name: "Choose folder" })).toHaveCount(0);
    await dialog.locator("input[type=file]").setInputFiles({
      name: "orders.zip",
      mimeType: "application/zip",
      buffer: await zipOf([
        ["orders.openapi.yaml", api],
        ["quantity/value.yaml", "type: integer"],
        ["status/value.yaml", "type: string"],
      ]),
    });
    await dialog.getByRole("button", { name: "Add", exact: true }).click();
    await expect(dialog).toBeHidden();
    await table.row(version).getByText(version, { exact: true }).click();
    await table.row(operation).getByText(operation, { exact: true }).click();
    const details = webview.getByRole("dialog", { name: /Operation info/ });
    const definition = details.getByRole("tabpanel", { name: "Operation definition" }).locator("pre");
    await expect(definition).toContainText('"requestBody"');
    const body = JSON.parse(await definition.innerText()).requestBody.content["application/json"];
    expect(body.schema.properties).toEqual({
      quantity: { $ref: "#/components/schemas/value" },
      status: { $ref: "#/components/schemas/value_1" },
    });
    await details.getByRole("tab", { name: "Request schema" }).click();
    const rendered = details.getByRole("tabpanel", { name: "Request schema" }).locator("pre");
    await expect(rendered).toContainText('"quantity"');

    const schema = JSON.parse((await rendered.innerText()).trim())["application/json"];
    const typeOf = (property: string) => {
      const field = schema.properties[property];
      return field.$ref ? schema.definitions[field.$ref.split("/").at(-1)].type : field.type;
    };
    expect({ quantity: typeOf("quantity"), status: typeOf("status") }).toEqual({
      quantity: "integer",
      status: "string",
    });
  });

  test("auto saves legacy groups and versions together", async ({ vscode }) => {
    await vscode.open();
    await vscode.openFile(INTERNAL);
    const { webview } = vscode;
    const table = new TableView(webview);
    await webview.getByRole("tab", { name: "API Groups" }).click();
    await webview.getByTestId("api-specs-add-group").click();
    const group = webview.getByRole("dialog", { name: "Add API Group" });
    await group.getByRole("tab", { name: "From File" }).click();
    await group.locator("input[type=file]").setInputFiles(WIDGETS_V2);
    await group.getByRole("textbox", { name: "Enter group name" }).fill("widgets");
    await group.getByRole("button", { name: "Add", exact: true }).click();
    await expect(group).toBeHidden();
    await table.row("orders").getByText("orders", { exact: true }).click();
    await webview.getByTestId("api-specs-add-specification").click();
    const version = webview.getByRole("dialog", { name: "Add API Version" });
    await version.locator("input[type=file]").setInputFiles(WIDGETS_V2);
    await version.getByRole("button", { name: "Add", exact: true }).click();
    await expect(version).toBeHidden();
    await expect(table.row("2.0.0")).toBeVisible();
    await vscode.openFile(GROUP_FILE);
    expect(await vscode.readText()).toBe(fixture(GROUP_FILE));
    await vscode.openFile(specificationGroupFile(INTERNAL_ID, "widgets"));
    expect(load(await vscode.readText())).toMatchObject({ content: { parentId: INTERNAL_ID } });
    for (const name of ["widgets", "orders"]) {
      await vscode.openFile(specificationFile(INTERNAL_ID, name, "2.0.0"));
      expect(load(await vscode.readText())).toMatchObject({
        content: {
          parentId: `${INTERNAL_ID}-${name}`,
          operations: [{ name: "listWidgets", responseSchemas: expect.any(Object) }],
          specificationSources: [{ mainSource: true }],
        },
      });
    }
  });

  test("a legacy group keeps the chain selection after API import", async ({ vscode }) => {
    const previousSource = `services/${INTERNAL_ID}/resources/source-${INTERNAL_ID}-orders-1.0.0/orders.openapi.yaml`;
    const nextSource = fixture(previousSource)
      .replace("version: 1.0.0", 'version: "1.1"')
      .replaceAll("quantity", "itemCount");
    await vscode.open();
    await vscode.runCommand("Preferences: Open Workspace Settings (JSON)");
    await vscode.lines(vscode.textEditor).click();
    await vscode.page.keyboard.press("Control+A");
    await vscode.page.evaluate(() => navigator.clipboard.writeText('{"cipExtension.apiFormat":"api"}'));
    await vscode.page.keyboard.press("Control+V");
    await vscode.page.keyboard.press("Control+S");
    await vscode.page.getByRole("button", { name: "Close Modal Editor" }).click();
    await expect(vscode.page.getByRole("dialog")).toBeHidden();
    await vscode.openFile(INTERNAL);
    const { webview } = vscode;
    const table = new TableView(webview);

    await test.step("Import the new version and inspect its operation", async () => {
      await webview.getByRole("tab", { name: "API Groups" }).click();
      await table.row("orders").getByText("orders", { exact: true }).click();
      await webview.getByTestId("api-specs-add-specification").click();
      const dialog = webview.getByRole("dialog", { name: "Add API Version" });
      await dialog.locator("input[type=file]").setInputFiles({
        name: "orders-1.1.openapi.yaml",
        mimeType: "application/yaml",
        buffer: Buffer.from(nextSource),
      });
      await dialog.getByRole("button", { name: "Add", exact: true }).click();
      await expect(dialog).toBeHidden();
      await expect(table.row("1.0.0")).toBeVisible();
      await table.row("1.1").getByText("1.1", { exact: true }).click();
      await table.row("createOrder").getByText("createOrder", { exact: true }).click();
      const details = webview.getByRole("dialog", { name: "Operation info" });
      await details.getByRole("tab", { name: "Request schema" }).click();
      await expect(details.getByRole("tabpanel", { name: "Request schema" })).toContainText('"itemCount"');
      await details.getByRole("button", { name: "Close" }).click();
      await expect(details).toBeHidden();
    });

    const apiId = `${INTERNAL_ID}-orders-1.1`;
    await test.step("Verify the original group and specification files", async () => {
      const oldGroup = load(fixture(GROUP_FILE)) as { $schema: string; name: string; content: { apis?: string[] } };
      const group = await readYaml<typeof oldGroup>(vscode, GROUP_FILE, (each) => each.content.apis?.includes(apiId) ?? false);
      expect(group).toEqual({ ...oldGroup, content: { ...oldGroup.content, apis: [apiId] } });
      await vscode.openFile(SPEC_FILE);
      expect(await vscode.readText()).toBe(fixture(SPEC_FILE));
    });

    await test.step("Read the original selection from the chain", async () => {
      const chain = chainFile(SERVICES_CHAIN_ID);
      await vscode.openFile(chain);
      const call = await new ChainGraphPage(vscode.webview).openElement(SERVICE_CALL);
      await expect(call.getByText("1.0.0", { exact: true })).toBeVisible();
      await expect(call.getByText("createOrder", { exact: true })).toBeVisible();
      expect(await vscode.readAsText()).toBe(fixture(chain));
    });

    await test.step("Remove and restore the link in Problems", async () => {
      await vscode.openFile(GROUP_FILE);
      const savedGroup = await vscode.readText();
      const replaceGroup = async (text: string) => {
        await vscode.lines(vscode.textEditor).click();
        await vscode.page.keyboard.press("Control+A");
        await vscode.page.evaluate((contents) => navigator.clipboard.writeText(contents), text);
        await vscode.page.keyboard.press("Control+V");
        await vscode.page.keyboard.press("Control+S");
      };
      await replaceGroup(fixture(GROUP_FILE));
      await vscode.page.keyboard.press("Control+Shift+M");
      const orphan = vscode.page.getByText(`API ${apiId} does not belong to a group.`, { exact: true });
      await expect(orphan).toBeVisible();
      await replaceGroup(savedGroup);
      await expect(orphan).toHaveCount(0);
      expect(await vscode.listsFile(`services/${INTERNAL_ID}/${apiId}.api.cip.yaml`)).toBe(true);
    });
  });

  test("Problems reports a saved orphan when the workspace opens", async ({ vscode }) => {
    await vscode.open();
    await vscode.openFile(serviceFile("fae20000-0000-4000-8000-000000000000"));
    await vscode.webview.getByRole("tab", { name: "API Groups" }).click();
    await vscode.page.keyboard.press("Control+Shift+M");
    await expect(vscode.page.getByText("API status-orphan does not belong to a group.", { exact: true })).toBeVisible();
  });

  test("a catalog export opens both APIs and the bound chain", async ({ vscode }) => {
    const service = serviceFile(EXPORTED_API_SERVICE_ID);
    const chain = chainFile(EXPORTED_API_CHAIN_ID);
    await vscode.open();

    await test.step("Open both exported APIs and read their response schemas", async () => {
      await vscode.openFile(service);
      const view = vscode.webview;
      const table = new TableView(view);
      await view.getByRole("tab", { name: "API Groups" }).click();
      await table.row("Payments").getByText("Payments", { exact: true }).click();
      for (const [name, field] of [["Payments v1", "id"], ["1.1", "customerCode"]]) {
        const model = table.row(name).getByText(name, { exact: true });
        await model.click();
        const operation = table.row("get-customer").getByText("get-customer", { exact: true });
        await operation.click();
        const details = view.getByRole("dialog", { name: "Operation info" });
        await details.getByRole("tab", { name: "Response schemas" }).click();
        const schemas = details.getByRole("tabpanel", { name: "Response schemas" });
        await expect(schemas).toContainText(`"${field}"`);
        await details.getByRole("button", { name: "Close" }).click();
        await expect(details).toBeHidden();
        await view.getByRole("button", { name: "To API Versions" }).click();
        await expect(operation).toBeHidden();
      }
    });

    await test.step("Open the exported chain and check its saved selection", async () => {
      await vscode.openFile(chain);
      const call = await new ChainGraphPage(vscode.webview).openElement(EXPORTED_API_SERVICE_CALL);
      await expect(call.getByText("Payments v1", { exact: true })).toBeVisible();
      await expect(call.getByText("get-customer", { exact: true })).toBeVisible();
      expect(await vscode.readAsText()).toBe(fixture(chain));
    });
  });

  test("an API version opens its historical caller from Used by", async ({ vscode, sentMessage }) => {
    await vscode.open();
    await vscode.openFile(serviceFile(EXPORTED_API_SERVICE_ID));
    const view = vscode.webview;
    const table = new TableView(view);

    await view.getByRole("tab", { name: "API Groups" }).click();
    await table.row("Payments").getByText("Payments", { exact: true }).click();
    await table.row("1.1").getByRole("button", { name: "1 chain", exact: true }).click();
    await view.getByRole("menuitem", { name: "Call the current Payments API", exact: true }).click();

    await expect(vscode.activeTab).toContainText("fae10000-0000-4000-8000-000000000011.chain.qip.yaml");
    await expect(new ChainGraphPage(vscode.webview).node("fae10000-0000-4000-8000-000000000012")).toContainText("Get customer");
    await sentMessage("openChainInNewTab");
  });

  test("Used by opens its caller after a folder rename", async ({ vscode, sentMessage }) => {
    await vscode.open();
    await vscode.openFile(serviceFile(EXPORTED_API_SERVICE_ID));
    const view = vscode.webview;
    const table = new TableView(view);
    await view.getByRole("tab", { name: "API Groups" }).click();
    await table.row("Payments").getByText("Payments", { exact: true }).click();
    const callerButton = table.row("1.1").getByRole("button", { name: "1 chain", exact: true });
    await expect(callerButton).toBeVisible();

    await vscode.runCommand("View: Show Explorer");
    const explorer = vscode.page.getByRole("tree", { name: "Files Explorer" });
    const chains = explorer.getByRole("treeitem", { name: "chains", exact: true });
    if (await chains.getAttribute("aria-expanded") !== "true") {
      await chains.click();
    }
    await expect(chains).toHaveAttribute("aria-expanded", "true");
    const caller = "fae10000-0000-4000-8000-000000000011";
    const folder = explorer.getByRole("treeitem", { name: caller, exact: true });
    await folder.click();
    await folder.press("F2");
    const rename = vscode.page.getByRole("textbox", { name: /type file name/i });
    await rename.fill("moved-payments-caller");
    await rename.press("Enter");
    await expect(vscode.page.getByRole("treeitem", { name: /^moved-payments-caller(?:,|$)/ })).toBeVisible();

    await callerButton.click();
    await view.getByRole("menuitem", { name: "Call the current Payments API", exact: true }).click();

    await expect(vscode.activeTab).toContainText(`${caller}.chain.qip.yaml`);
    await expect(new ChainGraphPage(vscode.webview).node("fae10000-0000-4000-8000-000000000012")).toContainText("Get customer");
    await sentMessage("openChainInNewTab");
  });

  test("group and specification labels and a deprecation are written", async ({ vscode, messages }) => {
    await vscode.open();
    await vscode.openFile(INTERNAL);
    const { webview } = vscode;
    const table = new TableView(webview);
    await webview.getByRole("tab", { name: "API Groups" }).click();

    await addLabel(vscode, await table.cell(table.row("orders"), "Labels"), "e2e-group");
    await table.row("orders").getByText("orders", { exact: true }).click();
    const spec = table.row("1.0.0");
    // The group table has Labels one column further left, so the cell is looked up only once the
    // specification table shows.
    await expect(spec).toBeVisible();
    await addLabel(vscode, await table.cell(spec, "Labels"), "e2e-spec");
    await expect(await table.cell(spec, "Status")).toHaveText("In use");
    await runRowAction(vscode, spec, "Deprecate", "Deprecate this API version?");
    await expect(await table.cell(spec, "Status")).toHaveText("Deprecated");

    const group = await readYaml<SpecificationFile>(vscode, GROUP_FILE, (each) => each.content.labels !== undefined);
    expect(group.content.labels).toEqual(["e2e-group"]);
    const model = await readYaml<SpecificationFile>(vscode, SPEC_FILE, (each) => each.content.deprecated === true);
    expect(model.content).toMatchObject({ labels: ["e2e-spec"], deprecated: true });
    expect(messages.answered()).toEqual(expect.arrayContaining(["updateApiSpecificationGroup", "updateSpecificationModel", "deprecateModel"]));
  });

  test("deletion preserves an API that a saved chain uses", async ({
    vscode, messages, allowConsoleError, expectConsoleError,
  }) => {
    const chain = chainFile(SERVICES_CHAIN_ID);
    const chainName = (load(fixture(chain)) as { name: string }).name;
    const groupId = `${INTERNAL_ID}-orders`;
    const reason = (target: string) =>
      `${target} is used by chain "${chainName}" (ID ${SERVICES_CHAIN_ID}). Remove that reference from the chain before deleting the API.`;
    for (const [prefix, notification, target] of [
      ["[deleteSpecificationModel] Error:", "Failed to delete API version", `API version "${groupId}-1.0.0"`],
      ["deleteSpecificationGroup: Error:", "Failed to delete API group", `API group "${groupId}"`],
    ] as const) {
      expectConsoleError(`${notification}: Error: ${reason(target)}`);
      for (const message of [
        ...extensionHostErrors(prefix, `Error: ${reason(target)}`),
        ...extensionHostErrors("Failed to fetch data for CIP Extension API", `Error: ${reason(target)}`),
      ]) {
        allowConsoleError(message);
        allowConsoleError(withAnyStack(message));
      }
    }
    await vscode.open();
    await vscode.openFile(INTERNAL);
    const { webview } = vscode;
    const table = new TableView(webview);
    await webview.getByRole("tab", { name: "API Groups" }).click();
    await table.row("orders").getByText("orders", { exact: true }).click();

    const spec = table.row("1.0.0");
    await runRowAction(vscode, spec, "Deprecate", "Deprecate this API version?");
    await expect(await table.cell(spec, "Status")).toHaveText("Deprecated");
    await runRowAction(vscode, spec, "Delete", "Delete this API version?");
    await expect(vscode.notifications).toContainText(reason(`API version "${groupId}-1.0.0"`));
    await expect(spec).toBeVisible();

    await webview.getByRole("button", { name: "To API Groups" }).click();
    const group = table.row("orders");
    await runRowAction(vscode, group, "Delete", "Are you sure you want to permanently delete this API group?");
    await expect(vscode.notifications).toContainText(reason(`API group "${groupId}"`));
    await expect(group).toBeVisible();
    await vscode.openFile(chain);
    expect(await vscode.readAsText()).toBe(fixture(chain));
    expect(messages.sent("deleteSpecificationModel")).toBe(true);
    expect(messages.sent("deleteSpecificationGroup")).toBe(true);
  });

  test("deletion removes an unreferenced version and group", async ({ vscode, messages }) => {
    await vscode.open();
    await vscode.openFile(EXTERNAL);
    const { webview } = vscode;
    const table = new TableView(webview);
    await webview.getByRole("tab", { name: "API Groups" }).click();
    await webview.getByTestId("api-specs-add-group").click();
    const dialog = webview.getByRole("dialog", { name: "Add API Group" });
    const contract = dialog.getByRole("combobox");
    await contract.fill("vsc-fixture-widgets");
    await contract.press("Enter");
    const groupName = "vsc-fixture-widgets-api";
    await expect(dialog.getByRole("textbox", { name: "Enter group name" })).toHaveValue(groupName);
    await dialog.getByRole("button", { name: "Add", exact: true }).click();
    await expect(dialog).toBeHidden();

    await table.row(groupName).getByText(groupName, { exact: true }).click();
    const version = table.row("1.0.0");
    await runRowAction(vscode, version, "Deprecate", "Deprecate this API version?");
    await expect(await table.cell(version, "Status")).toHaveText("Deprecated");
    await runRowAction(vscode, version, "Delete", "Delete this API version?");
    await expect(version).toHaveCount(0);
    await webview.getByRole("button", { name: "To API Groups" }).click();
    const group = table.row(groupName);
    await runRowAction(vscode, group, "Delete", "Are you sure you want to permanently delete this API group?");
    await expect(group).toHaveCount(0);
    expect(messages.answered()).toEqual(expect.arrayContaining(["deleteSpecificationModel", "deleteSpecificationGroup"]));
  });
});

/** Adds `label` in a row's inline labels editor, which Enter saves, and waits for the row to show it. */
async function addLabel(vscode: VsCodePage, cell: Locator, label: string): Promise<void> {
  await cell.getByRole("button").click();
  const select = cell.getByRole("combobox");
  await expect(select).toBeFocused();
  await addTag(vscode.webview, select, label);
  await expect(cell.getByText(label, { exact: true }).filter({ visible: true }).first()).toBeVisible();
}

/** Runs a row's action from its menu and confirms it in the dialog `confirmTitle` names. */
async function runRowAction(vscode: VsCodePage, row: Locator, action: string, confirmTitle: string): Promise<void> {
  await row.getByTestId("services-row-actions").click();
  await vscode.webview.getByRole("menuitem", { name: action }).click();
  const confirm = vscode.webview.getByRole("dialog", { name: confirmTitle });
  await confirm.getByRole("button", { name: action }).click();
  await expect(confirm).toBeHidden();
}
