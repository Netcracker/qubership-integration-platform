import { getOperationInfo } from "../../../src/web/response/serviceApiRead";
import * as schemas from "../../../src/web/services/openApiSchemaResolver";
import { readFileSync } from "fs";
import * as path from "path";
import type { ExtensionContext } from "vscode";
import * as yaml from "yaml";
import { setApiFormat, workspace, workspaceTree, workspaceUri } from "../../fake-vscode";
import type { FrozenIds } from "../../helpers/freezeSourceIds";
import {
  errorMessagesShown,
  expectedServiceTree,
  fixtureFile,
  fixtureText,
  goldenTree,
  postImportGroup,
  resetImportWorkspace,
  serializedFile,
} from "../../helpers/importHarness";
import { seedServiceDocument } from "../../helpers/seedServiceDocument";
import { getApiResponse } from "../../../src/web/response/apiRouter";

// The seeded service and the frozen prefix are this protocol's own: the goldens are imported into
// one catalog in parallel at level 3, so a shared source or environment id would collide.
const SERVICE_ID = "0ae10000-0000-4000-8000-000000000000";
const ID_PREFIX = "0ae1d0c5";

const GROUP_NAME = "orders";
const GROUP_ID = `${SERVICE_ID}-${GROUP_NAME}`;
const SPECIFICATION_ID = `${GROUP_ID}-1.0.0`;
const SERVICE_DIR = `services/${SERVICE_ID}`;

const GOLDEN_DIR = path.join(__dirname, "../../../src/web/test/golden/import/openapi");

const DOCUMENT = "orders-openapi.yaml";

