import { parse } from "yaml";
import { workspace } from "vscode";
import { getApiResponse } from "../../../src/web/response/apiRouter";
import { updateApiSpecificationGroup } from "../../../src/web/response/serviceApiModify";
import { resetImportWorkspace, postImportGroup, postImportVersion, serializedFile } from "../../helpers/importHarness";
import { workspace as fake, seedWorkspace, workspaceTree, workspaceUri } from "../../fake-vscode";

it("keeps a saved group rename when import cannot save the new protocol", async () => {
  resetImportWorkspace("review-rollback");
  const serviceDirectory = "services/example";
  const servicePath = serviceDirectory + "/example.service.cip.yaml";
  const groupPath = serviceDirectory + "/example-Group.api-group.cip.yaml";
  seedWorkspace({
    [servicePath]: "id: example\nname: Example\ncontent: { integrationSystemType: EXTERNAL }",
  });
  const doc = (protocol: string, version: string) => ({
    asyncapi: "2.6.0", info: { title: "Example", version, "x-protocol": protocol },
    channels: {
      "items": { publish: { operationId: "write", message: { payload: { type: "string" } } } },
    },
  });
  const uri = workspaceUri(servicePath);
  const post = (protocol: string, version: string) => postImportGroup(uri, {
    systemId: "example",
    name: "Group",
    files: [serializedFile("example.json", JSON.stringify(doc(protocol, version)))],
  });
  expect((await post("kafka", "1.0.0")).errorMessage).toBeUndefined();
  seedWorkspace({
    [servicePath]: "id: example\nname: Example\ncontent: { integrationSystemType: EXTERNAL }",
  });

  let rename: Promise<unknown> | undefined;
  const original = workspace.fs.writeFile.bind(workspace.fs);
  const spy = jest.spyOn(workspace.fs, "writeFile").mockImplementation(async (file, bytes) => {
    if (file.path === uri.path) {
      rename = updateApiSpecificationGroup(uri, "example-Group", { name: "Renamed" });
      throw new Error("Cannot write service protocol");
    }
    await original(file, bytes);
  });
  try {
    const result = await postImportVersion(uri, {
      systemId: "example",
      specificationGroupId: "example-Group",
      files: [serializedFile("example.json", JSON.stringify(doc("kafka", "2.0.0")))],
    });
    expect(result.errorMessage).toBe("Cannot write service protocol");
    await rename;
    expect(workspaceTree()[groupPath]).toContain("name: Renamed");
  } finally {
    spy.mockRestore();
  }
});


it("rejects a second AsyncAPI transport before writing files", async () => {
  resetImportWorkspace("review-transport");
  const servicePath = "services/example/example.service.cip.yaml";
  seedWorkspace({
    [servicePath]: "id: example\nname: Example\ncontent: { integrationSystemType: EXTERNAL }",
  });
  const post = (protocol: string, version: string) => postImportGroup(workspaceUri(servicePath), {
    systemId: "example",
    name: "Group",
    files: [serializedFile("example.json", JSON.stringify({
      asyncapi: "2.6.0", info: { title: "Example", version, "x-protocol": protocol },
      channels: { items: { publish: { message: { payload: { type: "string" } } } } },
    }))],
  });
  expect((await post("kafka", "1.0.0")).errorMessage).toBeUndefined();
  const original = workspaceTree();
  expect((await post("amqp", "2.0.0")).errorMessage).toContain("uses KAFKA");
  expect(workspaceTree()).toEqual(original);
});

it("rejects incompatible AsyncAPI transport aliases (rabbit / kafka-streams) before writing files", async () => {
  resetImportWorkspace("review-alias");
  const kafkaService = "services/kafka-svc/kafka-svc.service.cip.yaml";
  const amqpService = "services/amqp-svc/amqp-svc.service.cip.yaml";
  seedWorkspace({
    [kafkaService]: "id: kafka-svc\nname: Kafka\ncontent: { integrationSystemType: EXTERNAL, protocol: KAFKA }",
    [amqpService]: "id: amqp-svc\nname: Amqp\ncontent: { integrationSystemType: EXTERNAL, protocol: AMQP }",
  });
  const doc = (protocol: string) => JSON.stringify({
    asyncapi: "2.6.0",
    info: { title: "Events", version: "1.0.0", "x-protocol": protocol },
    channels: { items: { publish: { message: { payload: { type: "string" } } } } },
  });

  const before = workspaceTree();
  const rabbitIntoKafka = await postImportGroup(workspaceUri(kafkaService), {
    systemId: "kafka-svc",
    name: "Group",
    files: [serializedFile("rabbit.json", doc("rabbit"))],
  });
  expect(rabbitIntoKafka.errorMessage).toBeDefined();
  expect(workspaceTree()).toEqual(before);

  const kafkaStreamsIntoAmqp = await postImportGroup(workspaceUri(amqpService), {
    systemId: "amqp-svc",
    name: "Group",
    files: [serializedFile("streams.json", doc("kafka-streams"))],
  });
  expect(kafkaStreamsIntoAmqp.errorMessage).toBeDefined();
  expect(workspaceTree()).toEqual(before);

  const rabbitIntoAmqp = await postImportGroup(workspaceUri(amqpService), {
    systemId: "amqp-svc",
    name: "Group",
    files: [serializedFile("rabbit.json", doc("rabbit"))],
  });
  expect(rabbitIntoAmqp.errorMessage).toBeUndefined();

  const kafkaStreamsIntoKafka = await postImportGroup(workspaceUri(kafkaService), {
    systemId: "kafka-svc",
    name: "Group",
    files: [serializedFile("streams.json", doc("kafka-streams"))],
  });
  expect(kafkaStreamsIntoKafka.errorMessage).toBeUndefined();
});

