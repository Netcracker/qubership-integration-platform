import { seedWorkspace, workspace, workspaceUri } from "../../fake-vscode";
import { resetImportWorkspace } from "../../helpers/importHarness";
import { getApiResponse } from "../../../src/web/response/apiRouter";

test("lists saved API versions when its open service document cannot be read", async () => {
  const frozen = resetImportWorkspace("ec12f60b");
  try {
    const servicePath = "services/example/example.service.cip.yaml";
    const service = workspaceUri(servicePath);
    seedWorkspace({
      [servicePath]: "id: example\nname: Example\ncontent: { integrationSystemType: EXTERNAL, protocol: HTTP }",
      "services/example/orders.specification-group.cip.yaml": "id: orders\nname: Orders\ncontent: { parentId: example }",
      "services/example/orders-v1.specification.cip.yaml": "id: orders-v1\nname: 1.0.0\ncontent: { parentId: orders, version: 1.0.0 }",
    });
    const read = workspace.fs.readFile.bind(workspace.fs);
    const fault = jest.spyOn(workspace.fs, "readFile").mockImplementation(async (uri) => {
      if (uri.path === service.path) {
        throw Object.assign(new Error("Service document temporarily unreadable"), { code: "Unavailable" });
      }
      return await read(uri);
    });
    try {
      const result = await getApiResponse({
        type: "getSpecificationModel",
        requestId: "read-group-models",
        payload: { serviceId: "example", groupId: "orders" },
      }, service);
      expect(result).toEqual([expect.objectContaining({ id: "orders-v1", version: "1.0.0" })]);
    } finally {
      fault.mockRestore();
    }
  } finally {
    frozen.restore();
  }
});
