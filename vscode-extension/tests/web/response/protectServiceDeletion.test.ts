import {
  deleteService,
  deleteSpecificationByUri,
  deleteSpecificationGroup,
  deleteSpecificationModel,
  updateSpecificationModel,
} from "../../../src/web/response/serviceApiModify";
import { FileCacheService } from "../../../src/web/services/FileCacheService";
import { resetWorkspace, seedWorkspace, workspace, workspaceTree, workspaceUri } from "../../fake-vscode";
import { bindFileApi } from "../../fake-vscode/fileApi";
import { postImportGroup, serializedFile } from "../../helpers/importHarness";

beforeEach(() => {
  resetWorkspace();
  FileCacheService.getInstance().clearAll();
  bindFileApi();
});

it("leaves all files intact when Delete Service encounters a saved API reference", async () => {
  const serviceDirectory = "services/example";
  const servicePath = serviceDirectory + "/example.service.cip.yaml";
  seedWorkspace({
    [servicePath]: "id: example\nname: Example\ncontent: { integrationSystemType: EXTERNAL }",
    [serviceDirectory + "/a-unreferenced.api-group.cip.yaml"]: "id: unused\nname: Unused\ncontent: { parentId: example, apis: [] }",
    [serviceDirectory + "/group.api-group.cip.yaml"]: "id: group\nname: Group\ncontent: { parentId: example, apis: [v1] }",
    [serviceDirectory + "/v1.api.cip.yaml"]: "id: v1\nname: Version\ncontent: { operations: [{ id: read }] }",
    "chains/read.chain.cip.yaml": "id: read-chain\nname: Read\ncontent: { elements: [{ properties: { integrationSystemId: example, integrationSpecificationId: v1, integrationOperationId: read } }] }",
  });
  const original = workspaceTree();
  await expect(deleteService(workspaceUri(servicePath))).rejects.toThrow('Service "Example" is used by chain "Read"');
  expect(workspaceTree()).toEqual(original);
});


it("preserves an API version called by a chain with a historical filename", async () => {
  const service = "services/example/example.service.cip.yaml";
  seedWorkspace({
    [service]: "id: example\nname: Example\ncontent: {}",
    "services/example/group.api-group.cip.yaml": "id: group\ncontent: { parentId: example, apis: [v1] }",
    "services/example/v1.api.cip.yaml": "id: v1\ncontent: { operations: [{ id: read }] }",
    "chains/read.chain.qip.yaml": "id: read-chain\nname: Read\ncontent: { elements: [{ properties: { integrationSpecificationId: v1 } }] }",
  });
  const original = workspaceTree();
  await expect(deleteSpecificationModel(workspaceUri(service), "v1", true)).rejects.toThrow("read-chain");
  expect(workspaceTree()).toEqual(original);
});


it("keeps a version with its group when group deletion overlaps a version import", async () => {
  const service = "services/example/example.service.cip.yaml";
  const group = "services/example/group.api-group.cip.yaml";
  seedWorkspace({
    [service]: "id: example\nname: Example\ncontent: { integrationSystemType: EXTERNAL }",
    [group]: "id: group\nname: Group\ncontent: { parentId: example, apis: [] }",
  });
  const adapter = bindFileApi();
  let unread: () => void = () => {};
  let resume: () => void = () => {};
  const reached = new Promise<void>((resolve) => { unread = resolve; });
  const release = new Promise<void>((resolve) => { resume = resolve; });
  const scan = jest.spyOn(adapter, "findAndBuildChainsRecursively").mockImplementationOnce(async () => {
    unread();
    await release;
  });
  try {
    const deletion = deleteSpecificationGroup(workspaceUri(service), "group", true);
    await reached;
    const importing = postImportGroup(workspaceUri(service), {
      systemId: "example", name: "Group", files: [serializedFile("orders.json", JSON.stringify({
        openapi: "3.1.0", info: { title: "Orders", version: "2.0.0" },
        paths: { "/orders": { get: { operationId: "read", responses: { "204": { description: "OK" } } } } },
      }))],
    });
    await new Promise<void>((resolve) => setImmediate(resolve));
    resume();
    await deletion;
    expect((await importing).errorMessage).toBeUndefined();
    const files = workspaceTree();
    expect(files["services/example/example-Group.api-group.cip.yaml"]).toContain("example-Group-2.0.0");
    expect(files["services/example/example-Group-2.0.0.api.cip.yaml"]).toBeDefined();
  } finally {
    resume();
    scan.mockRestore();
  }
});

it("preserves a version when the file that could own it cannot be read", async () => {
  const service = "services/example/example.service.cip.yaml";
  const group = "services/example/group.api-group.cip.yaml";
  seedWorkspace({
    [service]: "id: example\nname: Example\ncontent: {}",
    [group]: "id: group\nname: Group\ncontent: { parentId: example, apis: [v1] }",
    "services/example/v1.api.cip.yaml": "id: v1\ncontent: { operations: [] }",
  });
  const before = workspaceTree();
  const readFile = workspace.fs.readFile.bind(workspace.fs);
  const read = jest.spyOn(workspace.fs, "readFile").mockImplementation((uri) =>
    uri.path === workspaceUri(group).path ? Promise.reject(new Error("Cannot open file")) : readFile(uri),
  );
  try {
    await expect(deleteSpecificationModel(workspaceUri(service), "v1", true)).rejects.toThrow("Cannot open file");
    expect(workspaceTree()).toEqual(before);
  } finally {
    read.mockRestore();
  }
});

