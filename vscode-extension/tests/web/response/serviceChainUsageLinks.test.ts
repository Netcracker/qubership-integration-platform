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
    seedWorkspace({ "second/independent/services/other/other.service.cip.yaml": "id: [" });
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

test.each(["cip", "qip"])("keeps a moved %s caller inside its original project", async (suffix) => {
  const frozen = resetImportWorkspace("4c7af31b");
  try {
    const name = `caller.chain.${suffix}.yaml`;
    const original = workspaceUri(`chains/live/chains/old/${name}`);
    const service = workspaceUri("chains/live/services/orders/orders.service.cip.yaml");
    const open = () => getApiResponse({
      type: "openChainInNewTab", requestId: "move", payload: { chainId: "caller", filePath: original.toString() },
    }, service);
    const caller = "id: caller\nname: Caller\ncontent: {}";
    seedWorkspace({ [`chains/copy/chains/old/${name}`]: caller });
    await expect(open()).rejects.toThrow("Cannot find the selected caller");
    const moved = `chains/live/chains/new/${name}`;
    seedWorkspace({ [moved]: caller });
    expect((await open()).path).toBe(workspaceUri(moved).path);
  } finally {
    frozen.restore();
  }
});

test("reports a failed service lookup once for two callers in the same project", async () => {
  const frozen = resetImportWorkspace("42bcb011");
  const warnings = jest.spyOn(console, "warn").mockImplementation(() => {});
  try {
    const service = "first/services/example/example.service.cip.yaml";
    const caller = "content: { elements: [{ properties: { integrationSystemId: example, integrationSpecificationGroupId: orders } }] }";
    seedWorkspace({
      [service]: "id: example\nname: Example\ncontent: { integrationSystemType: EXTERNAL }",
      "first/services/example/orders.api-group.cip.yaml": "id: orders\nname: Orders\ncontent: { parentId: example, apis: [] }",
      "second/services/other/other.service.cip.yaml": "id: [",
      "second/chains/a/a.chain.cip.yaml": `id: a\nname: A\n${caller}`,
      "second/chains/b/b.chain.cip.yaml": `id: b\nname: B\n${caller}`,
    });
    workspace.workspaceFolders = ["first", "second"].map((name, index) => ({ name, index, uri: workspaceUri(name) }));
    const groups = await getApiResponse({ type: "getApiSpecifications", requestId: "list", payload: "example" }, workspaceUri(service));
    expect(groups[0]).toMatchObject({ chainsIncomplete: true, chains: [] });
    expect(warnings.mock.calls.map(([message]) => message)).toEqual([
      expect.stringContaining("Cannot resolve service example in /workspace/second"),
    ]);
  } finally {
    warnings.mockRestore();
    frozen.restore();
  }
});