describe("the OpenAPI import", () => {
  let frozen: FrozenIds;

  beforeEach(() => {
    frozen = resetImportWorkspace(ID_PREFIX);
  });

  afterEach(() => {
    frozen.restore();
  });

  test.each(["request", "response"])("keeps a Swagger %s property named $ref", async (side) => {
    const file = seedServiceDocument({ id: SERVICE_ID });
    const schema = { type: "object", properties: { $ref: { type: "string" } } };
    const post = {
      operationId: "save",
      parameters: side === "request" ? [{ name: "body", in: "body", schema }] : [],
      responses: { "200": { description: "OK", schema: side === "response" ? schema : undefined } },
    };
    const source = { swagger: "2.0", info: { title: "Refs", version: "1.0" }, paths: { "/refs": { post } } };
    const result = await postImportGroup(file, {
      systemId: SERVICE_ID,
      name: GROUP_NAME,
      files: [serializedFile("swagger.json", JSON.stringify(source))],
    });
    expect(result.errorMessage).toBeUndefined();
    const tree = workspaceTree();
    const model = yaml.parse(tree[Object.keys(tree).find(key => key.endsWith(".api.cip.yaml"))!]);
    const info = await getOperationInfo(file, model.content.operations[0].id);
    expect(JSON.stringify(side === "request" ? info.requestSchema : info.responseSchemas)).toContain('"$ref":{"type":"string"}');
  });

  test("reads groups once during preparation and checks again before writing", async () => {
    const file = seedServiceDocument({ id: SERVICE_ID });
    const read = jest.spyOn(workspace.fs, "readDirectory");
    try {
      const result = await postImportGroup(file, {
        systemId: SERVICE_ID,
        name: GROUP_NAME,
        files: [fixtureFile(DOCUMENT)],
      });
      expect(result.errorMessage).toBeUndefined();
      expect(read.mock.calls.filter(([uri]) => uri.path.endsWith(SERVICE_DIR))).toHaveLength(2);
    } finally {
      read.mockRestore();
    }
  });

  test("expands body schemas only when the editor opens an operation", async () => {
    const expand = jest.spyOn(schemas, "expandSchema");
    try {
      const file = seedServiceDocument({ id: SERVICE_ID });
      const result = await postImportGroup(file, {
        systemId: SERVICE_ID,
        name: GROUP_NAME,
        files: [fixtureFile(DOCUMENT)],
      });
      expect(result.errorMessage).toBeUndefined();
      expect(expand).not.toHaveBeenCalled();
      const info = await getApiResponse(
        { type: "getOperationInfo", requestId: "details", payload: `${SPECIFICATION_ID}-listOrders` },
        file,
      );
      expect(info.responseSchemas["200"]["application/json"].type).toBe("array");
      expect(expand).toHaveBeenCalled();
    } finally {
      expand.mockRestore();
    }
  });

  test.each(["api", "legacy"].flatMap(format =>
    ["cycle", "response", "requestBody"].map(kind => ({ format, kind })),
  ))("checks a broken $kind reference before writing $format files", async ({ format, kind }) => {
    setApiFormat(format);
    const file = seedServiceDocument({ id: SERVICE_ID });
    const before = workspaceTree();
    const ref = { $ref: "#/components/schemas/Order" };
    const response = kind === "response"
      ? { $ref: "#/components/responses/missing" }
      : { description: "Order", content: { "application/json": { schema: ref } } };
    const post = {
      requestBody: kind === "requestBody" ? { $ref: "#/components/requestBodies/missing" } : undefined,
      responses: { "200": response },
    };
    const definition = {
      openapi: "3.0.3",
      info: { title: "Orders", version: "1.0.0" },
      paths: { "/orders": { post } },
      components: { schemas: { Order: kind === "cycle" ? ref : { type: "string" } } },
    };
    const result = await postImportGroup(file, {
      systemId: SERVICE_ID,
      name: GROUP_NAME,
      files: [serializedFile("orders.json", JSON.stringify(definition))],
    });
    expect(result.errorMessage).toMatch(/reference/i);
    expect(workspaceTree()).toEqual(before);
  });

  test("imports two independent OpenAPI versions together", async () => {
    const serviceFile = seedServiceDocument({ id: SERVICE_ID });
    const source = fixtureText(DOCUMENT);
    const result = await postImportGroup(serviceFile, {
      systemId: SERVICE_ID,
      name: GROUP_NAME,
      files: [
        serializedFile(DOCUMENT, source),
        serializedFile("orders-v2.yaml", source.replace("1.0.0", "2.0.0")),
      ],
    });

    expect(result.warningMessage).toBeUndefined();
    expect(errorMessagesShown()).toEqual([]);
    const versions = Object.entries(workspaceTree())
      .filter(([name]) => name.endsWith(".api.cip.yaml"))
      .map(([, document]) => yaml.parse(document).content.version);
    expect(versions.sort()).toEqual(["1.0.0", "2.0.0"]);
    const resources = Object.keys(workspaceTree()).filter(
      (name) => name.endsWith(".yaml") && name.includes("/resources/"),
    );
    expect(resources.sort()).toEqual([
      `${SERVICE_DIR}/resources/source-${GROUP_ID}-1.0.0/${DOCUMENT}`,
      `${SERVICE_DIR}/resources/source-${GROUP_ID}-2.0.0/orders-v2.yaml`,
    ]);
  });

  test("keeps a referenced version and shared schemas when saving loose OpenAPI files", async () => {
    const file = seedServiceDocument({ id: SERVICE_ID });
    const version = (version: string, ref: string) =>
      serializedFile(
        `orders-${version}.json`,
        JSON.stringify({
          openapi: "3.1.0",
          info: { title: "Orders", version },
          paths: {
            "/orders": {
              get: {
                operationId: "listOrders",
                responses: {
                  "200": { description: "Orders", content: { "application/json": { schema: { $ref: ref } } } },
                },
              },
            },
          },
          components: { schemas: { Order: { type: "object", properties: { id: { $ref: "./id.yaml" } } } } },
        }),
      );
    const result = await postImportGroup(file, {
      systemId: SERVICE_ID,
      name: GROUP_NAME,
      files: [
        version("1.0.0", "#/components/schemas/Order"),
        version("2.0.0", "./orders-1.0.0.json#/components/schemas/Order"),
        serializedFile("id.yaml", "type: integer"),
      ],
    });
    expect(result.errorMessage).toBeUndefined();
    for (const version of ["1.0.0", "2.0.0"]) {
      const id = `${GROUP_ID}-${version}`;
      const api = yaml.parse(workspaceTree()[`${SERVICE_DIR}/${id}.api.cip.yaml`]);
      const names = api.content.specifications.map((entry: { name: string }) => entry.name);
      expect(names).toEqual(
        version === "1.0.0"
          ? ["orders-1.0.0.json", "id.yaml"]
          : ["orders-1.0.0.json", "orders-2.0.0.json", "id.yaml"],
      );
      const info = await getApiResponse(
        {
          type: "getOperationInfo",
          requestId: id,
          payload: api.content.operations[0].id,
        },
        file,
      );
      expect(info.responseSchemas["200"]["application/json"].properties.id).toBeDefined();
    }
  });

  test.each([
    { rootServer: "https://orders.example.test", expected: ["https://orders.example.test"] },
    { rootServer: undefined, expected: [] },
  ])("uses the OpenAPI root's servers ($rootServer)", async ({ rootServer, expected }) => {
    const serviceFile = seedServiceDocument({ id: SERVICE_ID });
    const directory = path.resolve(
      __dirname,
      "../../../../schemas/src/test/resources/conformance/openapi31-linked-documents",
    );
    const source = (name: string, server?: string) => {
      const text = readFileSync(path.join(directory, name), "utf8");
      return serializedFile(name, server
        ? text.replace(/^paths:/m, `servers:\n  - url: ${server}\npaths:`)
        : text);
    };
    const result = await postImportGroup(serviceFile, {
      systemId: SERVICE_ID,
      name: GROUP_NAME,
      files: [source("shared.yaml", "https://shared.example.test"), source("source.input.yaml", rootServer)],
    });

    expect(result.warningMessage).toBeUndefined();
    expect(errorMessagesShown()).toEqual([]);
    const tree = workspaceTree();
    const api = yaml.parse(tree[`${SERVICE_DIR}/${SPECIFICATION_ID}.api.cip.yaml`]);
    expect(api.content.specifications.find((file: { isRoot: boolean }) => file.isRoot).name)
      .toBe("source.input.yaml");
    expect(api.content.operations).toEqual([expect.objectContaining({ name: "readOrder" })]);
    const service = yaml.parse(tree[`${SERVICE_DIR}/${SERVICE_ID}.service.cip.yaml`]);
    const environments = service.content.environments ?? [];
    expect(environments.map(({ address }: { address: string }) => address)).toEqual(expected);
    expect(service.content.activeEnvironmentId).toBe(environments[0]?.id);
  });

  test("reopens nested schemas with the same filename after importing a group and a version", async () => {
    const serviceFile = seedServiceDocument({ id: SERVICE_ID });
    const files = (version: string, quantity: string) => [
      serializedFile("orders.openapi.json", JSON.stringify({
        openapi: "3.0.3",
        info: { title: "Orders", version },
        paths: {
          "/orders": {
            post: {
              operationId: "createOrderFromFolder",
              requestBody: {
                content: {
                  "application/json": {
                    schema: {
                      type: "object",
                      properties: {
                        quantity: { $ref: "./types/code.yaml" },
                        status: { $ref: "./alternatives/code.yaml" },
                      },
                    },
                  },
                },
              },
              responses: { "201": { description: "Order created" } },
            },
          },
        },
      })),
      serializedFile("types/code.yaml", `type: ${quantity}\n`),
      serializedFile("alternatives/code.yaml", "type: string\n"),
    ];

    const group = await postImportGroup(serviceFile, {
      systemId: SERVICE_ID,
      name: GROUP_NAME,
      files: files("1.0.0", "integer"),
    });
    const version = await getApiResponse({
      type: "importSpecification",
      requestId: "add-version",
      payload: {
        systemId: SERVICE_ID,
        specificationGroupId: group.specificationGroupId,
        files: files("2.0.0", "number"),
      },
    }, serviceFile, {} as ExtensionContext);

    expect(group.warningMessage).toBeUndefined();
    expect(version.warningMessage).toBeUndefined();
    const readQuantityAndStatus = async (version: string) => {
      const apiId = `${GROUP_ID}-${version}`;
      const [operation] = await getApiResponse({
        type: "getOperations", requestId: version, payload: apiId,
      }, serviceFile);
      const operationInfo = await getApiResponse({
        type: "getOperationInfo", requestId: version, payload: operation.id,
      }, serviceFile);
      const schema = operationInfo.requestSchema["application/json"];
      const properties = operationInfo.specification.requestBody.content["application/json"].schema.properties;
      expect(properties.quantity.$ref).toBe("#/components/schemas/code");
      expect(properties.status.$ref).toBe("#/components/schemas/code_1");
      const typeFor = (property: string) => {
        const definition = schema.properties[property].$ref.split("/").at(-1);
        expect(properties[property].$ref).toBe(`#/components/schemas/${definition}`);
        return schema.definitions[definition].type;
      };
      return { quantity: typeFor("quantity"), status: typeFor("status") };
    };

    await expect(readQuantityAndStatus("1.0.0")).resolves.toMatchObject({
      quantity: "integer",
      status: "string",
    });
    await expect(readQuantityAndStatus("2.0.0")).resolves.toMatchObject({
      quantity: "number",
      status: "string",
    });
  });

  test("copies an OpenAPI source with its UTF-8 byte order mark", async () => {
    const serviceFile = seedServiceDocument({ id: SERVICE_ID });
    const file = serializedFile(DOCUMENT, "\uFEFF" + fixtureText(DOCUMENT));

    const result = await postImportGroup(serviceFile, {
      systemId: SERVICE_ID,
      name: GROUP_NAME,
      files: [file],
    });

    expect(result.warningMessage).toBeUndefined();
    const saved = Object.keys(workspaceTree()).find((path) => path.endsWith(`/${DOCUMENT}`));
    expect(saved).toBeDefined();
    expect(await workspace.fs.readFile(workspaceUri(saved!))).toEqual(new Uint8Array(file.content));
  });

  test("writes the golden tree for an OpenAPI document", async () => {
    const serviceFileUri = seedServiceDocument({ id: SERVICE_ID });

    const result = await getApiResponse(
      {
        type: "importSpecificationGroup",
        payload: {
          systemId: SERVICE_ID,
          name: GROUP_NAME,
          files: [fixtureFile(DOCUMENT, "application/yaml")],
        },
      } as any,
      serviceFileUri,
      {} as ExtensionContext,
    );

    expect(result).toEqual({
      id: `${ID_PREFIX}-0000-4000-8000-000000000001`,
      specificationGroupId: GROUP_ID,
      done: true,
    });
    // A fully successful import shows the user nothing, so a regression that turns a logged failure
    // into a dialog changes no byte on disk and would otherwise pass.
    expect(errorMessagesShown()).toEqual([]);

    // The written documents, read ahead of the byte comparison: a changed operation then fails here,
    // naming the operation, rather than inside a whole-tree diff.
    const tree = workspaceTree();
    const specification = yaml.parse(
      tree[`${SERVICE_DIR}/${SPECIFICATION_ID}.api.cip.yaml`],
    );
    expect(
      specification.content.operations.map((operation: any) => [
        operation.name,
        operation.method,
        operation.path,
      ]),
    ).toEqual([
      ["listOrders", "get", "/orders"],
      ["createOrder", "post", "/orders"],
      ["getOrder", "get", "/orders/{orderId}"],
    ]);

    // The environment the `servers` entry produced, which is what sets this golden apart from the
    // GraphQL one.
    const service = yaml.parse(tree[`${SERVICE_DIR}/${SERVICE_ID}.service.cip.yaml`]);
    expect(service.content.environments).toHaveLength(1);
    expect(service.content.environments[0].address).toBe("http://orders.qip.test/api/v1");
    expect(service.content.environments[0].name).toBe("Orders test stand");
    expect(service.content.activeEnvironmentId).toBe(
      `${ID_PREFIX}-0000-4000-8000-000000000003`,
    );

    const golden = goldenTree(GOLDEN_DIR);
    expect(tree).toEqual(expectedServiceTree(SERVICE_DIR, golden));

    expect(golden[`resources/source-${SPECIFICATION_ID}/${DOCUMENT}`]).toBe(
      fixtureText(DOCUMENT),
    );

    expect(frozen.issued).toHaveLength(3);
  });

  test("includes Path Item parameters in the derived request schema", async () => {
    const serviceFile = seedServiceDocument({ id: SERVICE_ID });
    const spec = yaml.stringify({
      openapi: "3.0.3",
      info: { title: "Orders API", version: "1.0.0" },
      paths: {
        "/orders/{orderId}": {
          parameters: [
            { name: "orderId", in: "path", required: true, schema: { type: "string" } },
            { name: "X-Trace-Id", in: "header", schema: { type: "string" } },
          ],
          get: {
            operationId: "getOrder",
            parameters: [
              { name: "expand", in: "query", schema: { type: "boolean" } },
            ],
            responses: { "200": { description: "OK" } },
          },
        },
      },
    });

    const result = await postImportGroup(serviceFile, {
      systemId: SERVICE_ID,
      name: GROUP_NAME,
      files: [serializedFile("orders.yaml", spec)],
    });
    expect(result.warningMessage).toBeUndefined();

    const apiId = `${GROUP_ID}-1.0.0`;
    const [operation] = await getApiResponse({
      type: "getOperations", requestId: "ops", payload: apiId,
    }, serviceFile);
    const operationInfo = await getApiResponse({
      type: "getOperationInfo", requestId: "info", payload: operation.id,
    }, serviceFile);

    expect(operationInfo.requestSchema.parameters.map((param: any) => param.name)).toEqual([
      "expand",
      "orderId",
      "X-Trace-Id",
    ]);
  });
});