it("distinguishes rollback failure guidance for a newly created group vs an existing group", async () => {
  resetImportWorkspace("review-rollback-msg");
  const servicePath = "services/example/example.service.cip.yaml";
  seedWorkspace({
    [servicePath]: "id: example\nname: Example\ncontent: { integrationSystemType: EXTERNAL }",
  });
  const uri = workspaceUri(servicePath);
  const specFile = serializedFile(
    "events.json",
    JSON.stringify({
      asyncapi: "2.6.0",
      info: { title: "Events", version: "1.0.0", "x-protocol": "kafka" },
      channels: { items: { publish: { message: { payload: { type: "string" } } } } },
    }),
  );

  const originalWrite = workspace.fs.writeFile.bind(workspace.fs);
  const originalDelete = workspace.fs.delete.bind(workspace.fs);
  const writeSpy = jest.spyOn(workspace.fs, "writeFile").mockImplementation(async (file, bytes) => {
    if (file.path === uri.path) {
      throw new Error("Cannot save the service file");
    }
    await originalWrite(file, bytes);
  });
  const deleteSpy = jest.spyOn(workspace.fs, "delete").mockImplementation(async (file, opts) => {
    if (file.path.endsWith(".api-group.cip.yaml")) {
      throw new Error("Delete blocked");
    }
    await originalDelete(file, opts);
  });
  try {
    const firstResult = await postImportGroup(uri, {
      systemId: "example",
      name: "NewGroup",
      files: [specFile],
    });
    expect(firstResult.errorMessage).toContain("Remove the newly created group file");
    expect(firstResult.errorMessage).not.toContain("Restore the API group file");
  } finally {
    writeSpy.mockRestore();
    deleteSpy.mockRestore();
  }
});

it("allocates an unoccupied source directory and preserves existing files on success and rollback (F324)", async () => {
  resetImportWorkspace("review-resource-collision");
  const serviceDir = "services/orders";
  const servicePath = `${serviceDir}/orders.service.cip.yaml`;
  const groupPath = `${serviceDir}/orders-Orders.api-group.cip.yaml`;
  const v1ApiPath = `${serviceDir}/orders-Orders-1.0.0.api.cip.yaml`;
  const occupiedSourcePath = `${serviceDir}/resources/source-orders-Orders-2.0.0/openapi.yaml`;
  const originalSource = `openapi: "3.0.3"\ninfo: { title: Orders, version: "1.0.0" }\npaths:\n  /orders:\n    get: { operationId: listV1, responses: { "200": { description: OK } } }\n`;

  const seedExport = () =>
    seedWorkspace({
      [servicePath]: "id: orders\nname: Orders\ncontent: { integrationSystemType: EXTERNAL, protocol: HTTP }\n",
      [groupPath]: "id: orders-Orders\nname: Orders\ncontent: { parentId: orders, apis: [orders-Orders-1.0.0] }\n",
      [v1ApiPath]: `id: orders-Orders-1.0.0
name: 1.0.0
content:
  version: "1.0.0"
  specificationType: openapi
  specifications:
    - id: src-1
      name: openapi.yaml
      filePath: source-orders-Orders-2.0.0/openapi.yaml
      isRoot: true
  operations:
    - id: op-1
      type: http
      method: GET
      path: /orders
`,
      [occupiedSourcePath]: originalSource,
    });

  const v2Spec = `openapi: "3.0.3"\ninfo: { title: Orders, version: "2.0.0" }\npaths:\n  /orders:\n    get: { operationId: listV2, responses: { "200": { description: OK } } }\n`;
  const uri = workspaceUri(servicePath);

  // 1. Successful import allocates an unoccupied directory and leaves existing bytes intact.
  seedExport();
  const successResult = await postImportVersion(uri, {
    systemId: "orders",
    specificationGroupId: "orders-Orders",
    files: [serializedFile("openapi.yaml", v2Spec)],
  });
  expect(successResult.errorMessage).toBeUndefined();
  const treeAfterSuccess = workspaceTree();
  expect(treeAfterSuccess[occupiedSourcePath]).toBe(originalSource);
  expect(treeAfterSuccess[`${serviceDir}/resources/source-orders-Orders-2.0.0-2/openapi.yaml`]).toBe(v2Spec);
  expect(treeAfterSuccess[`${serviceDir}/orders-Orders-2.0.0.api.cip.yaml`]).toContain(
    "source-orders-Orders-2.0.0-2/openapi.yaml",
  );

  // 2. Failed API document write rolls back only newly created files and preserves the existing source.
  resetImportWorkspace("review-resource-collision-rollback");
  seedExport();
  const originalRename = workspace.fs.rename.bind(workspace.fs);
  const writeSpy = jest.spyOn(workspace.fs, "rename").mockImplementation(async (from, to, options) => {
    if (to.path.endsWith("orders-Orders-2.0.0.api.cip.yaml")) {
      throw new Error("Simulated API write failure");
    }
    await originalRename(from, to, options);
  });
  try {
    const failedResult = await postImportVersion(uri, {
      systemId: "orders",
      specificationGroupId: "orders-Orders",
      files: [serializedFile("openapi.yaml", v2Spec)],
    });
    expect(failedResult.errorMessage).toContain("Simulated API write failure");
    const treeAfterRollback = workspaceTree();
    expect(treeAfterRollback[occupiedSourcePath]).toBe(originalSource);
    expect(treeAfterRollback[`${serviceDir}/resources/source-orders-Orders-2.0.0-2`]).toBeUndefined();
    expect(treeAfterRollback[v1ApiPath]).toBeDefined();
  } finally {
    writeSpy.mockRestore();
  }
});

