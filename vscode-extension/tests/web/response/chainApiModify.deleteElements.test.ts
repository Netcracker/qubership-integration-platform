import { readFileSync } from "node:fs";
import { join } from "node:path";
import { workspace } from "vscode";
import { parse } from "yaml";
import { getApiResponse } from "../../../src/web/response";
import {
  resetWorkspace,
  seedWorkspace,
  workspaceTree,
  workspaceUri,
} from "../../fake-vscode";
import { bindFileApi } from "../../fake-vscode/fileApi";

const CHAIN = "chains/cleanup/cleanup.chain.cip.yaml";
const SCRIPT = "chains/cleanup/resources/custom.groovy";
const MAPPING = "chains/cleanup/resources/custom.json";
const CHAIN_YAML = `$schema: http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/chain
id: cleanup
name: Cleanup
content:
  elements:
    - id: loop
      name: Loop
      type: loop-2
      children:
        - id: script
          name: Script
          type: script
          parentElementId: loop
          properties:
            exportFileExtension: groovy
            propertiesFilename: custom.groovy
            propertiesToExportInSeparateFile: script
        - id: mapper
          name: Mapper
          type: mapper-2
          parentElementId: loop
          properties:
            exportFileExtension: json
            propertiesFilename: custom.json
            propertiesToExportInSeparateFile: mappingDescription
  dependencies:
    - from: script
      to: mapper
`;

beforeEach(() => {
  resetWorkspace();
  seedWorkspace({
    [CHAIN]: CHAIN_YAML,
    [SCRIPT]: "println 'hello'",
    [MAPPING]: '{"mappingDescription":"{}"}',
  });
  const library = JSON.parse(
    readFileSync(join(__dirname, "../../../media/library.json"), "utf-8"),
  );
  jest.spyOn(bindFileApi(), "getLibrary").mockResolvedValue(library);
});

test("deletes the resources of a Loop's child elements", async () => {
  const difference = await getApiResponse(
    {
      requestId: "delete",
      type: "deleteElements",
      payload: { chainId: "cleanup", elementIds: ["loop"] },
    },
    workspaceUri(CHAIN),
  );

  expect(difference.removedElements).toEqual(
    expect.arrayContaining([
      expect.objectContaining({ id: "loop" }),
      expect.objectContaining({ id: "script" }),
      expect.objectContaining({ id: "mapper" }),
    ]),
  );
  const tree = workspaceTree();
  expect(parse(tree[CHAIN]).content).toEqual({
    elements: [],
    dependencies: [],
  });
  expect(tree[SCRIPT]).toBeUndefined();
  expect(tree[MAPPING]).toBeUndefined();
});

test("reports the removal of a script whose resource is already missing", async () => {
  await workspace.fs.delete(workspaceUri(SCRIPT));

  const difference = await getApiResponse(
    {
      requestId: "delete",
      type: "deleteElements",
      payload: { chainId: "cleanup", elementIds: ["script"] },
    },
    workspaceUri(CHAIN),
  );

  expect(difference.removedElements).toEqual([
    expect.objectContaining({ id: "script" }),
  ]);
  const tree = workspaceTree();
  const content = parse(tree[CHAIN]).content;
  expect(content.elements[0].children).toEqual([
    expect.objectContaining({ id: "mapper" }),
  ]);
  expect(content.dependencies).toEqual([]);
  expect(tree[MAPPING]).toBeDefined();
});
