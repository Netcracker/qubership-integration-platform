import { resetImportWorkspace, postImportGroup, serializedFile } from "../../helpers/importHarness";
import { seedWorkspace, workspaceTree, workspaceUri } from "../../fake-vscode";
import { getOperationInfo } from "../../../src/web/response/serviceApiRead";

beforeEach(() => {
  resetImportWorkspace("review-openapi");
});

it.each([
  ["a named anchor", "types.yaml#body", '$defs:\n  Payload:\n    $anchor: body\n    type: string', { type: "string" }],
  ["a scoped anchor", "types.yaml", "$id: urn:example:types\n$defs:\n  Body: { $anchor: body, type: string }\n$ref: '#body'",
    { allOf: [{ $ref: expect.stringMatching(/^#\/definitions\//) }] }],
  ["a Boolean schema", "types.yaml", "false", { not: {} }],
])("reads %s from a separate OpenAPI 3.1 schema file", async (_case, ref, external, expected) => {
  const servicePath = "services/example/example.service.cip.yaml";
  seedWorkspace({
    [servicePath]: "id: example\nname: Example\ncontent: { integrationSystemType: EXTERNAL }",
  });
  const doc = {
    openapi: "3.1.0", info: { title: "Example", version: "2.0.0" },
    paths: {
      "/items": { post: { operationId: "write", requestBody: {
        content: { "application/json": { schema: { $ref: ref } } },
      }, responses: { "204": { description: "OK" } } } },
    },
  };
  const uri = workspaceUri(servicePath);
  const result = await postImportGroup(uri, { systemId: "example", name: "Group", files: [
    serializedFile("example.json", JSON.stringify(doc)),
    serializedFile(ref.split("#")[0], external),
  ] });
  expect(result).toMatchObject({ done: true });
  expect(result.errorMessage).toBeUndefined();
  const operation = await getOperationInfo(uri, "example-Group-2.0.0-write");
  expect(operation.requestSchema["application/json"]).toMatchObject(expected);
});

it("imports both OpenAPI versions when the second shares a component from the first", async () => {
  const servicePath = "services/example/example.service.cip.yaml";
  seedWorkspace({
    [servicePath]: "id: example\nname: Example\ncontent: { integrationSystemType: EXTERNAL }",
  });
  const doc = (version: string, operationId: string, schema: object, components?: object) => ({
    openapi: "3.1.0", info: { title: "Example", version },
    paths: {
      "/items": { post: { operationId, requestBody: {
        content: { "application/json": { schema } },
      }, responses: { "204": { description: "OK" } } } },
    },
    components,
  });
  const uri = workspaceUri(servicePath);
  const result = await postImportGroup(uri, { systemId: "example", name: "Group", files: [
    serializedFile("example-v1.0.0.json", JSON.stringify(doc("1.0.0", "older", { $ref: "#/components/schemas/Shared" }, {
      schemas: { Shared: { type: "string" } },
    }))),
    serializedFile("example-v2.0.0.json", JSON.stringify(doc("2.0.0", "newer", { $ref: "example-v1.0.0.json#/components/schemas/Shared" }))),
  ] });
  expect(result.errorMessage).toBeUndefined();
  const files = Object.keys(workspaceTree());
  expect(files.filter((file) => file.endsWith(".api.cip.yaml"))).toEqual([
    "services/example/example-Group-1.0.0.api.cip.yaml",
    "services/example/example-Group-2.0.0.api.cip.yaml",
  ]);
});