it.each(["new API", "new group", "existing group"])("cleans up a short write to %s and permits retry", async (destination) => {
  const ids = resetImportWorkspace("c4110000");
  const prefix = "services/example/example";
  const servicePath = prefix + ".service.cip.yaml";
  const service = workspaceUri(servicePath);
  seedWorkspace({
    [servicePath]: "id: example\nname: Example\ncontent: { integrationSystemType: EXTERNAL, protocol: HTTP }",
  });
  const filesFor = (version: string) => [serializedFile("orders.yaml", `
openapi: 3.0.3
info: { title: Orders, version: '${version}' }
paths:
  /orders:
    get:
      operationId: find
      responses: { '200': { description: OK } }
`)];
  const post = (version: string) => postImportGroup(service, {
    systemId: "example", name: "Group", files: filesFor(version),
  });
  const existing = destination === "existing group";
  if (existing) {
    expect((await post("1.0.0")).errorMessage).toBeUndefined();
  }
  const before = workspaceTree();
  const version = existing ? "2.0.0" : "1.0.0";
  const upload = () => existing
    ? postImportVersion(service, { systemId: "example", specificationGroupId: "example-Group", files: filesFor(version) })
    : post(version);
  const target = destination === "new API"
    ? `example-Group-${version}.api.cip.yaml` : "example-Group.api-group.cip.yaml";
  const write = workspace.fs.writeFile.bind(workspace.fs);
  let failed = false;
  const fault = jest.spyOn(workspace.fs, "writeFile").mockImplementation(async (uri, data) => {
    const schema = destination === "new API" ? "api" : "api-group";
    const staged = uri.path.endsWith(".tmp") && new TextDecoder().decode(data).includes(`/conf-model/${schema}\n`);
    if (!failed && (uri.path.endsWith(target) || staged)) {
      failed = true;
      await write(uri, data.subarray(0, 5));
      throw new Error("No space left on device");
    }
    await write(uri, data);
  });
  try {
    expect((await upload()).errorMessage).toContain("No space left on device");
    const files = (tree: Record<string, string>) =>
      Object.fromEntries(Object.entries(tree).filter(([, content]) => content !== "<Directory>"));
    expect(files(workspaceTree())).toEqual(files(before));
    fault.mockRestore();
    expect((await upload()).errorMessage).toBeUndefined();
    expect(workspaceTree()[`${prefix}-Group-${version}.api.cip.yaml`]).toBeDefined();
  } finally {
    fault.mockRestore();
    ids.restore();
  }
});

