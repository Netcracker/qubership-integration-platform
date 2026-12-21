import { deleteSpecificationModel, deleteService } from "../../../src/web/response/serviceApiModify";
import { resetImportWorkspace, postImportGroup, serializedFile } from "../../helpers/importHarness";
import { seedWorkspace, workspaceTree, workspaceUri } from "../../fake-vscode";

it.each(["version", "service"])("removes nested API source folders when deleting its %s", async (kind) => {
  resetImportWorkspace("review-cleanup");
  const servicePath = "services/example/example.service.cip.yaml";
  seedWorkspace({
    [servicePath]: "id: example\nname: Example\ncontent: { integrationSystemType: EXTERNAL }",
  });
  const doc = {
    openapi: "3.1.0", info: { title: "Example", version: "2.0.0" },
    paths: {
      "/items": { post: { operationId: "write", requestBody: {
        content: { "application/json": { schema: { $ref: "nested/payload.json" } } },
      }, responses: { "204": { description: "OK" } } } },
    },
  };
  const uri = workspaceUri(servicePath);
  const result = await postImportGroup(uri, { systemId: "example", name: "Group", files: [
    serializedFile("example.json", JSON.stringify(doc)),
    serializedFile("nested/payload.json", '{"type":"string"}'),
  ] });
  expect(result.errorMessage).toBeUndefined();
  if (kind === "version") {
    await deleteSpecificationModel(uri, "example-Group-2.0.0", true);
  } else {
    await deleteService(uri);
  }
  expect(Object.keys(workspaceTree()).filter((path) => path.startsWith("services/example/resources/"))).toEqual([]);
});
