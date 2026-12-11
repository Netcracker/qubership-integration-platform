import { seedWorkspace, workspace, workspaceUri } from "../../fake-vscode";
import { resetImportWorkspace } from "../../helpers/importHarness";
import { getApiResponse } from "../../../src/web/response/apiRouter";

test.each([
  ["first", "chain.cip.yaml"],
  ["first", "chain.qip.yaml"],
  ["first", "chain.qip.yml"],
  ["second", "chain.cip.yaml"],
])("opens a displayed caller in %s with suffix %s", async (root, suffix) => {
  const frozen = resetImportWorkspace("4c7af31b");
  try {
    const servicePath = "first/services/example/example.service.cip.yaml";
    const callerPath = `${root}/chains/caller/caller.${suffix}`;
    const service = workspaceUri(servicePath);
    seedWorkspace({
      first: {},
      second: {},
      [servicePath]: "id: example\nname: Example\ncontent: { integrationSystemType: EXTERNAL, protocol: HTTP }",
      "first/services/example/orders.api-group.cip.yaml": "id: orders\nname: Orders\ncontent: { parentId: example, apis: [orders-v1] }",
      "first/services/example/orders-v1.api.cip.yaml": "id: orders-v1\nname: 1.0.0\ncontent: { operations: [], version: 1.0.0 }",
      [callerPath]: "id: caller\nname: My caller\ncontent: { elements: [{ properties: { integrationSystemId: example, integrationSpecificationGroupId: orders, integrationSpecificationId: orders-v1 } }] }",
    });
    workspace.workspaceFolders = [
      { uri: workspaceUri("first"), name: "first", index: 0 },
      { uri: workspaceUri("second"), name: "second", index: 1 },
    ];
    const groups = await getApiResponse({ type: "getApiSpecifications", requestId: "list", payload: "example" }, service);
    const selected = groups[0].specifications[0].chains[0];
    const expected = workspaceUri(callerPath).toString();
    expect(selected).toMatchObject({ id: "caller", filePath: expected });
    await expect(getApiResponse({
      type: "openChainInNewTab",
      requestId: "open",
      payload: { chainId: selected.id, filePath: selected.filePath },
    }, service).then((uri) => uri.toString())).resolves.toBe(expected);
    await expect(getApiResponse({
      type: "openChainInNewTab",
      requestId: "open-by-id",
      payload: selected.id,
    }, service).then((uri) => uri.toString())).resolves.toBe(expected);
  } finally {
    frozen.restore();
  }
});
