import { readFileSync } from "node:fs";
import { join } from "node:path";
import { parse } from "yaml";
import { getChain } from "../../../src/web/response/chainApiRead";
import { MissingElementResourceError } from "../../../src/web/response/missingChainResourceError";
import {
  loadChainWithResourceRecovery,
  ResourceRecoveryCancelledError,
} from "../../../src/web/response/resourceFileRecovery";
import {
  openDirtyDocument,
  resetWorkspace,
  seedWorkspace,
  window,
  workspace,
  workspaceTree,
  workspaceUri,
} from "../../fake-vscode";
import { bindFileApi } from "../../fake-vscode/fileApi";

const CHAIN = "chains/recover/recover.chain.cip.yaml";
const LOST = "chains/recover/resources/lost.groovy";
const BACKUP = "chains/recover/resources/backup.groovy";
const SCRIPT_CHAIN = `id: recover
name: Recover
content:
  elements:
    - id: script
      type: script
      name: Run script
      properties:
        exportFileExtension: groovy
        propertiesFilename: lost.groovy
        propertiesToExportInSeparateFile: script
    - id: next
      type: script
      name: Next
  dependencies:
    - from: script
      to: next
`;
const library = JSON.parse(
  readFileSync(join(__dirname, "../../../media/library.json"), "utf-8"),
);

const readChain = () =>
  getChain(workspaceUri(CHAIN), "recover", workspaceUri(CHAIN));
const openChain = () =>
  loadChainWithResourceRecovery(workspaceUri(CHAIN), readChain);

beforeEach(() => {
  resetWorkspace();
  seedWorkspace({ [CHAIN]: SCRIPT_CHAIN });
  jest.spyOn(bindFileApi(), "getLibrary").mockResolvedValue(library);
});

test("relinks a moved resource and opens the chain", async () => {
  seedWorkspace({ [BACKUP]: "println 'backup'" });
  window.showQuickPick.mockResolvedValueOnce("Find Resource");
  window.showOpenDialog.mockResolvedValueOnce([workspaceUri(BACKUP)]);

  const chain = await openChain();

  expect(chain.elements[0].properties).toMatchObject({
    script: "println 'backup'",
  });
  expect(workspaceTree()[CHAIN]).toBe(
    SCRIPT_CHAIN.replace("lost.groovy", '"resources/backup.groovy"'),
  );
});

test.each([
  { action: "dismisses the file picker", file: undefined },
  { action: "selects a file outside the chain folder", file: "backup.groovy" },
  { action: "selects the chain YAML itself", file: CHAIN },
])(
  "offers the recovery choices again when the user $action",
  async ({ file }) => {
    seedWorkspace({ "backup.groovy": "println 'backup'" });
    window.showQuickPick
      .mockResolvedValueOnce("Find Resource")
      .mockResolvedValueOnce("Recreate Resource");
    window.showOpenDialog.mockResolvedValueOnce(
      file ? [workspaceUri(file)] : undefined,
    );

    await expect(openChain()).resolves.toMatchObject({ id: "recover" });

    expect(window.showQuickPick).toHaveBeenCalledTimes(2);
    expect(workspaceTree()[CHAIN]).toBe(SCRIPT_CHAIN);
    expect(workspaceTree()[LOST]).toBe("");
  },
);

test.each([
  { format: "script", source: SCRIPT_CHAIN, path: LOST, content: "" },
  {
    format: "JSON",
    source: SCRIPT_CHAIN.replace("type: script", "type: mapper-2")
      .replace("Extension: groovy", "Extension: json")
      .replace("lost.groovy", "resources/lost.json")
      .replace("SeparateFile: script", "SeparateFile: mappingDescription"),
    path: "chains/recover/resources/lost.json",
    content: "{}",
  },
])(
  "recreates a $format resource at the existing reference",
  async ({ source, path, content }) => {
    seedWorkspace({ [CHAIN]: source });
    window.showQuickPick.mockResolvedValueOnce("Recreate Resource");

    const chain = await openChain();

    expect(chain.elements.map(({ id }) => id)).toEqual(["script", "next"]);
    expect(workspaceTree()[CHAIN]).toBe(source);
    expect(workspaceTree()[path]).toBe(content);
  },
);

