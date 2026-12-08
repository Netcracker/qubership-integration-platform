/**
 * The webview's notifications, and where VS Code shows them.
 *
 * Inside a webview the UI's `notification` toasts belong to the workbench, not to the page: the
 * message appears in the notification area at the bottom right. `Show Details` under an error
 * opens the page's own `ErrorDetails` modal, because the native message carries no detail area for
 * a non-modal notification.
 *
 * The chain this case opens names an element sidecar it does not ship: `getFileUri` in
 * `fileApiImpl.ts` resolves `resources/<propertiesFilename>` and rethrows the missing-file error,
 * so the `getChain` answer carries an error and `useChain` in the UI reports it with
 * `requestFailed("Failed to load chain")`.
 *
 * The fixture is written before the workbench loads and removed after the case, because a broken
 * chain in the fixture workspace would stop every image export (`export-images.spec.ts` counts the
 * chains it draws).
 *
 * Shown failing, each by an edit in `ui/src` or `vscode-extension/src/web/response/` run alone:
 * - `apiRouter.ts` without the `showNotification` case: the toast stays in the page and the
 *   workbench shows nothing, which the assertions on either side name;
 * - `useNotificationService` not asking for `showDetails` on `requestFailed`: there is no
 *   `Show Details` button to click;
 * - `extension.ts` answering an error without `stack`: the modal has no `Stack trace` section.
 */
import fs from "node:fs";
import path from "node:path";
import { test, expect } from "../../support/vscode-guard.js";
import { chainFile, fixturePath } from "../../support/vscode-workspace.js";

const BROKEN_CHAIN_ID = "e2e20007-0000-4000-8000-000000000001";
const BROKEN_ELEMENT_ID = "e2e20007-0000-4000-8000-000000000002";
const BROKEN_CHAIN = chainFile(BROKEN_CHAIN_ID);
/** The file the chain names and does not ship; the workbench prints it in the notification text. */
const SIDECAR = `vscode-test-web://mount/chains/${BROKEN_CHAIN_ID}/resources/${BROKEN_ELEMENT_ID}.element.script.cip.groovy`;
/** The native message, which VS Code also logs as a console error. */
const NOTIFICATION = `Request failed: Failed to load chain — ${SIDECAR}`;

/** A chain whose main file parses, so `navigate` succeeds, and whose element sidecar is missing. */
const BROKEN_CHAIN_FILE = `---
id: "${BROKEN_CHAIN_ID}"
$schema: "http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/chain"
name: "vsc-fixture-broken-chain"
content:
  description: "A chain whose element sidecar is missing"
  labels: []
  elements:
  - id: "${BROKEN_ELEMENT_ID}"
    name: "Script"
    type: "script"
    properties:
      exportFileExtension: "groovy"
      propertiesFilename: "${BROKEN_ELEMENT_ID}.element.script.cip.groovy"
      propertiesToExportInSeparateFile: "script"
  dependencies: []
  deployAction: "SNAPSHOT"
  migrations: "[100, 101, 102, 103, 104, 105, 106, 107, 108]"
`;

test.describe("notifications", () => {
  test.beforeEach(() => {
    const file = fixturePath(BROKEN_CHAIN);
    fs.mkdirSync(path.dirname(file), { recursive: true });
    fs.writeFileSync(file, BROKEN_CHAIN_FILE);
  });

  test.afterEach(() => {
    fs.rmSync(path.dirname(fixturePath(BROKEN_CHAIN)), { recursive: true, force: true });
  });

  test("a chain that fails to load reports in the workbench", async ({ vscode, messages, expectConsoleError }) => {
    expectConsoleError(NOTIFICATION);
    expectConsoleError(/Failed to fetch data for CIP Extension API/);
    await vscode.open();
    await vscode.openFile(BROKEN_CHAIN);

    await expect(vscode.notifications.getByText(NOTIFICATION, { exact: true })).toBeVisible();
    await expect(vscode.webview.locator(".ant-notification-notice")).toHaveCount(0);
    await expect.poll(() => messages.answered()).toContain("showNotification");

    await vscode.notifications.getByRole("button", { name: "Show Details" }).click();
    await expect(vscode.webview.getByText("Message", { exact: true })).toBeVisible();
    await expect(vscode.webview.getByText("Stack trace", { exact: true })).toBeVisible();
  });
});
