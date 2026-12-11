import JSZip = require("jszip");
import { resetImportWorkspace, postImportGroup, serializedFile } from "../../helpers/importHarness";
import { seedWorkspace, workspaceTree, workspaceUri } from "../../fake-vscode";
import { getOperationInfo, getOperations } from "../../../src/web/response/serviceApiRead";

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

async function zipFile(name: string, entries: Record<string, string>) {
  const zip = new JSZip();
  for (const [entryPath, content] of Object.entries(entries)) {
    zip.file(entryPath, content);
  }
  const content = await zip.generateAsync({ type: "arraybuffer", compression: "DEFLATE" });
  return { name, type: "application/zip", lastModified: 0, size: content.byteLength, content };
}

it.each(["ZIP", "loose files", "local reference"])(
  "keeps both Swagger routes that share a Path Item in %s",
  async (source) => {
    const servicePath = "services/example/example.service.cip.yaml";
    seedWorkspace({
      [servicePath]: "id: example\nname: Example\ncontent: { integrationSystemType: EXTERNAL }",
    });
    const pathItem = { get: { responses: { "200": { description: "OK", schema: { type: "string" } } } } };
    const external = source !== "local reference";
    const document = JSON.stringify({
      swagger: "2.0", info: { title: "Customers", version: "2.0.0" },
      paths: {
        "/customers": external ? { $ref: "./list.json" } : pathItem,
        "/partners": { $ref: external ? "./list.json" : "#/paths/~1customers" },
      },
    });
    const entries = { "customers.json": document, "list.json": JSON.stringify(pathItem) };
    const files = source === "ZIP" ? [await zipFile("customers.zip", entries)] : [
      serializedFile("customers.json", document),
      ...(external ? [serializedFile("list.json", entries["list.json"])] : []),
    ];
    const uri = workspaceUri(servicePath);

    const result = await postImportGroup(uri, { systemId: "example", name: "Group", files });

    expect(result.errorMessage).toBeUndefined();
    const operations = await getOperations(uri, "example-Group-2.0.0");
    expect(operations.map(({ path }) => path).sort()).toEqual(["/customers", "/partners"]);
  },
);

it.each([
  ["at root", JSON.stringify({ $id: "http://", title: "Metadata" })],
  ["under $defs", JSON.stringify({ $defs: { bad: { $id: "http://" } } })],
])("ignores an invalid $id %s in an unused ZIP attachment during OpenAPI 3.1 import", async (_label, metadata) => {
  const servicePath = "services/example/example.service.cip.yaml";
  seedWorkspace({
    [servicePath]: "id: example\nname: Example\ncontent: { integrationSystemType: EXTERNAL }",
  });
  const apiDoc = {
    openapi: "3.1.0",
    info: { title: "Orders", version: "1.0.0" },
    paths: {
      "/count": {
        get: {
          operationId: "getCount",
          responses: {
            "200": {
              description: "Count",
              content: { "application/json": { schema: { $ref: "#/components/schemas/Count" } } },
            },
          },
        },
      },
    },
    components: {
      schemas: { Count: { type: "integer" } },
    },
  };
  const archive = await zipFile("orders.zip", {
    "openapi.json": JSON.stringify(apiDoc),
    "metadata.json": metadata,
  });
  const uri = workspaceUri(servicePath);
  const result = await postImportGroup(uri, {
    systemId: "example",
    name: "Orders",
    files: [archive],
  });

  expect(result.errorMessage).toBeUndefined();
  expect(result.warningMessage).toBeUndefined();
  const info = await getOperationInfo(uri, "example-Orders-1.0.0-getCount");
  expect((info.responseSchemas as any)["200"]["application/json"]).toMatchObject({ type: "integer" });
});

it("reports the affected schema file when an OpenAPI 3.1 document references an attachment with an invalid $id", async () => {
  const servicePath = "services/example/example.service.cip.yaml";
  seedWorkspace({
    [servicePath]: "id: example\nname: Example\ncontent: { integrationSystemType: EXTERNAL }",
  });
  const apiDoc = {
    openapi: "3.1.0",
    info: { title: "Orders", version: "1.0.0" },
    paths: {
      "/meta": {
        get: {
          operationId: "getMeta",
          responses: {
            "200": {
              description: "Metadata",
              content: { "application/json": { schema: { $ref: "./metadata.json" } } },
            },
          },
        },
      },
    },
  };
  const archive = await zipFile("orders.zip", {
    "openapi.json": JSON.stringify(apiDoc),
    "metadata.json": JSON.stringify({ $id: "http://", type: "object" }),
  });
  const uri = workspaceUri(servicePath);
  const result = await postImportGroup(uri, {
    systemId: "example",
    name: "Orders",
    files: [archive],
  });

  expect(result.errorMessage).toContain("metadata.json");
});
