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

  const original = workspace.fs.writeFile.bind(workspace.fs);
  const spy = jest.spyOn(workspace.fs, "writeFile").mockImplementation(async (file, bytes) => {
    if (file.path === uri.path) {
      await updateApiSpecificationGroup(uri, "example-Group", { name: "Renamed" });
      throw new Error("Cannot write service protocol");
    }
    await original(file, bytes);
  });
  try {
    expect((await post("kafka", "2.0.0")).errorMessage).toBe("Cannot write service protocol");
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
