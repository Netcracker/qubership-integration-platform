import { deleteService } from "../../../src/web/response/serviceApiModify";
import { FileCacheService } from "../../../src/web/services/FileCacheService";
import { resetWorkspace, seedWorkspace, workspaceTree, workspaceUri } from "../../fake-vscode";
import { bindFileApi } from "../../fake-vscode/fileApi";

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
