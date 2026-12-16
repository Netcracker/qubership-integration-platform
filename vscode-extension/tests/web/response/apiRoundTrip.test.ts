import { readFileSync } from "node:fs";
import { parse, stringify } from "yaml";
import { resetWorkspace, seedWorkspace, workspace, workspaceTree, workspaceUri } from "../../fake-vscode";
import { bindFileApi } from "../../fake-vscode/fileApi";
import {
  deleteSpecificationGroup,
  deleteSpecificationModel,
  deprecateModel,
  updateSpecificationModel,
} from "../../../src/web/response/serviceApiModify";
import { getApiSpecifications, getOperationInfo } from "../../../src/web/response/serviceApiRead";

const servicePath = "services/payments/payments.service.cip.yaml";
const groupPath = "services/payments/orders.api-group.cip.yaml";
const apiPath = "services/payments/orders-v1.api.cip.yaml";
const sourcePath = "services/payments/resources/orders.yaml";
const chainPath = "chains/checkout.chain.cip.yaml";

beforeEach(() => {
  resetWorkspace();
  bindFileApi();
  seedWorkspace({
    [servicePath]: "id: payments\nname: Payments\ncontent: { integrationSystemType: EXTERNAL, protocol: HTTP }\n",
    [groupPath]: "id: orders\nname: Orders\ncontent: { parentId: payments, apis: [orders-v1] }\n",
    [apiPath]: stringify({
      id: "orders-v1",
      name: "v1",
      content: {
        version: "v1",
        specificationType: "openapi",
        deprecated: true,
        operations: [{ id: "pay", type: "openapi", name: "pay", method: "post", path: "/pay" }],
        specifications: [{ filePath: "orders.yaml", isRoot: true }],
      },
    }),
    [sourcePath]: stringify({
      openapi: "3.0.3",
      info: { title: "Orders", version: "1.0.0" },
      paths: { "/pay": { post: { operationId: "pay", responses: { "204": { description: "OK" } } } } },
    }),
    [chainPath]: stringify({
      id: "checkout",
      name: "Checkout",
      content: {
        elements: [{
          id: "send",
          type: "service-call",
          properties: {
            integrationSystemId: "payments",
            integrationSpecificationGroupId: "orders",
            integrationSpecificationId: "orders-v1",
            integrationOperationId: "pay",
          },
        }],
      },
    }),
  });
});

test.each(["group", "version"])("keeps a referenced API %s on deletion", async (kind) => {
  const [group] = await getApiSpecifications(workspaceUri(servicePath), "payments");
  expect(group.chains).toEqual([expect.objectContaining({ id: "checkout" })]);
  expect(group.specifications[0].chains).toEqual([expect.objectContaining({ id: "checkout" })]);
  const before = workspaceTree();
  const deletion = kind === "group"
    ? deleteSpecificationGroup(workspaceUri(servicePath), "orders")
    : deleteSpecificationModel(workspaceUri(servicePath), "orders-v1");
  await expect(deletion).rejects.toThrow('is used by chain "Checkout"');
  expect(workspaceTree()).toEqual(before);
});

test.each(["bundled", "legacy"])("restores the API and its group after a short write with the %s adapter", async (provider) => {
  await workspace.fs.delete(workspaceUri(chainPath));
  const adapter = bindFileApi();
  if (provider === "legacy") {
    Object.defineProperty(adapter, "writeFileAtomically", { value: undefined });
  }
  const before = workspaceTree();
  const write = workspace.fs.writeFile.bind(workspace.fs);
  const fault = jest.spyOn(workspace.fs, "writeFile").mockImplementation(async (uri, bytes) => {
    if (uri.path.endsWith("/orders.api-group.cip.yaml") || uri.path.endsWith(".tmp")) {
      fault.mockRestore();
      await write(uri, bytes.subarray(0, 4));
      throw new Error("No space left on device");
    }
    await write(uri, bytes);
  });
  try {
    await expect(deleteSpecificationModel(workspaceUri(servicePath), "orders-v1")).rejects.toThrow("No space left on device");
    expect(workspaceTree()).toEqual(before);
    await deleteSpecificationModel(workspaceUri(servicePath), "orders-v1");
    expect(workspaceTree()[apiPath]).toBeUndefined();
    expect(parse(workspaceTree()[groupPath]).content.apis).toEqual([]);
  } finally {
    fault.mockRestore();
  }
});

test("lists a chain once when workspace folders overlap", async () => {
  const primary = workspace.workspaceFolders![0];
  workspace.workspaceFolders = [primary, { ...primary, name: "chains", uri: workspaceUri("chains") }];
  const [group] = await getApiSpecifications(workspaceUri(servicePath), "payments");
  expect(group.specifications[0].chains?.map(({ id }) => id)).toEqual(["checkout"]);
});

