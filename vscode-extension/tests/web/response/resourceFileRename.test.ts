import { parse } from "yaml";
import {
  relinkMissingResource,
  updateRenamedResourceReferences,
} from "../../../src/web/response/resourceFileRename";
import {
  openDirtyDocument,
  resetWorkspace,
  seedWorkspace,
  window,
  workspace,
  workspaceTree,
  workspaceUri,
} from "../../fake-vscode";

const CHAIN = "chains/rename/rename.chain.cip.yaml";
const SCRIPT_CHAIN = `id: rename
name: Rename
content:
  elements:
    - id: script
      type: script
      name: Run script
      properties:
        exportFileExtension: groovy
        propertiesFilename: old.groovy # Keep this comment
        propertiesToExportInSeparateFile: script
    - id: loop
      type: loop-2
      name: Loop
      children:
        - id: call
          type: service-call
          name: Call service
          properties:
            before:
              type: script
              propertiesFilename: 'old.groovy'
            after:
              - type: script
                propertiesFilename: "old.groovy"
              - type: script
                script: old.groovy
        - id: empty
          type: script
          name: Empty script
          properties:
            propertiesToExportInSeparateFile: script
`;

function renamed(oldPath: string, newPath: string) {
  return updateRenamedResourceReferences([
    { oldUri: workspaceUri(oldPath), newUri: workspaceUri(newPath) },
  ]);
}

function chainWithUpdatedReferences(filename: string): string {
  return SCRIPT_CHAIN.replace(
    /propertiesFilename: (?:'old\.groovy'|"old\.groovy"|old\.groovy)/g,
    `propertiesFilename: "${filename}"`,
  );
}

function resourcePaths() {
  const [script, loop] = parse(workspaceTree()[CHAIN]).content.elements;
  const { before, after } = loop.children[0].properties;
  return [
    script.properties.propertiesFilename,
    before.propertiesFilename,
    after[0].propertiesFilename,
  ];
}

beforeEach(() => {
  resetWorkspace();
  seedWorkspace({ [CHAIN]: SCRIPT_CHAIN });
});

test("updates sibling and nested references after an Explorer rename", async () => {
  const updatedName = "updated script.groovy";
  const newPath = `chains/rename/${updatedName}`;
  seedWorkspace({ [newPath]: "println 'renamed'" });

  await renamed("chains/rename/old.groovy", newPath);

  expect(workspaceTree()[CHAIN]).toBe(chainWithUpdatedReferences(updatedName));
  expect(workspaceTree()[newPath]).toBe("println 'renamed'");
});

test.each(["docs", "docs/scripts"])(
  "tracks Explorer renames after Find Resource selects a file in %s",
  async (folder) => {
    const oldPath = `chains/rename/${folder}/custom.groovy`;
    const newPath = `chains/rename/${folder}/new.groovy`;
    seedWorkspace({ [oldPath]: "println 'custom'" });
    window.showOpenDialog.mockResolvedValueOnce([workspaceUri(oldPath)]);
    await relinkMissingResource(workspaceUri(CHAIN), "old.groovy");

    await workspace.fs.delete(workspaceUri(oldPath));
    seedWorkspace({ [newPath]: "println 'custom'" });
    await renamed(oldPath, newPath);

    expect(workspaceTree()[CHAIN]).toBe(
      chainWithUpdatedReferences(`${folder}/new.groovy`),
    );
  },
);

test.each([
  ["docs", "scripts"],
  ["assets/docs", "assets/scripts"],
])(
  "updates only paths under %s when Explorer renames the folder",
  async (folder, renamedFolder) => {
    const chain = SCRIPT_CHAIN.replace("old.groovy", `${folder}/custom.groovy`)
      .replace("'old.groovy'", `'${folder}/nested/before.groovy'`)
      .replace('"old.groovy"', `"${folder}-backup/after.groovy"`);
    seedWorkspace({
      [CHAIN]: chain,
      [`chains/rename/${renamedFolder}/custom.groovy`]: "println 'custom'",
      [`chains/rename/${renamedFolder}/nested/before.groovy`]:
        "println 'before'",
      [`chains/rename/${folder}-backup/after.groovy`]: "println 'after'",
    });

    await renamed(`chains/rename/${folder}`, `chains/rename/${renamedFolder}`);

    expect(resourcePaths()).toEqual([
      `${renamedFolder}/custom.groovy`,
      `${renamedFolder}/nested/before.groovy`,
      `${folder}-backup/after.groovy`,
    ]);
  },
);

test("updates bare and explicit paths in resources but keeps sibling references", async () => {
  seedWorkspace({
    [CHAIN]: SCRIPT_CHAIN.replace(
      "'old.groovy'",
      "resources/old.groovy",
    ).replace('"old.groovy"', "sibling.groovy"),
    "chains/rename/scripts/old.groovy": "println 'old'",
    "chains/rename/scripts/sibling.groovy": "println 'shadowed'",
    "chains/rename/sibling.groovy": "println 'sibling'",
  });

  await renamed("chains/rename/resources", "chains/rename/scripts");

  expect(resourcePaths()).toEqual([
    "scripts/old.groovy",
    "scripts/old.groovy",
    "sibling.groovy",
  ]);
});

