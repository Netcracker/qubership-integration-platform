import * as assert from "assert";
import * as vscode from "vscode";
import * as yaml from "yaml";
import {
  FIXTURES,
  SUITE_TIMEOUT,
  activateExtension,
  callRouter,
  copyFolder,
  fileNameOf,
  folderOf,
  golden,
  readText,
  readYaml,
  useExtensionModules,
  workspaceUri,
} from "./harness";

const NEW_NAME = "vsc-round-trip-service";

interface ServiceCase {
  kind: string;
  fixture: string;
  /** The message the webview sends to change the name, with the payload `apiRouter.ts` reads. */
  request: (id: string) => { type: string; payload: unknown };
  /** The document the save leaves on disk, parsed. */
  expected: (fixture: any) => unknown;
}

const CASES: ServiceCase[] = [
  {
    kind: "INTERNAL",
    fixture: FIXTURES.service,
    request: (id) => ({ type: "updateService", payload: { id, service: { name: NEW_NAME } } }),
    expected: (fixture) => ({ ...fixture, name: NEW_NAME }),
  },
  {
    kind: "context",
    fixture: FIXTURES.contextService,
    request: (id) => ({ type: "updateContextService", payload: { id, service: { name: NEW_NAME } } }),
    expected: (fixture) => ({ ...fixture, name: NEW_NAME }),
  },
  {
    kind: "MCP",
    fixture: FIXTURES.mcpService,
    // `updateMcpService` reads its request under `request`, where the other two read `service`.
    request: (id) => ({ type: "updateMcpService", payload: { id, request: { name: NEW_NAME } } }),
    expected: (fixture) => ({ ...fixture, name: NEW_NAME }),
  },
];

suite("Service file round trip", function () {
  this.timeout(SUITE_TIMEOUT);

  suiteSetup(async () => {
    await activateExtension();
    useExtensionModules();
  });

  for (const each of CASES) {
    const fileName = fileNameOf(each.fixture);
    const copy = `services/roundtrip-${each.kind.toLowerCase()}`;

    test(`a change through the extension's API saves the ${each.kind} service as its golden`, async () => {
      const fileUri = workspaceUri(`${copy}/${fileName}`);
      // The copy is made inside the `try`, so a failure between it and the first assertion still
      // leaves the teardown to remove it: the explorer cases in file-roundtrip.test.ts assert the
      // exact service list and would pick up the residue.
      try {
        await copyFolder(folderOf(each.fixture), copy);
        const fixture = await readYaml(workspaceUri(each.fixture));
        const { type, payload } = each.request(fixture.id);
        await callRouter(type, payload, fileUri);

        const saved = await readText(fileUri);
        assert.strictEqual(
          saved,
          golden(fileName),
          `the saved ${each.kind} service differs from src/web/test/golden/${fileName}`,
        );
        assert.deepStrictEqual(yaml.parse(saved), each.expected(fixture));
      } finally {
        await vscode.workspace.fs.delete(workspaceUri(copy), { recursive: true });
      }
    });
  }
  test("adds the description without reformatting the catalog export", async () => {
    const copy = "services/roundtrip-description";
    const fileUri = workspaceUri(`${copy}/${fileNameOf(FIXTURES.service)}`);
    try {
      await copyFolder(folderOf(FIXTURES.service), copy);
      const before = await readText(fileUri);
      const fixture = yaml.parse(before);

      await callRouter("updateService", {
        id: fixture.id,
        service: { description: "Service description" },
      }, fileUri);

      assert.strictEqual(await readText(fileUri), before + "  description: Service description\n");
    } finally {
      await vscode.workspace.fs.delete(workspaceUri(copy), { recursive: true });
    }
  });

});