it("serializes version metadata edits with deletion so an edit cannot recreate a deleted typed API", async () => {
  const service = "services/example/example.service.cip.yaml";
  const group = "services/example/group.api-group.cip.yaml";
  const api = "services/example/v1.api.cip.yaml";
  seedWorkspace({
    [service]: "id: example\nname: Example\ncontent: {}\n",
    [group]: "id: group\nname: Group\ncontent: { parentId: example, apis: [v1] }\n",
    [api]: "id: v1\nname: Version 1\ncontent: { specificationType: openapi, specifications: [], operations: [] }\n",
  });

  const adapter = bindFileApi();
  let reachedScan: () => void = () => {};
  let releaseScan: () => void = () => {};
  const scanned = new Promise<void>((resolve) => { reachedScan = resolve; });
  const gate = new Promise<void>((resolve) => { releaseScan = resolve; });
  const scanSpy = jest.spyOn(adapter, "findAndBuildChainsRecursively").mockImplementationOnce(async () => {
    reachedScan();
    await gate;
  });

  try {
    const deletion = deleteSpecificationModel(workspaceUri(service), "v1", true);
    await scanned;
    const edit = updateSpecificationModel(workspaceUri(service), "v1", { name: "Edited" });
    await new Promise<void>((resolve) => setImmediate(resolve));
    releaseScan();
    await deletion;
    await expect(edit).rejects.toThrow("API version with id v1 not found");
    expect(workspaceTree()[api]).toBeUndefined();
  } finally {
    releaseScan();
    scanSpy.mockRestore();
  }
});

it("preserves a malformed or unreadable typed API file when deleteSpecificationByUri is called", async () => {
  const service = "services/example/example.service.cip.yaml";
  const group = "services/example/group.api-group.cip.yaml";
  const api = "services/example/v1.api.cip.yaml";
  seedWorkspace({
    [service]: "id: example\nname: Example\ncontent: {}\n",
    [group]: "id: group\nname: Group\ncontent: { parentId: example, apis: [v1] }\n",
    [api]: "id: v1\nbroken: [\n",
    "chains/read.chain.cip.yaml": "id: read-chain\nname: Read\ncontent: { elements: [{ properties: { integrationSpecificationId: v1 } }] }\n",
  });

  const before = workspaceTree();
  await expect(deleteSpecificationByUri(workspaceUri(api))).rejects.toThrow(/Cannot delete API version/);
  expect(workspaceTree()).toEqual(before);
});

it("emits only one error record when deleteSpecificationByUri rejects a typed API used by a chain", async () => {
  const service = "services/example/example.service.cip.yaml";
  const group = "services/example/group.api-group.cip.yaml";
  const api = "services/example/v1.api.cip.yaml";
  seedWorkspace({
    [service]: "id: example\nname: Example\ncontent: {}\n",
    [group]: "id: group\nname: Group\ncontent: { parentId: example, apis: [v1] }\n",
    [api]: "id: v1\nname: V1\ncontent: { specificationType: openapi, specifications: [], operations: [{ id: op1 }] }\n",
    "chains/read.chain.cip.yaml": "id: read-chain\nname: Read\ncontent: { elements: [{ properties: { integrationSpecificationId: v1 } }] }\n",
  });

  const consoleErrorSpy = jest.spyOn(console, "error").mockImplementation(() => {});
  try {
    await expect(deleteSpecificationByUri(workspaceUri(api))).rejects.toThrow("read-chain");
    expect(consoleErrorSpy).toHaveBeenCalledTimes(1);
  } finally {
    consoleErrorSpy.mockRestore();
  }
});

it("names the chain file when non-array element children or a scalar chain blocks API deletion (F361)", async () => {
  const service = "services/example/example.service.cip.yaml";
  const group = "services/example/group.api-group.cip.yaml";
  const api = "services/example/v1.api.cip.yaml";
  const brokenChain = "chains/orders.chain.cip.yaml";
  const baseFiles = {
    [service]: "id: example\nname: Example\ncontent: {}\n",
    [group]: "id: group\nname: Group\ncontent: { parentId: example, apis: [v1] }\n",
    [api]: "id: v1\nname: V1\ncontent: { specificationType: openapi, specifications: [], operations: [{ id: op1 }] }\n",
  };

  seedWorkspace({
    ...baseFiles,
    [brokenChain]: "id: orders-chain\nname: Orders\ncontent:\n  elements:\n    - id: e1\n      children:\n        nested: true\n",
  });
  await expect(deleteSpecificationModel(workspaceUri(service), "v1", true)).rejects.toThrow(
    /chains\/orders\.chain\.cip\.yaml.*children/i,
  );

  seedWorkspace({
    ...baseFiles,
    [brokenChain]: "just-a-scalar\n",
  });
  await expect(deleteSpecificationModel(workspaceUri(service), "v1", true)).rejects.toThrow(
    /chains\/orders\.chain\.cip\.yaml/i,
  );
});