it("warns when the API is saved and its environment still needs to be added", async () => {
  const ids = resetImportWorkspace("c4310000");
  const servicePath = "services/example/example.service.cip.yaml";
  const service = workspaceUri(servicePath);
  seedWorkspace({
    [servicePath]: "id: example\nname: Example\ncontent: { integrationSystemType: EXTERNAL, protocol: HTTP }",
  });
  const write = workspace.fs.writeFile.bind(workspace.fs);
  const fault = jest.spyOn(workspace.fs, "writeFile").mockImplementation(async (uri, bytes) => {
    if (uri.path === service.path) {
      throw new Error("Cannot write the service");
    }
    await write(uri, bytes);
  });
  try {
    const result = await postImportGroup(service, {
      systemId: "example",
      name: "Group",
      files: [serializedFile("orders.yaml", `
openapi: 3.0.3
info: { title: Orders, version: '1.0.0' }
servers: [{ url: 'https://orders.example.test' }]
paths:
  /orders:
    get:
      operationId: find
      responses: { '200': { description: OK } }
`)],
    });

    expect(result.errorMessage).toBeUndefined();
    expect(result.warningMessage).toContain('Could not save an environment for "orders.example.test"');
    fault.mockRestore();
    await getApiResponse({
      type: "createEnvironment",
      requestId: "recover",
      payload: { serviceId: "example", environment: { name: "Orders", address: "https://orders.example.test" } },
    }, service);
    const tree = workspaceTree();
    expect(tree[servicePath]).toContain("https://orders.example.test");
    expect(Object.keys(tree).filter((path) => path.endsWith(".api.cip.yaml"))).toHaveLength(1);
  } finally {
    fault.mockRestore();
    ids.restore();
  }
});

describe("the first API in an external service", () => {
  const file = "services/example/example.service.cip.yaml";
  const service = "id: example\nname: Example\ncontent: { integrationSystemType: EXTERNAL }";
  const definition = `openapi: 3.0.3
info: { title: Orders, version: "1.0" }
servers: [{ url: https://orders.example.org }]
paths: { /orders: { get: { operationId: readOrders, responses: { "200": { description: OK } } } } }`;
  const upload = (path: string, name = "Orders") => postImportGroup(workspaceUri(path), {
    systemId: "example", name, files: [serializedFile("orders.yaml", definition)],
  });
  let frozen: ReturnType<typeof resetImportWorkspace>;
  beforeEach(() => {
    frozen = resetImportWorkspace("42bcb010");
  });
  afterEach(() => {
    jest.restoreAllMocks();
    frozen.restore();
  });

  test.each(["siblings", "roots"])("updates only the selected service across %s", async (layout) => {
    seedWorkspace({ [`first/${file}`]: service, [`second/${file}`]: service });
    if (layout === "roots") {
      fake.workspaceFolders = ["first", "second"].map((name, index) => ({ index, name, uri: workspaceUri(name) }));
    }
    expect((await upload(`second/${file}`)).errorMessage).toBeUndefined();
    const files = workspaceTree();
    expect(files[`first/${file}`]).toBe(service);
    expect(parse(files[`second/${file}`]).content).toMatchObject({
      protocol: "HTTP", environments: [{ address: "https://orders.example.org" }],
    });
  });

  test("keeps a group with a slash in its name beside the service", async () => {
    seedWorkspace({ [file]: service });
    expect((await upload(file, "Orders/West")).errorMessage).toBeUndefined();
    const files = workspaceTree();
    const groups = Object.keys(files).filter((path) => path.endsWith(".api-group.cip.yaml"));
    expect(groups).toEqual(["services/example/example-Orders%2FWest.api-group.cip.yaml"]);
    expect(parse(files[groups[0]]).name).toBe("Orders/West");
  });

  test("keeps an independent service edit after the provider rejects the protocol write", async () => {
    seedWorkspace({ [file]: service });
    const latest = service.replace("Example", "Updated");
    const write = workspace.fs.writeFile.bind(workspace.fs);
    const fault = jest.spyOn(workspace.fs, "writeFile").mockImplementation(async (uri, bytes) => {
      if (uri.path === workspaceUri(file).path) {
        fault.mockRestore();
        await write(uri, new TextEncoder().encode(latest));
        throw new Error("Cannot finish protocol write");
      }
      await write(uri, bytes);
    });
    expect((await upload(file)).errorMessage).toContain("Cannot finish protocol write");
    expect(workspaceTree()[file]).toBe(latest);
  });

  test.each(["short", "completed"])("restores the service after a rejected %s protocol write", async (mode) => {
    seedWorkspace({ [file]: service });
    const write = workspace.fs.writeFile.bind(workspace.fs);
    const fault = jest.spyOn(workspace.fs, "writeFile").mockImplementation(async (uri, bytes) => {
      if (new TextDecoder().decode(bytes).startsWith("id: example\n")) {
        fault.mockRestore();
        await write(uri, mode === "short" ? bytes.slice(0, 8) : bytes);
        throw new Error("Cannot finish protocol write");
      }
      await write(uri, bytes);
    });
    expect((await upload(file)).errorMessage).toContain("Cannot finish protocol write");
    expect(workspaceTree()[file]).toBe(service);
    expect((await upload(file)).errorMessage).toBeUndefined();
  });
});
