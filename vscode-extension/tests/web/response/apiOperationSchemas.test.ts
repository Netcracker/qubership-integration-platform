import Ajv from "ajv";
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { parse, stringify } from "yaml";
import { getOperationInfo, getOperations, getSpecificationModelSource } from "../../../src/web/response/serviceApiRead";
import { seedWorkspace, workspace, workspaceTree, workspaceUri } from "../../fake-vscode";
import { errorMessagesShown, fixtureText, postImportGroup, resetImportWorkspace, serializedFile } from "../../helpers/importHarness";
import { seedServiceDocument } from "../../helpers/seedServiceDocument";

const SERVICE = "43700000-0000-4000-8000-000000000000";
const BASE = `services/${SERVICE}`;

function seedGraphqlOperation(
  content: Record<string, unknown>,
  typed: boolean,
  explicitQuery = false,
) {
  const source = {
    [`${BASE}/resources/source-customers/schema.graphql`]: `${explicitQuery ? "schema { query: Query }\n" : ""}type Query {
  "A lookup."
  customer(id: ID!): String
}
type Mutation {
  customer(id: ID!): Int
}
`,
  };
  const metadata = typed
    ? {
        specificationType: "graphql",
        specifications: [
          { filePath: "source-customers/schema.graphql", isRoot: true },
        ],
      }
    : {
        parentId: "customers-group",
        specificationSources: [
          { fileName: "source-customers/schema.graphql", mainSource: true },
        ],
      };

  seedWorkspace({
    ...source,
    [`${BASE}/customers.${typed ? "api" : "specification"}.cip.yaml`]:
      stringify({
        id: "customers",
        name: "Customers 1.0",
        content: {
          ...metadata,
          operations: [{ id: "lookup", name: "customer", ...content }],
        },
      }),
  });
}