test("keeps a resource restored while the recovery picker is open", async () => {
  window.showQuickPick.mockImplementationOnce(async () => {
    seedWorkspace({ [LOST]: "println 'restored'" });
    return "Recreate Resource";
  });

  const chain = await openChain();

  expect(chain.elements[0].properties).toMatchObject({
    script: "println 'restored'",
  });
  expect(workspaceTree()[LOST]).toBe("println 'restored'");
});

test("reports a failed workspace edit for a replacement", async () => {
  window.showQuickPick.mockResolvedValueOnce("Recreate Resource");
  workspace.applyEdit.mockResolvedValueOnce(false);

  await expect(openChain()).rejects.toThrow(
    'Could not recreate resource "lost.groovy".',
  );

  expect(workspaceTree()[LOST]).toBeUndefined();
  expect(workspaceTree()[CHAIN]).toBe(SCRIPT_CHAIN);
});

test("rejects a replacement outside the chain folder", async () => {
  const source = SCRIPT_CHAIN.replace("lost.groovy", "../../../lost.groovy");
  seedWorkspace({ [CHAIN]: source });
  window.showQuickPick.mockResolvedValueOnce("Recreate Resource");

  await expect(openChain()).rejects.toThrow(
    'Cannot recreate "../../../lost.groovy" in the chain folder.',
  );

  expect(workspaceTree()[CHAIN]).toBe(source);
  expect(workspaceTree()[LOST]).toBeUndefined();
});

test("deletes the affected element and its connections", async () => {
  window.showQuickPick.mockResolvedValueOnce("Delete Element");

  const chain = await openChain();

  expect(chain.elements.map(({ id }) => id)).toEqual(["next"]);
  expect(parse(workspaceTree()[CHAIN]).content).toEqual({
    elements: [{ id: "next", type: "script", name: "Next" }],
    dependencies: [],
  });
});

test("waits for the chain YAML to be saved before deleting the element", async () => {
  const unsaved = openDirtyDocument(
    workspaceUri(CHAIN),
    `${SCRIPT_CHAIN}# Unsaved notes\n`,
  );
  window.showQuickPick.mockResolvedValueOnce("Delete Element");

  await expect(openChain()).rejects.toBeInstanceOf(MissingElementResourceError);

  expect(window.showWarningMessage).toHaveBeenCalledWith(
    'Save "recover.chain.cip.yaml" before deleting the element.',
  );
  expect(unsaved.getText()).toBe(`${SCRIPT_CHAIN}# Unsaved notes\n`);
  expect(workspaceTree()[CHAIN]).toBe(SCRIPT_CHAIN);
});

test("reports cancellation with the missing file and leaves the chain available for retry", async () => {
  await expect(openChain()).rejects.toMatchObject({
    name: ResourceRecoveryCancelledError.name,
    message:
      'Resource "lost.groovy" is missing. Choose a recovery action to open the chain.',
  });

  expect(window.showQuickPick).toHaveBeenCalledWith(
    ["Find Resource", "Recreate Resource", "Delete Element"],
    {
      title: 'Resource "lost.groovy" for element "Run script" is missing.',
      ignoreFocusOut: true,
    },
  );
  expect(workspaceTree()[CHAIN]).toBe(SCRIPT_CHAIN);
  expect(workspaceTree()[LOST]).toBeUndefined();
  window.showQuickPick.mockResolvedValueOnce("Recreate Resource");
  await expect(openChain()).resolves.toMatchObject({ id: "recover" });
});

test("leaves recovery for a resource owned by a different chain to that chain's editor", async () => {
  await expect(
    loadChainWithResourceRecovery(
      workspaceUri("another.chain.cip.yaml"),
      readChain,
    ),
  ).rejects.toBeInstanceOf(MissingElementResourceError);

  expect(window.showQuickPick).not.toHaveBeenCalled();
});

test("propagates a filesystem error when the referenced path is a directory", async () => {
  seedWorkspace({ [LOST]: {} });

  await expect(openChain()).rejects.toMatchObject({ code: "FileIsADirectory" });

  expect(window.showQuickPick).not.toHaveBeenCalled();
});
