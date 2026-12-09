import { workspace } from "vscode";
import { updateApiSpecificationGroup } from "../../../src/web/response/serviceApiModify";
import { resetImportWorkspace, postImportGroup, serializedFile } from "../../helpers/importHarness";
import { seedWorkspace, workspaceTree, workspaceUri } from "../../fake-vscode";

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
    expect((await post("kafka", "2.0.0")).errorMessage).toBe("Cannot write service protocol");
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