describe("operation details from existing API documents", () => {
  let ids: ReturnType<typeof resetImportWorkspace>;
  let service: ReturnType<typeof workspaceUri>;

  beforeEach(() => {
    ids = resetImportWorkspace("f7afe000");
    service = seedServiceDocument({ id: SERVICE });
  });

  afterEach(() => ids.restore());

  test.each(["operation", "operationList"])("reports a misspelled API operation list at content.%s", async (field) => {
    seedWorkspace({
      [`${BASE}/orders.api.cip.yaml`]: stringify({
        id: "orders",
        name: "Orders",
        content: { specificationType: "openapi", specifications: [], [field]: [{ id: "list-orders" }] },
      }),
    });

    await expect(getOperations(service, "orders")).rejects.toThrow(
      `Unexpected field "content.${field}" in "orders.api.cip.yaml"`,
    );
  });

  test.each(["operations:", "operations: null"])("rejects a null operation list written as %s", async (field) => {
    seedWorkspace({
      [`${BASE}/orders.api.cip.yaml`]: `id: orders
name: Orders
content:
  specificationType: openapi
  ${field}
`,
    });

    await expect(getOperations(service, "orders")).rejects.toThrow(
      'Field "content.operations" in "orders.api.cip.yaml" must be a list of operations',
    );
  });

  test("reports the YAML error for the identified version source", async () => {
    seedGraphqlOperation({ type: "graphql", operationType: "query" }, true);
    seedWorkspace({ [`${BASE}/customers.api.cip.yaml`]: "[" });

    await expect(getSpecificationModelSource("customers")).rejects.toThrow(
      'Cannot read API version document "customers.api.cip.yaml". Failed to parse content: not valid JSON or YAML',
    );
  });

  test.each([
    { variant: "unlisted file", reference: "./details.yaml", listed: false },
    { variant: "listed file", reference: "./details.yaml", listed: true },
    { variant: "local body", reference: "#/components/requestBodies/Details", listed: false },
    { variant: "local schema", reference: "#/components/schemas/Details", listed: false },
  ])("isolates a missing OpenAPI $variant to its operation", async ({ variant, reference, listed }) => {
    const source = stringify({
      openapi: "3.1.0",
      info: { title: "Orders", version: "1.0.0" },
      paths: {
        "/orders": {
          get: { responses: { "200": {
            description: "Order number",
            content: { "application/json": { schema: { type: "string" } } },
          } } },
          post: variant === "local body" ? {
            requestBody: { $ref: reference },
            responses: { "204": { description: "Order created" } },
          } : { responses: { "200": {
            description: "Order details",
            content: { "application/json": { schema: { $ref: reference } } },
          } } },
        },
      },
    });
    seedWorkspace({
      [`${BASE}/orders.api.cip.yaml`]: stringify({
        id: "orders",
        name: "Orders",
        content: {
          specificationType: "openapi",
          specifications: [
            { filePath: "source-orders/openapi.yaml", isRoot: true },
            ...(listed ? [{ filePath: "source-orders/details.yaml" }] : []),
          ],
          operations: [
            { id: "list-orders", type: "openapi", path: "/orders", method: "get" },
            { id: "create-order", type: "openapi", path: "/orders", method: "post" },
          ],
        },
      }),
      [`${BASE}/resources/source-orders/openapi.yaml`]: source,
    });

    await expect(getOperationInfo(service, "list-orders")).resolves.toMatchObject({
      responseSchemas: { "200": { "application/json": { type: "string" } } },
    });
    await expect(getOperationInfo(service, "create-order")).rejects.toThrow("create-order");
    await expect(getOperationInfo(service, "create-order")).rejects.toThrow(reference.replace("./", ""));
  });

  test.each(["$defs", "properties"])("reads a directly referenced child in %s without the parent reference", async (container) => {
    const child = "#/components/schemas/Details/" + container + "/Code";
    const response = (operationId: string, schema: object) => ({
      operationId,
      responses: { "200": {
        description: "Order",
        content: { "application/json": { schema } },
      } },
    });
    const source = {
      openapi: "3.1.0",
      info: { title: "Orders", version: "1.0.0" },
      paths: { "/orders": {
        get: response("listOrders", { allOf: [{ $ref: child }, { $ref: "./available.yaml#/Code" }] }),
        post: response("createOrder", { $ref: "#/components/schemas/Details" }),
      } },
      components: { schemas: { Details: {
        $ref: "./details.yaml#/Order",
        [container]: { Code: { type: "string" } },
      } } },
    };
    const imported = await postImportGroup(service, {
      systemId: SERVICE,
      name: "Orders",
      files: [
        serializedFile("orders.yaml", stringify(source)),
        serializedFile("available.yaml", "Code: {type: string, pattern: '^ORD-'}"),
        serializedFile("details.yaml", "Order: {type: string}"),
      ],
    });
    expect(errorMessagesShown()).toEqual([]);
    expect(imported.warningMessage).toBeUndefined();
    const api = parse(Object.entries(workspaceTree()).find(([path]) => path.endsWith(".api.cip.yaml"))![1]);
    const operations = await getOperations(service, api.id);
    const list = operations.find(({ name }) => name === "listOrders")!;
    const create = operations.find(({ name }) => name === "createOrder")!;
    const before = await getOperationInfo(service, list.id);
    const schema = (before.responseSchemas["200"] as Record<string, object>)["application/json"];
    const validate = new Ajv({ strict: false }).compile(schema);
    expect(validate("ORD-1")).toBe(true);
    expect(validate("invalid")).toBe(false);
    await expect(getOperationInfo(service, create.id)).resolves.toMatchObject({ id: create.id });

    const dependency = api.content.specifications.find(({ filePath }: { filePath: string }) =>
      filePath.endsWith("/details.yaml"));
    await workspace.fs.delete(workspaceUri(`${BASE}/resources/${dependency.filePath}`));
    await expect(getOperationInfo(service, list.id)).resolves.toEqual(before);
    await expect(getOperationInfo(service, create.id)).rejects.toThrow(new RegExp(`${create.id}.*details\\.yaml`));
  });

  test.each([
    { name: "a reusable parameter in the root", reference: "#/components/parameters/GetLimit", externalPath: false },
    { name: "a standalone parameter file", reference: "get-limit.yaml", externalPath: false },
    { name: "a path item with inherited parameters", reference: "get-limit.yaml", externalPath: true },
  ])("reopens a selected operation that overrides $name", async ({ reference, externalPath }) => {
    const getLimit = { name: "limit", in: "query", schema: { type: "integer", minimum: 1 } };
    const pathLevel = [{ $ref: "inherited-parameter.yaml" }];
    const response = { responses: { "200": { description: "OK" } } };
    const doc = {
      openapi: "3.0.3", info: { title: "Orders", version: "1.0.0" },
      paths: { "/orders": {
        ...(externalPath ? { $ref: "orders-path.yaml" } : { parameters: pathLevel, post: response }),
        get: { ...response, parameters: [{ $ref: reference }] },
      } },
      components: { parameters: { GetLimit: getLimit } },
    };
    const imported = await postImportGroup(service, {
      systemId: SERVICE, name: "Orders",
      files: [
        serializedFile("orders.yaml", stringify(doc)),
        serializedFile("inherited-parameter.yaml", stringify({
          name: "limit", in: "query", schema: { $ref: "inherited.yaml" },
        })),
        serializedFile("inherited.yaml", "type: integer\nminimum: 3"),
        ...(reference === "get-limit.yaml" ? [serializedFile(reference, stringify(getLimit))] : []),
        ...(externalPath ? [serializedFile("orders-path.yaml", stringify({ parameters: pathLevel, post: response }))] : []),
      ],
    });
    expect(imported.errorMessage).toBeUndefined();
    const api = parse(Object.entries(workspaceTree()).find(([file]) => file.endsWith(".api.cip.yaml"))![1]);
    const operations = await getOperations(service, api.id);
    const get = operations.find(({ method }) => method.toLowerCase() === "get")!;
    const post = operations.find(({ method }) => method.toLowerCase() === "post")!;
    const dependency = api.content.specifications.find(({ filePath }: { filePath: string }) =>
      filePath.endsWith("/inherited.yaml"));

    const effectiveParameter = expect.objectContaining({ name: "limit", schema: { type: "integer", minimum: 1 } });
    const checkSelected = async () => {
      const operation = await getOperationInfo(service, get.id);
      expect(operation.specification.parameters).toEqual([effectiveParameter]);
      expect(operation.requestSchema.parameters).toEqual([effectiveParameter]);
    };

    await checkSelected();
    await workspace.fs.delete(workspaceUri(`${BASE}/resources/${dependency.filePath}`));
    await checkSelected();
    await expect(getOperationInfo(service, post.id)).rejects.toThrow("inherited.yaml");
  });

  test.each(["3.0.3", "3.1.0"])("reopens a query parameter using a companion schema in OpenAPI %s", async (version) => {
    const parameter = { name: "limit", in: "query", schema: { $ref: "limit.yaml" } };
    const operation = { operationId: "listOrders", responses: { "200": { description: "OK" } } };
    const root = {
      openapi: version,
      info: { title: "Orders", version: "1.0.0" },
      paths: { "/orders": version === "3.0.3"
        ? { parameters: [parameter], get: operation }
        : { get: { ...operation, parameters: [parameter] } },
      },
    };
    const imported = await postImportGroup(service, {
      systemId: SERVICE,
      name: "Orders",
      files: [
        serializedFile("orders.yaml", stringify(root)),
        serializedFile("limit.yaml", "type: integer\nminimum: 3"),
      ],
    });
    expect(imported.errorMessage).toBeUndefined();
    const api = parse(Object.entries(workspaceTree()).find(([file]) => file.endsWith(".api.cip.yaml"))![1]);
    const [saved] = await getOperations(service, api.id);
    const details = await getOperationInfo(service, saved.id);

    for (const parameters of [details.specification.parameters, details.requestSchema.parameters]) {
      const [limit] = parameters as [{ name: string; schema: object }];
      expect(limit.name).toBe("limit");
      const validate = new Ajv({ strict: false }).compile(limit.schema);
      expect([validate(3), validate(2), validate("3")]).toEqual([true, false, false]);
    }
  });

  test.each(["channel", "alias", "message"])("reopens a multi-format payload through an AsyncAPI component %s", async (kind) => {
    const message = {
      payload: {
        schemaFormat: "application/schema+json;version=draft-07",
        schema: { type: "integer", minimum: 3 },
      },
    };
    const channel = {
      address: "orders",
      messages: { event: kind === "message" ? { $ref: "#/components/messages/OrderEvent" } : message },
    };
    const root = {
      asyncapi: "3.0.0",
      info: { title: "Orders", version: "1.0.0" },
      servers: { local: { host: "localhost:9092", protocol: "kafka" } },
      channels: { orders: { $ref: `#/components/channels/${kind === "alias" ? "Alias" : "Orders"}` } },
      operations: { publish: { action: "send", channel: { $ref: "#/channels/orders" } } },
      components: {
        channels: { Orders: channel, Alias: { $ref: "#/components/channels/Orders" } },
        messages: { OrderEvent: message },
      },
    };
    const imported = await postImportGroup(service, {
      systemId: SERVICE,
      name: "Orders",
      files: [serializedFile("orders.yaml", stringify(root, { aliasDuplicateObjects: false }))],
    });
    expect(imported.errorMessage).toBeUndefined();
    const api = parse(Object.entries(workspaceTree()).find(([file]) => file.endsWith(".api.cip.yaml"))![1]);
    const [saved] = await getOperations(service, api.id);
    expect(saved.name).toBe("publish");
    const details = await getOperationInfo(service, saved.id);
    const [payload] = Object.values(details.responseSchemas);
    const validate = new Ajv({ strict: false }).compile(payload as object);
    expect([validate(3), validate(2), validate("3")]).toEqual([true, false, false]);
  });

  test.each([
    ["missing fragment", "#/Details", 'Cannot resolve OpenAPI reference "#/Details" in "responses/nested.yaml"', ""],
    ["empty document", "./types.yaml", 'Referenced file "responses/types.yaml" is empty', ""],
    ["malformed document", "./types.yaml", 'OpenAPI source "responses/types.yaml", referenced by "responses/nested.yaml", is invalid JSON or YAML', "["],
  ])("reports the source path for an unresolved nested reference (%s)", async (_failure, reference, diagnostic, dependency) => {
    const source = `${BASE}/resources/source-orders`;
    seedWorkspace({
      [`${BASE}/orders.api.cip.yaml`]: stringify({
        id: "orders",
        name: "Orders",
        content: {
          specificationType: "openapi",
          specifications: [
            { filePath: "source-orders/openapi.yaml", isRoot: true },
            { filePath: "source-orders/responses/nested.yaml" },
            { filePath: "source-orders/responses/types.yaml" },
          ],
          operations: [{ id: "list-orders", type: "openapi", path: "/orders", method: "get" }],
        },
      }),
      [`${source}/openapi.yaml`]: stringify({
        openapi: "3.1.0",
        info: { title: "Orders", version: "1.0.0" },
        paths: { "/orders": { get: { responses: { "200": { $ref: "./responses/nested.yaml#/Orders" } } } } },
      }),
      [`${source}/responses/nested.yaml`]: stringify({ Orders: {
        description: "Orders",
        content: { "application/json": { schema: { $ref: reference } } },
      } }),
      [`${source}/responses/types.yaml`]: dependency,
    });
    await expect(getOperationInfo(service, "list-orders")).rejects.toThrow(
      `Cannot extract schemas from "source-orders/openapi.yaml" for operation list-orders: ${diagnostic}`,
    );
  });

  test.each(["missing", "empty"])("keeps a response schema with an unavailable example file (%s)", async (variant) => {
    const corpus = resolve(__dirname, "../../../../schemas/src/test/resources/conformance/openapi31-example-fragment");
    const sourceDirectory = `${BASE}/resources/source-orders`;
    seedWorkspace({
      [`${BASE}/orders.api.cip.yaml`]: stringify({
        id: "orders", name: "Orders",
        content: {
          specificationType: "openapi",
          specifications: [
            { filePath: "source-orders/orders.yaml", isRoot: true },
            { filePath: "source-orders/types.yaml" },
            { filePath: "source-orders/examples.yaml" },
          ],
          operations: [{ id: "list-orders", type: "openapi", path: "/orders", method: "get" }],
        },
      }),
      [`${sourceDirectory}/orders.yaml`]: readFileSync(resolve(corpus, "source.input.yaml"), "utf8"),
      [`${sourceDirectory}/types.yaml`]: readFileSync(resolve(corpus, "types.yaml"), "utf8"),
      ...(variant === "empty" ? { [`${sourceDirectory}/examples.yaml`]: "" } : {}),
    });
    await expect(getOperationInfo(service, "list-orders")).resolves.toMatchObject({
      responseSchemas: { "200": { "application/json": { type: "string", pattern: "^ORD-" } } },
    });
  });

  test("stores only the source for each imported GraphQL version", async () => {
    const imported = await postImportGroup(service, {
      systemId: SERVICE,
      name: "Customers",
      files: [
        serializedFile("customers-v1.0.0.graphql", "type Query { customer: String }"),
        serializedFile("customers-v2.0.0.graphql", "type Query { account: String }"),
      ],
    });
    expect(imported.warningMessage).toBeUndefined();
    const tree = workspaceTree();
    const sourcesByVersion = Object.fromEntries(Object.entries(tree)
      .filter(([path]) => path.endsWith(".api.cip.yaml"))
      .map(([, text]) => parse(text).content)
      .map(({ version, specifications }) => [version, specifications.map(({ filePath, isRoot }: { filePath: string; isRoot: boolean }) => ({
        name: filePath.slice(filePath.lastIndexOf("/") + 1), isRoot,
      }))]));
    expect(sourcesByVersion).toEqual({
      "1.0.0": [{ name: "customers-v1.0.0.graphql", isRoot: true }],
      "2.0.0": [{ name: "customers-v2.0.0.graphql", isRoot: true }],
    });
  });

  test("reads the GraphQL field from an existing API after removing another version's source", async () => {
    seedGraphqlOperation({ type: "graphql", operationType: "query" }, true);
    const apiPath = `${BASE}/customers.api.cip.yaml`;
    const otherSource = "source-customers/version-2.graphql";
    const resourcePath = `${BASE}/resources/${otherSource}`;
    const api = parse(workspaceTree()[apiPath]);
    api.content.specifications.unshift({ filePath: otherSource, isRoot: false });
    seedWorkspace({
      [apiPath]: stringify(api),
      [resourcePath]: "type Query { account: String }",
    });

    await workspace.fs.delete(workspaceUri(resourcePath));

    await expect(getOperationInfo(service, "lookup")).resolves.toMatchObject({
      specification: { operation: '"A lookup."\ncustomer(id: ID!): String' },
    });
  });

  test("reads a chain's operation when an unrelated service has invalid YAML", async () => {
    seedGraphqlOperation({ type: "graphql", operationType: "query" }, true);
    seedWorkspace({
      "services/draft/draft.service.cip.yaml": "name: [\n",
      "chains/caller/caller.chain.cip.yaml": "id: caller\nname: Caller\n",
    });

    await expect(getOperationInfo(workspaceUri("chains/caller/caller.chain.cip.yaml"), "lookup"))
      .resolves.toMatchObject({ id: "lookup", specification: { operation: '"A lookup."\ncustomer(id: ID!): String' } });
  });

  test.each(["api", "specification"])("skips a draft %s with an incomplete operation list", async (kind) => {
    seedWorkspace({
      [`${BASE}/a-draft.${kind}.cip.yaml`]: "id: draft\nname: Draft\ncontent:\n  operations: { id: incomplete }\n",
    });
    seedGraphqlOperation({ type: "graphql", operationType: "query" }, kind === "api");

    await expect(getOperationInfo(service, "lookup")).resolves.toMatchObject({ id: "lookup" });
  });

  test.each([
    [
      "catalog SDL formatting",
      {
        type: "graphql",
        operationType: "query",
        sdl: '"A lookup."\ncustomer(\nid: ID!): String',
      },
      true,
    ],
    ["optional SDL omitted", { type: "graphql", operationType: "query" }, true],
    ["legacy bare field path", { method: "query", path: "customer" }, false],
  ])(
    "resolves the GraphQL operation with %s",
    async (_name, operation, typed) => {
      seedGraphqlOperation(operation, typed);

      await expect(getOperationInfo(service, "lookup")).resolves.toEqual({
        id: "lookup",
        specification: { operation: '"A lookup."\ncustomer(id: ID!): String' },
        requestSchema: {},
        responseSchemas: {},
      });
    },
  );

  test("opens a historically saved field from a non-root Mutation type", async () => {
    const sdl = "customer(id: ID!): Int";
    seedGraphqlOperation({
      type: "graphql", operationType: "mutation", sdl, specification: { operation: sdl },
    }, true, true);

    await expect(getOperationInfo(service, "lookup")).resolves.toEqual({
      id: "lookup", specification: { operation: sdl }, requestSchema: {}, responseSchemas: {},
    });
  });

  test("keeps the historical SDL when the real root has a field with the same name", async () => {
    const sdl = "customer(id: ID!): Int";
    seedGraphqlOperation({
      type: "graphql", operationType: "mutation", sdl, specification: { operation: sdl },
    }, true);
    seedWorkspace({
      [`${BASE}/resources/source-customers/schema.graphql`]: `
        schema { query: Query, mutation: Updates }
        type Query { customer: Mutation }
        type Mutation { customer(id: ID!): Int }
        type Updates { customer(id: ID!): String }
      `,
    });

    await expect(getOperationInfo(service, "lookup")).resolves.toMatchObject({
      specification: { operation: sdl },
    });
  });

  test.each([
    ["an operation without saved SDL metadata", "customer(id: ID!): Int", undefined],
    ["a saved field absent from the source", "customer(id: ID!): Boolean", "customer(id: ID!): Boolean"],
  ])("rejects %s when it is not a root operation", async (_case, sdl, savedSdl) => {
    seedGraphqlOperation({
      type: "graphql", operationType: "mutation", sdl,
      ...(savedSdl !== undefined && { specification: { operation: savedSdl } }),
    }, true, true);
    await expect(getOperationInfo(service, "lookup")).rejects.toThrow(
      `Cannot extract schemas from "source-customers/schema.graphql" for operation lookup: No matching mutation field for ${sdl}`,
    );
  });

  test("exposes WSDL binding details and derives the XML body schemas", async () => {
    seedWorkspace({
      [`${BASE}/resources/source-orders/orders.wsdl`]:
        fixtureText("orders.wsdl"),
      [`${BASE}/resources/source-orders/orders-types.xsd`]:
        fixtureText("orders-types.xsd"),
      [`${BASE}/orders.api.cip.yaml`]: stringify({
        id: "orders",
        name: "Orders",
        content: {
          specificationType: "wsdl",
          specifications: [
            { filePath: "source-orders/orders.wsdl", isRoot: true },
            { filePath: "source-orders/orders-types.xsd", isRoot: false },
          ],
          operations: [
            {
              type: "wsdl",
              id: "create-order",
              name: "createOrder",
              protocol: "SOAP",
              binding: "OrdersBinding",
              bindingNamespace: "http://orders.qip.test/",
            },
          ],
        },
      }),
    });

    await expect(getOperationInfo(service, "create-order")).resolves.toMatchObject({
      id: "create-order",
      specification: { protocol: "SOAP", binding: "OrdersBinding", bindingNamespace: "http://orders.qip.test/" },
      requestSchema: {
        "application/xml": {
          properties: { createOrderRequest: expect.any(Object) },
        },
      },
      responseSchemas: {
        "200": {
          "application/xml": {
            properties: { createOrderResponse: expect.any(Object) },
          },
        },
      },
    });
  });

  test.each(["inventory.xsd", "accounts.xsd"])("reads a SOAP operation when unused %s cannot be opened", async (unused) => {
    const root = `${BASE}/resources/source-orders`;
    seedWorkspace({
      [`${root}/orders.wsdl`]: fixtureText("orders.wsdl"),
      [`${root}/orders-types.xsd`]: fixtureText("orders-types.xsd"),
      [`${root}/${unused}`]: '<schema xmlns="http://www.w3.org/2001/XMLSchema"/>',
      [`${BASE}/orders.api.cip.yaml`]: stringify({
        id: "orders", name: "Orders",
        content: {
          specificationType: "wsdl",
          specifications: [
            { filePath: "source-orders/orders.wsdl", isRoot: true },
            { filePath: "source-orders/orders-types.xsd" },
            { filePath: `source-orders/${unused}` },
          ],
          operations: [{
            id: "create-order", name: "createOrder", type: "wsdl", protocol: "SOAP", binding: "OrdersBinding",
          }],
        },
      }),
    });
    const read = workspace.fs.readFile.bind(workspace.fs);
    let inaccessible = unused;
    const provider = jest.spyOn(workspace.fs, "readFile").mockImplementation(async (uri) => {
      if (uri.path.endsWith("/" + inaccessible)) {
        throw Object.assign(new Error("Access denied"), { code: "NoPermissions" });
      }
      return read(uri);
    });
    try {
      await expect(getOperationInfo(service, "create-order")).resolves.toMatchObject({
        requestSchema: { "application/xml": { properties: { createOrderRequest: expect.any(Object) } } },
      });
      inaccessible = "orders-types.xsd";
      await expect(getOperationInfo(service, "create-order"))
        .rejects.toThrow('Cannot read WSDL dependency "source-orders/orders-types.xsd"');
    } finally {
      provider.mockRestore();
    }
  });
  test("returns the binding of the selected WSDL operation", async () => {
    const first = fixtureText("orders.wsdl");
    const secondBinding = first.match(/<wsdl:binding [\s\S]+?<\/wsdl:binding>/)![0]
      .replace("OrdersBinding", "OtherBinding");
    const secondPort = first.match(/<wsdl:port [\s\S]+?<\/wsdl:port>/)![0]
      .replace("OrdersPort", "OtherPort").replace("OrdersBinding", "OtherBinding");

    seedWorkspace({
      [`${BASE}/resources/source-orders/orders.wsdl`]: first
        .replace("</wsdl:binding>", `</wsdl:binding>\n${secondBinding}`)
        .replace("</wsdl:port>", `</wsdl:port>\n${secondPort}`),
      [`${BASE}/resources/source-orders/orders-types.xsd`]:
        fixtureText("orders-types.xsd"),
      [`${BASE}/orders.api.cip.yaml`]: stringify({
        id: "orders",
        name: "Orders",
        content: {
          specificationType: "wsdl",
          specifications: [
            { filePath: "source-orders/orders.wsdl", isRoot: true },
            { filePath: "source-orders/orders-types.xsd", isRoot: false },
          ],
          operations: ["OrdersBinding", "OtherBinding"].map((binding) => ({
            id: binding,
            type: "wsdl",
            name: "createOrder",
            protocol: "SOAP",
            binding,
          })),
        },
      }),
    });

    await expect(getOperationInfo(service, "OtherBinding")).resolves.toMatchObject({
      specification: { protocol: "SOAP", binding: "OtherBinding" },
    });
  });

  test.each([undefined, "payments"])("reads Protobuf details with javaPackage %s", async (javaPackage) => {
    seedWorkspace({
      [`${BASE}/resources/source-rpc/proto/payments.proto`]: `
        syntax = "proto3";
        package payments;
        import "../types/messages.proto";
        option java_package = "com.example";
        service PaymentService { rpc Pay (common.Payment) returns (common.Payment); }
      `,
      [`${BASE}/resources/source-rpc/types/messages.proto`]: `
        syntax = "proto3";
        package common;
        import "currency.proto";
        message Payment { Currency currency = 1; }
      `,
      [`${BASE}/resources/source-rpc/types/currency.proto`]: `
        syntax = "proto3";
        package common;
        message Currency { string code = 1; }
      `,
      [`${BASE}/rpc.api.cip.yaml`]: stringify({
        id: "rpc",
        name: "Payments",
        content: {
          specificationType: "protobuf",
          specifications: [
            { filePath: "source-rpc/types/messages.proto" },
            { filePath: "source-rpc/proto/payments.proto", isRoot: true },
            { filePath: "source-rpc/types/currency.proto" },
          ],
          operations: [{
            id: "pay",
            name: "PaymentService.Pay",
            type: "protobuf",
            rpcMethod: "Pay",
            service: "PaymentService",
            package: "payments",
            ...(javaPackage !== undefined && { javaPackage }),
          }],
        },
      }),
    });

    await expect(getOperations(service, "rpc")).resolves.toMatchObject([
      { id: "pay", path: "com.example.PaymentService", method: "Pay" },
    ]);
    await expect(getOperationInfo(service, "pay")).resolves.toMatchObject({
      specification: { "x-grpc": { servicePath: "com.example.PaymentService" } },
      requestSchema: {
        "application/json": {
          $ref: "#/definitions/common.Payment",
          definitions: {
            "common.Payment": { properties: { currency: { $ref: "#/definitions/common.Currency" } } },
            "common.Currency": { properties: { code: { type: "string" } } },
          },
        },
      },
    });
  });

  test("opens a historical Protobuf operation whose path starts with null", async () => {
    seedWorkspace({
      [`${BASE}/resources/source-payments/payments.proto`]:
        'syntax = "proto3"; message Payment { string id = 1; } ' +
        'service Payments { rpc Pay(Payment) returns (Payment); }',
      [`${BASE}/payments.api.cip.yaml`]: stringify({
        id: "payments",
        name: "Payments",
        content: {
          specificationType: "protobuf",
          specifications: [{ filePath: "source-payments/payments.proto", isRoot: true }],
          operations: [{
            id: "pay",
            name: "Payments.Pay",
            type: "protobuf",
            package: "null",
            javaPackage: "null",
            service: "Payments",
            rpcMethod: "Pay",
          }],
        },
      }),
    });

    await expect(getOperationInfo(service, "pay")).resolves.toMatchObject({
      requestSchema: { "application/json": { $ref: "#/definitions/Payment" } },
    });
  });

  test("rejects a replacement RPC with the same Java service path and method", async () => {
    const api = await postImportGroup(service, {
      systemId: SERVICE,
      name: "Payments",
      files: [serializedFile("payments.proto", `
        syntax = "proto3";
        package payments;
        option java_package = "com.example";
        message Payment { string id = 1; }
        service Payments { rpc Pay(Payment) returns (Payment); }
      `)],
    });
    expect(api.warningMessage).toBeUndefined();
    const saved = parse(Object.entries(workspaceTree()).find(([path]) => path.endsWith(".api.cip.yaml"))![1]);
    const [operation] = saved.content.operations;
    const [source] = saved.content.specifications;
    await expect(getOperationInfo(service, operation.id)).resolves.toMatchObject({
      requestSchema: { "application/json": { $ref: "#/definitions/payments.Payment" } },
    });
    seedWorkspace({
      [`${BASE}/resources/${source.filePath}`]: `
        syntax = "proto3";
        package replacement;
        option java_package = "com.example";
        message Payment { int32 priority = 1; }
        service Payments { rpc Pay(Payment) returns (Payment); }
      `,
    });

    await expect(getOperationInfo(service, operation.id)).rejects.toThrow("The operation was not found in the source");
  });

  test("preserves response schemas on legacy WSDL operations", async () => {
    const responseSchemas = {
      "200": { "application/soap+xml": { type: "object" } },
    };
    seedWorkspace({
      [`${BASE}/resources/source-legacy-orders/orders.wsdl`]:
        fixtureText("orders.wsdl"),
      [`${BASE}/legacy-orders.specification.cip.yaml`]: stringify({
        id: "legacy-orders",
        name: "Legacy orders",
        content: {
          specificationSources: [
            { fileName: "source-legacy-orders/orders.wsdl", mainSource: true },
          ],
          operations: [
            {
              id: "legacy-create",
              name: "createOrder",
              method: "POST",
              path: "",
              responseSchemas,
            },
          ],
        },
      }),
    });

    const info = await getOperationInfo(service, "legacy-create");
    expect(info).toMatchObject({
      id: "legacy-create",
      specification: {},
      requestSchema: {
        "application/xml": {
          properties: { createOrderRequest: expect.any(Object) },
        },
      },
    });
    expect(info.responseSchemas).toEqual(responseSchemas);
  });

  test("tells users to restore the source file and register it in content.specifications when missing", async () => {
    seedWorkspace({
      [`${BASE}/payments-v1.api.cip.yaml`]: stringify({
        id: "payments-v1",
        name: "Payments",
        content: {
          specificationType: "openapi",
          specifications: [],
          operations: [
            { id: "create-payment", name: "createPayment", type: "openapi", method: "POST", path: "/payments" },
          ],
        },
      }),
    });

    await expect(getOperationInfo(service, "create-payment")).rejects.toThrow(
      /Restore the source file under the service resources directory.*content\.specifications in payments-v1\.api\.cip\.yaml/,
    );
  });

  describe("AsyncAPI root resolution", () => {
    const asyncSource = (payloadType: "string" | "integer") => stringify({
      asyncapi: "2.6.0",
      info: { title: "Invoices", version: "1.0.0", "x-protocol": "kafka" },
      channels: {
        "billing.invoices": {
          publish: {
            operationId: "publishInvoice",
            message: {
              payload: { type: payloadType },
            },
          },
        },
      },
    });

    function seedAsyncApi(
      specifications: Array<{ filePath: string; isRoot?: boolean }>,
    ) {
      seedWorkspace({
        [`${BASE}/resources/source-async/invoices.yaml`]: asyncSource("string"),
        [`${BASE}/resources/source-async/adjustments.yaml`]: asyncSource("integer"),
        [`${BASE}/invoices.api.cip.yaml`]: stringify({
          id: "invoices-v1",
          name: "Invoices 1.0.0",
          content: {
            specificationType: "asyncapi",
            specifications,
            operations: [
              {
                id: "publish-invoice",
                name: "publishInvoice",
                type: "asyncapi",
                channel: "billing.invoices",
                method: "publish",
              },
            ],
          },
        }),
      });
    }

    test.each([
      [
        "invoices first",
        [
          { filePath: "source-async/invoices.yaml", isRoot: true },
          { filePath: "source-async/adjustments.yaml", isRoot: true },
        ],
      ],
      [
        "adjustments first",
        [
          { filePath: "source-async/adjustments.yaml", isRoot: true },
          { filePath: "source-async/invoices.yaml", isRoot: true },
        ],
      ],
    ])("rejects multi-source AsyncAPI with multiple marked roots (%s)", async (_label, specifications) => {
      seedAsyncApi(specifications);

      await expect(getOperationInfo(service, "publish-invoice")).rejects.toThrow(
        'API "invoices-v1" has multiple AsyncAPI roots. Mark only one source as the root.',
      );
    });

    test.each([
      [
        "invoices first",
        [
          { filePath: "source-async/invoices.yaml" },
          { filePath: "source-async/adjustments.yaml" },
        ],
      ],
      [
        "adjustments first",
        [
          { filePath: "source-async/adjustments.yaml" },
          { filePath: "source-async/invoices.yaml" },
        ],
      ],
    ])("rejects multi-source AsyncAPI with no marked root (%s)", async (_label, specifications) => {
      seedAsyncApi(specifications);

      await expect(getOperationInfo(service, "publish-invoice")).rejects.toThrow(
        'API "invoices-v1" has multiple AsyncAPI sources and no root. Mark one source as the root.',
      );
    });

    test.each([
      [
        "marked root first",
        [
          { filePath: "source-async/invoices.yaml", isRoot: true },
          { filePath: "source-async/adjustments.yaml", isRoot: false },
        ],
      ],
      [
        "marked root second",
        [
          { filePath: "source-async/adjustments.yaml", isRoot: false },
          { filePath: "source-async/invoices.yaml", isRoot: true },
        ],
      ],
    ])("resolves the single marked AsyncAPI root regardless of order (%s)", async (_label, specifications) => {
      seedAsyncApi(specifications);

      const info = await getOperationInfo(service, "publish-invoice");
      expect(Object.values(info.responseSchemas)).toContainEqual(
        expect.objectContaining({ type: "string" }),
      );
    });

    test("opens a Catalog API using the stored service transport", async () => {
      seedAsyncApi([{ filePath: "source-async/invoices.yaml", isRoot: true }]);
      const source = parse(asyncSource("string"));
      source.info["x-protocol"] = "amqp";
      source.servers = { kafka: { protocol: "kafka" }, amqp: { protocol: "amqp" } };
      seedWorkspace({
        [`${BASE}/${SERVICE}.service.cip.yaml`]: stringify({
          id: SERVICE,
          name: "Invoices",
          content: { integrationSystemType: "EXTERNAL", protocol: "KAFKA" },
        }),
        [`${BASE}/resources/source-async/invoices.yaml`]: stringify(source),
      });

      const info = await getOperationInfo(service, "publish-invoice");

      expect(info.specification).toEqual({ topic: "billing.invoices" });
    });

    test("infers the root for a single-source AsyncAPI without isRoot", async () => {
      seedAsyncApi([{ filePath: "source-async/invoices.yaml" }]);

      const info = await getOperationInfo(service, "publish-invoice");
      expect(Object.values(info.responseSchemas)).toContainEqual(
        expect.objectContaining({ type: "string" }),
      );
    });
  });

  test("enforces strict WSDL relative paths on typed APIs and rejects broken schemaLocation instead of falling back (F338)", async () => {
    const stringXsd = `<?xml version="1.0" encoding="UTF-8"?>
<xsd:schema xmlns:xsd="http://www.w3.org/2001/XMLSchema"
            targetNamespace="http://orders.qip.test/"
            elementFormDefault="qualified">
  <xsd:element name="Order" type="xsd:string"/>
</xsd:schema>`;
    const integerXsd = `<?xml version="1.0" encoding="UTF-8"?>
<xsd:schema xmlns:xsd="http://www.w3.org/2001/XMLSchema"
            targetNamespace="http://orders.qip.test/"
            elementFormDefault="qualified">
  <xsd:element name="Order" type="xsd:integer"/>
</xsd:schema>`;
    const makeWsdl = (schemaLocation: string) => `<?xml version="1.0" encoding="UTF-8"?>
<wsdl:definitions xmlns:wsdl="http://schemas.xmlsoap.org/wsdl/"
                  xmlns:soap="http://schemas.xmlsoap.org/wsdl/soap/"
                  xmlns:xsd="http://www.w3.org/2001/XMLSchema"
                  xmlns:tns="http://orders.qip.test/"
                  targetNamespace="http://orders.qip.test/">
  <wsdl:types>
    <xsd:schema targetNamespace="http://orders.qip.test/" elementFormDefault="qualified">
      <xsd:include schemaLocation="${schemaLocation}"/>
    </xsd:schema>
  </wsdl:types>
  <wsdl:message name="OrderReq"><wsdl:part name="body" element="tns:Order"/></wsdl:message>
  <wsdl:message name="OrderResp"><wsdl:part name="body" element="tns:Order"/></wsdl:message>
  <wsdl:portType name="OrdersPortType">
    <wsdl:operation name="GetOrder">
      <wsdl:input message="tns:OrderReq"/>
      <wsdl:output message="tns:OrderResp"/>
    </wsdl:operation>
  </wsdl:portType>
  <wsdl:binding name="OrdersBinding" type="tns:OrdersPortType">
    <soap:binding style="document" transport="http://schemas.xmlsoap.org/soap/http"/>
    <wsdl:operation name="GetOrder">
      <soap:operation soapAction="urn:GetOrder"/>
      <wsdl:input><soap:body use="literal"/></wsdl:input>
      <wsdl:output><soap:body use="literal"/></wsdl:output>
    </wsdl:operation>
  </wsdl:binding>
</wsdl:definitions>`;

    const seedSoap = (schemaLocation: string) =>
      seedWorkspace({
        [`${BASE}/resources/source-orders/orders.wsdl`]: makeWsdl(schemaLocation),
        [`${BASE}/resources/source-orders/types/order.xsd`]: stringXsd,
        [`${BASE}/resources/source-orders/examples/order.xsd`]: integerXsd,
        [`${BASE}/orders.api.cip.yaml`]: stringify({
          id: "orders",
          name: "Orders",
          content: {
            specificationType: "wsdl",
            specifications: [
              { filePath: "source-orders/orders.wsdl", isRoot: true },
              { filePath: "source-orders/types/order.xsd", isRoot: false },
              { filePath: "source-orders/examples/order.xsd", isRoot: false },
            ],
            operations: [
              {
                type: "wsdl",
                id: "get-order",
                name: "GetOrder",
                protocol: "SOAP",
                binding: "OrdersBinding",
              },
            ],
          },
        }),
      });

    seedSoap("types/order.xsd");
    const valid = await getOperationInfo(service, "get-order");
    const xmlSchema = (valid.requestSchema as any)["application/xml"];
    const orderRef = xmlSchema.properties.Order.$ref.replace("#/definitions/", "");
    expect(xmlSchema.definitions[orderRef]).toMatchObject({
      type: "string",
    });

    seedSoap("retired/order.xsd");
    await expect(getOperationInfo(service, "get-order")).rejects.toThrow(
      /Missing WSDL source "retired\/order\.xsd" referenced by "orders\.wsdl"/,
    );
  });

  test("names the failing GraphQL companion file and line when opening a stored multi-file operation (F359)", async () => {
    seedWorkspace({
      [`${BASE}/resources/source-gql/orders.graphql`]: "type Query {\n  order(id: ID!): Order\n}\n",
      [`${BASE}/resources/source-gql/types.graphql`]: "type Order {\n  id\n}\n",
      [`${BASE}/orders.api.cip.yaml`]: stringify({
        id: "orders-gql",
        name: "Orders GQL",
        content: {
          specificationType: "graphql",
          specifications: [
            { filePath: "source-gql/orders.graphql", isRoot: true },
            { filePath: "source-gql/types.graphql", isRoot: false },
          ],
          operations: [
            {
              type: "graphql",
              id: "get-order",
              name: "order",
              operationType: "query",
              sdl: "order(id: ID!): Order",
            },
          ],
        },
      }),
    });

    let thrown: Error | undefined;
    try {
      await getOperationInfo(service, "get-order");
    } catch (error) {
      thrown = error as Error;
    }
    expect(thrown).toBeDefined();
    expect(thrown!.message).toContain("types.graphql");
    expect(thrown!.message).toMatch(/line 3/i);
    expect(thrown!.message).not.toContain("orders.graphql");
  });
});
