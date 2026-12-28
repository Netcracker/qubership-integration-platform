import { parse } from "yaml";
import { workspaceTree } from "../../fake-vscode";
import { postImportGroup, resetImportWorkspace, serializedFile } from "../../helpers/importHarness";
import { seedServiceDocument } from "../../helpers/seedServiceDocument";
import { getApiResponse } from "../../../src/web/response/apiRouter";

function source(level: "path" | "operation", collectionFormat?: "csv" | "multi"): string {
  const operation = { operationId: "findOrders", responses: {"200": {description: "Orders"}} };
  const parameters = [{name: "ids", in: "query", type: "array", items: {type: "integer", format: "int64"}, collectionFormat}];
  return JSON.stringify({
    swagger: "2.0", info: {title: "Orders", version: "1.0.0"},
    paths: { "/orders": level === "path" ? {parameters, get: operation} : {get: {...operation, parameters}} },
  });
}

test.each([
  ["path", "csv"], ["operation", "csv"], ["path", "multi"], ["operation", undefined],
] as const)("reads Swagger array at %s with %s", async (level, collectionFormat) => {
  const freeze = resetImportWorkspace("0ae1d0c5");
  try {
    const id = "0ae10000-0000-4000-8000-000000000000";
    const serviceFile = seedServiceDocument({ id });
    const data = source(level, collectionFormat);
    const result = await postImportGroup(serviceFile, {
      systemId: id, name: "orders", files: [serializedFile("orders.json", data)],
    });
    const [apiPath] = Object.keys(workspaceTree()).filter(name => /\.(api|specification)\.cip\.yaml$/.test(name));
    expect(apiPath).toBeDefined();
    const [operation] = parse(workspaceTree()[apiPath]).content.operations;
    const info = await getApiResponse({
      type: "getOperationInfo",
      requestId: "array-query",
      payload: operation.id,
    } as any, serviceFile, {} as any);
    expect(info.specification.parameters).toEqual([
      expect.objectContaining({
        in: "query",
        name: "ids",
        schema: { type: "array", items: { type: "integer", format: "int64" } },
        style: "form",
        explode: collectionFormat === "multi",
      }),
    ]);
    expect(result.done).toBe(true);
  } finally {
    freeze.restore();
  }
});

test.each(["path", "operation"])("keeps the item schema of a Swagger array body declared on the %s", async (level) => {
  const freeze = resetImportWorkspace("0ae1d0c5");
  try {
    const id = "0ae10000-0000-4000-8000-000000000000";
    const serviceFile = seedServiceDocument({ id });
    const post = { operationId: "addPets", responses: { "200": { description: "Added" } } };
    const parameters = [{ in: "body", name: "pets", schema: { type: "array", items: { $ref: "#/definitions/Pet" } } }];
    const data = JSON.stringify({
      swagger: "2.0", info: { title: "Pets", version: "1.0" },
      paths: { "/pets": level === "path" ? { parameters, post } : { post: { ...post, parameters } } },
      definitions: { Pet: { type: "object", properties: { name: { type: "string" } }, required: ["name"] } },
    });
    const result = await postImportGroup(serviceFile, {
      systemId: id, name: "pets", files: [serializedFile("pets.json", data)],
    });
    expect(result.done).toBe(true);
    const [apiPath] = Object.keys(workspaceTree()).filter(name => name.endsWith(".api.cip.yaml"));
    const [operation] = parse(workspaceTree()[apiPath]).content.operations;
    const info = await getApiResponse({
      type: "getOperationInfo",
      requestId: "array-body",
      payload: operation.id,
    } as any, serviceFile, {} as any);
    expect(info.requestSchema["application/json"]).toMatchObject({
      type: "array",
      items: { type: "object", properties: { name: { type: "string" } }, required: ["name"] },
    });
  } finally {
    freeze.restore();
  }
});