test("refuses deletion when a nested operation is referenced from another workspace root", async () => {
  const root = workspaceUri("other");
  await workspace.fs.createDirectory(root);
  seedWorkspace({
    "other/checkout.chain.cip.yaml": stringify({
      id: "second-checkout",
      name: "Second checkout",
      content: { elements: [{ children: [{ properties: { integrationOperationId: "pay" } }] }] },
    }),
  });
  const primary = workspace.workspaceFolders![0];
  workspace.workspaceFolders = [primary, { ...primary, name: "other", uri: root }];
  await workspace.fs.delete(workspaceUri(chainPath));

  await expect(deleteSpecificationModel(workspaceUri(servicePath), "orders-v1"))
    .rejects.toThrow('is used by chain "Second checkout"');
});

test("refuses API deletion before changing a WSDL when the provider can only read text", async () => {
  const relative = "services/payments/resources/orders.wsdl";
  const xml = '<?xml version="1.0" encoding="UTF-16"?><definitions/>';
  const bytes = Buffer.concat([Buffer.of(0xff, 0xfe), Buffer.from(xml, "utf16le")]);
  seedWorkspace({
    [apiPath]: workspaceTree()[apiPath].replace("filePath: orders.yaml", "filePath: orders.wsdl"),
  });
  await workspace.fs.writeFile(workspaceUri(relative), bytes);
  await workspace.fs.delete(workspaceUri(chainPath));
  const adapter = bindFileApi();
  adapter.readFileContent = async (uri) => new TextDecoder().decode(await workspace.fs.readFile(uri));
  Object.defineProperty(adapter, "readFileBytes", { value: undefined });
  const before = workspaceTree();

  await expect(deleteSpecificationModel(workspaceUri(servicePath), "orders-v1"))
    .rejects.toThrow('Cannot delete API version "orders-v1" because this file provider cannot back up "orders.wsdl"');

  expect(workspaceTree()).toEqual(before);
  expect(await workspace.fs.readFile(workspaceUri(relative))).toEqual(new Uint8Array(bytes));
});

test("concurrent API writes preserve labels and deprecation", async () => {
  const initial = workspaceTree()[apiPath].replace("deprecated: true", "deprecated: false");
  seedWorkspace({ [apiPath]: initial });
  await Promise.all([
    updateSpecificationModel(workspaceUri(servicePath), "orders-v1", { labels: [{ name: "production", technical: false }] }),
    deprecateModel(workspaceUri(servicePath), "orders-v1"),
  ]);
  expect(parse(workspaceTree()[apiPath]).content).toMatchObject({
    labels: ["production"],
    deprecated: true,
  });
});

test("keeps the open service file when saving protocol metadata", async () => {
  const service = workspaceUri(servicePath);
  const rename = jest.spyOn(workspace.fs, "rename");
  try {
    await bindFileApi().writeMainService(service, (document) => {
      document.content.protocol = "HTTP";
      document.content.description = "Orders";
    });
    expect(parse(workspaceTree()[servicePath]).content.description).toBe("Orders");
    expect(rename.mock.calls.map(([, target]) => target.path)).not.toContain(service.path);
  } finally {
    rename.mockRestore();
  }
});

test("opens an operation whose source path is relative to the service directory", async () => {
  const initial = workspaceTree()[apiPath].replace("filePath: orders.yaml", "filePath: resources/orders.yaml");
  seedWorkspace({ [apiPath]: initial });
  await expect(getOperationInfo(workspaceUri(servicePath), "pay")).resolves.toMatchObject({ id: "pay" });
});

test.each(["UTF-8", "ISO-8859-1", "UTF-16"])("reads WSDL operations from an archive source encoded as %s", async (encoding) => {
  const adapter = bindFileApi();
  const readBytes = jest.spyOn(adapter, "readFileBytes");
  const relative = "services/payments/resources/orders.wsdl";
  const xml = readFileSync("tests/fixtures/specifications/orders.wsdl", "utf8")
    .replace('encoding="UTF-8"', `encoding="${encoding}"`)
    .replace('value="NORMAL"', 'value="Québec"');
  const bytes = encoding === "UTF-16"
    ? Buffer.concat([Buffer.of(0xff, 0xfe), Buffer.from(xml, "utf16le")])
    : Buffer.from(xml, encoding === "ISO-8859-1" ? "latin1" : "utf8");
  seedWorkspace({
    [apiPath]: stringify({
      id: "orders-v1",
      name: "v1",
      content: {
        version: "v1",
        specificationType: "wsdl",
        operations: [{ id: "pay", type: "wsdl", name: "createOrder", protocol: "SOAP", binding: "OrdersBinding" }],
        specifications: [{ filePath: "orders.wsdl", isRoot: true }, { filePath: "orders-types.xsd" }],
      },
    }),
    "services/payments/resources/orders-types.xsd": readFileSync("tests/fixtures/specifications/orders-types.xsd", "utf8"),
  });
  await workspace.fs.writeFile(workspaceUri(relative), bytes);
  const info = await getOperationInfo(workspaceUri(servicePath), "pay");
  expect(JSON.stringify(info.requestSchema)).toContain('"Québec"');
  expect(readBytes.mock.calls.map(([uri]) => uri.path)).toEqual(expect.arrayContaining([
    workspaceUri(relative).path,
    workspaceUri("services/payments/resources/orders-types.xsd").path,
  ]));
});