test.each([
  { sibling: "unrelated.groovy", reference: "new.groovy" },
  { sibling: "new.groovy", reference: "resources/new.groovy" },
  { sibling: "old.groovy", reference: "old.groovy" },
])(
  "resolves bare and explicit paths with a sibling named $sibling",
  async ({ sibling, reference }) => {
    seedWorkspace({
      [CHAIN]: SCRIPT_CHAIN.replace("'old.groovy'", "resources/old.groovy"),
      [`chains/rename/${sibling}`]: "println 'sibling'",
      "chains/rename/resources/new.groovy": "println 'renamed'",
    });

    await renamed(
      "chains/rename/resources/old.groovy",
      "chains/rename/resources/new.groovy",
    );

    const document = parse(workspaceTree()[CHAIN]);
    const [script, loop] = document.content.elements;
    const [call] = loop.children;
    expect(script.properties.propertiesFilename).toBe(reference);
    expect(call.properties.before.propertiesFilename).toBe(
      "resources/new.groovy",
    );
    expect(call.properties.after[0].propertiesFilename).toBe(reference);
    expect(workspaceTree()[`chains/rename/${sibling}`]).toBe(
      "println 'sibling'",
    );
  },
);

test("keeps chain references when the file moves to a different directory", async () => {
  seedWorkspace({ "chains/another/new.groovy": "println 'moved'" });

  await renamed("chains/rename/old.groovy", "chains/another/new.groovy");

  expect(workspaceTree()[CHAIN]).toBe(SCRIPT_CHAIN);
});

test("updates only matching references in valid chain files", async () => {
  const emptyChain = "chains/rename/empty.chain.cip.yaml";
  const invalidChain = "chains/rename/invalid.chain.cip.yaml";
  const otherChain = "chains/rename/other.chain.cip.yaml";
  seedWorkspace({
    [emptyChain]: "id: empty\nname: Empty\ncontent: {}\n",
    [invalidChain]: "content: [\n",
    [otherChain]: chainWithUpdatedReferences("another.groovy"),
    "chains/rename/new.groovy": "println 'renamed'",
    "chains/rename/docs.chain.cip.yaml": {},
  });
  const before = workspaceTree();

  await renamed("chains/rename/old.groovy", "chains/rename/new.groovy");

  expect(workspaceTree()).toEqual({
    ...before,
    [CHAIN]: chainWithUpdatedReferences("new.groovy"),
  });
});

test("updates the unsaved editor buffer and prompts the user to save it", async () => {
  const unsaved = openDirtyDocument(
    workspaceUri(CHAIN),
    `# Unsaved notes\n${SCRIPT_CHAIN}`,
  );
  seedWorkspace({ "chains/rename/new.groovy": "println 'renamed'" });

  await renamed("chains/rename/old.groovy", "chains/rename/new.groovy");

  expect(unsaved.getText()).toBe(
    `# Unsaved notes\n${chainWithUpdatedReferences("new.groovy")}`,
  );
  expect(workspaceTree()[CHAIN]).toBe(SCRIPT_CHAIN);
  expect(window.showWarningMessage).toHaveBeenCalledWith(
    "Save rename.chain.cip.yaml to keep the updated resource reference.",
  );
});

test("uses the unsaved buffer to decide which references need updating", async () => {
  const edited = chainWithUpdatedReferences("another.groovy");
  const unsaved = openDirtyDocument(workspaceUri(CHAIN), edited);
  seedWorkspace({ "chains/rename/new.groovy": "println 'renamed'" });

  await renamed("chains/rename/old.groovy", "chains/rename/new.groovy");

  expect(unsaved.getText()).toBe(edited);
  expect(workspaceTree()[CHAIN]).toBe(SCRIPT_CHAIN);
  expect(window.showWarningMessage).not.toHaveBeenCalled();
});

test("reports a refused edit to an unsaved chain", async () => {
  const unsaved = openDirtyDocument(workspaceUri(CHAIN), SCRIPT_CHAIN);
  seedWorkspace({ "chains/rename/new.groovy": "println 'renamed'" });
  workspace.applyEdit.mockResolvedValueOnce(false);

  await expect(
    renamed("chains/rename/old.groovy", "chains/rename/new.groovy"),
  ).rejects.toThrow("Could not update rename.chain.cip.yaml");

  expect(unsaved.getText()).toBe(SCRIPT_CHAIN);
  expect(workspaceTree()[CHAIN]).toBe(SCRIPT_CHAIN);
});

test("relocates a missing reference in the dirty buffer until the chain is saved", async () => {
  const unsaved = openDirtyDocument(workspaceUri(CHAIN), SCRIPT_CHAIN);
  const backup = "chains/rename/resources/backup.groovy";
  seedWorkspace({ [backup]: "println 'backup'" });
  window.showOpenDialog.mockResolvedValueOnce([workspaceUri(backup)]);

  await expect(
    relinkMissingResource(workspaceUri(CHAIN), "old.groovy"),
  ).resolves.toBe(false);

  expect(unsaved.getText()).toContain(
    'propertiesFilename: "resources/backup.groovy"',
  );
  expect(workspaceTree()[CHAIN]).toBe(SCRIPT_CHAIN);
  expect(window.showWarningMessage).toHaveBeenCalledWith(
    "Save rename.chain.cip.yaml to keep the updated resource reference.",
  );
});
