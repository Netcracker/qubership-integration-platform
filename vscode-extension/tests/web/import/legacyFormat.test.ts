import { parse } from "yaml";
import { setApiFormat, workspace, workspaceTree, workspaceUri } from "../../fake-vscode";
import { errorMessagesShown, fixtureFile, fixtureText, postImportGroup, resetImportWorkspace } from "../../helpers/importHarness";
import { seedServiceDocument } from "../../helpers/seedServiceDocument";
import type { FrozenIds } from "../../helpers/freezeSourceIds";

describe("legacy imports into empty services", () => {
  let frozen: FrozenIds;

  beforeEach(() => {
    frozen = resetImportWorkspace("c1a00001");
    setApiFormat("legacy");
  });

  afterEach(() => frozen.restore());

  test.each([
    { name: "orders.wsdl", bom: true },
    { name: "orders-types.xsd", bom: true },
    { name: "orders-types.xsd", bom: false },
  ])("rejects UTF-16 in $name before any legacy write (BOM: $bom)", async ({ name, bom }) => {
    const systemId = "c1a00000-0000-4000-8000-000000000000";
    const service = seedServiceDocument({ id: systemId });
    const before = workspaceTree();
    const xml = fixtureText(name).replace("UTF-8", "UTF-16");
    const bytes = Uint8Array.from(Buffer.from(bom ? "\uFEFF" + xml : xml, "utf16le"));
    const files = ["orders.wsdl", "orders-types.xsd"].map(file => file === name
      ? { ...fixtureFile(file), content: bytes.buffer, size: bytes.length }
      : fixtureFile(file));
    const request = { systemId, name: "orders", files };
    const write = jest.spyOn(workspace.fs, "writeFile");
    try {
      const result = await postImportGroup(service, request);
      expect(result.errorMessage).toContain(`Cannot read "${name}" as UTF-8 XML`);
      expect(result.errorMessage).toContain("UTF-8");
      expect(write).not.toHaveBeenCalled();
      expect(workspaceTree()).toEqual(before);
    } finally {
      write.mockRestore();
    }

    setApiFormat("api");
    const errors = errorMessagesShown();
    const retry = await postImportGroup(service, request);
    expect(retry.errorMessage).toBeUndefined();
    expect(errorMessagesShown()).toEqual(errors);
    const path = `services/${systemId}/resources/source-${systemId}-orders-1.0.0/${name}`;
    expect(await workspace.fs.readFile(workspaceUri(path))).toEqual(bytes);
  });

  test.each([
    {
      file: "orders-openapi.yaml",
      operation: "createOrder",
      expected: { method: "POST", requestSchema: { "application/json": { properties: { customer: { type: "string" } } } } },
    },
    {
      file: "orders-asyncapi.yaml",
      operation: "publishOrderCreated",
      expected: { method: "send", responseSchemas: { payload: { properties: { orderId: { type: "string" } } } } },
    },
    {
      file: "orders.wsdl",
      operation: "createOrder",
      expected: { method: "POST", requestSchema: { "application/xml": { properties: { createOrderRequest: expect.any(Object) } } } },
    },
    {
      file: "orders.proto",
      operation: "OrderService.CreateOrder",
      expected: { method: "CreateOrder", path: "test.orders.grpc.OrderService", responseSchemas: { "200": { "application/json": expect.any(Object) } } },
    },
    {
      file: "orders.graphql",
      operation: "createOrder",
      expected: { method: "mutation", specification: { operation: expect.stringContaining("createOrder") } },
    },
  ])("stores $operation from $file alongside its source", async ({ file, operation, expected }) => {
    const systemId = "c1a00000-0000-4000-8000-000000000000";
    const service = seedServiceDocument({ id: systemId });
    const files = file === "orders.wsdl" ? [file, "orders-types.xsd"] : [file];
    const result = await postImportGroup(service, { systemId, name: "orders", files: files.map(name => fixtureFile(name)) });
    expect(result.errorMessage).toBeUndefined();
    expect(errorMessagesShown()).toEqual([]);
    const tree = workspaceTree();
    const folder = `services/${systemId}`;
    const group = `${systemId}-orders`;
    const document = tree[`${folder}/${group}-1.0.0.specification.cip.yaml`];
    expect(document).toBeDefined();
    const version = parse(document);
    expect(version.content.parentId).toBe(group);
    const names = version.content.specificationSources.map(({ name }: { name: string }) => name);
    expect(names.sort()).toEqual([...files].sort());
    for (const source of version.content.specificationSources) {
      expect(source.mainSource).toBe(source.name === file);
      expect(tree[`${folder}/resources/${source.fileName}`]).toBe(fixtureText(source.name));
    }
    const saved = version.content.operations.find(({ name }: { name: string }) => name === operation);
    expect(saved).toMatchObject(expected);
  });
});
