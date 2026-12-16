jest.mock("vscode", () => ({ Uri: class Uri {} }), { virtual: true });
jest.mock("../../response/file/fileApiProvider", () => ({
  fileApi: {},
  setFileApi: jest.fn(),
}));

import { OpenApiSpecificationParser } from "./OpenApiSpecificationParser";

test.each(["inline", "referenced"] as const)("preserves literal request bodies in %s OpenAPI links", async (location) => {
  const body = { $ref: "invoice" };
  const nestedBody = { items: [body] };
  const link = { operationId: "createOrder", requestBody: nestedBody };
  const source = {
    openapi: "3.1.0",
    info: { title: "Orders", version: "1.0.0" },
    paths: { "/orders": { post: {
      operationId: "createOrder",
      requestBody: { $ref: "body.yaml" },
      responses: { "201": {
        description: "Order created",
        links: {
          reorder: { operationId: "createOrder", requestBody: body },
          reorderItems: location === "inline" ? link : { $ref: "link.yaml" },
        },
      } },
    } } },
  };
  const parsed = await OpenApiSpecificationParser.parseOpenApiContent(JSON.stringify(source), [], "openapi.yaml", [
    { path: "body.yaml", text: "content: { application/json: { schema: { type: integer } } }" },
    { path: "link.yaml", text: JSON.stringify(link) },
  ]);
  const [operation] = OpenApiSpecificationParser.createOperationsFromOpenApi(parsed, "orders");

  expect(operation.specification.responses["201"].links.reorder.requestBody).toEqual(body);
  expect(operation.specification.responses["201"].links.reorderItems.requestBody).toEqual(nestedBody);
  expect(operation.requestSchema["application/json"]).toMatchObject({ type: "integer" });
});

test.each(["inline response", "external response", "no external references"])("preserves literal references in OpenAPI examples with %s", async (scenario) => {
  const example = { $ref: "types.json#/definitions/Order" };
  const property = scenario === "no external references" ? { type: "string" } : { $ref: "order.yaml" };
  const response = {
    description: "Schema with an example",
    content: {
      "application/json": {
        example,
        schema: { type: "object", example, properties: { example: property } },
      },
      "application/vnd.example+json": {
        schema: { type: "object" },
        examples: { order: { value: [example] } },
      },
    },
  };
  const source = {
    openapi: "3.0.3",
    info: { title: "Orders", version: "1.0.0" },
    paths: { "/orders": { get: { "x-gateway-settings": { $ref: "gateway-settings.json" }, responses: {
      "200": scenario === "external response" ? { $ref: "response.yaml" } : response,
    } } } },
  };
  const parsed = await OpenApiSpecificationParser.parseOpenApiContent(JSON.stringify(source), [], "openapi.yaml", [
    { path: "order.yaml", text: "type: string" },
    { path: "response.yaml", text: JSON.stringify(response) },
  ]);
  const [operation] = OpenApiSpecificationParser.createOperationsFromOpenApi(parsed, "orders");

  expect(operation.specification["x-gateway-settings"]).toEqual({ $ref: "gateway-settings.json" });
  expect(operation.specification.responses["200"].content["application/json"].example).toEqual(example);
  expect(operation.specification.responses["200"].content["application/vnd.example+json"].examples.order.value)
    .toEqual([example]);
  const jsonSchema = operation.responseSchemas["200"]["application/json"];
  expect(jsonSchema.example).toEqual(example);
  const propertySchema = jsonSchema.properties.example;
  const resolved = propertySchema.$ref ? jsonSchema.definitions[propertySchema.$ref.split("/").at(-1)] : propertySchema;
  expect(resolved.type).toBe("string");
});

test.each(["requestBodies", "responses"])("reports a missing OpenAPI %s reference", async (component) => {
  const ref = `#/components/${component}/Missing`;
  const source = {
    openapi: "3.0.3",
    info: { title: "Orders", version: "1.0.0" },
    paths: { "/orders": { post: {
      ...(component === "requestBodies" && { requestBody: { $ref: ref } }),
      responses: { "200": component === "responses" ? { $ref: ref } : { description: "OK" } },
    } } },
  };
  await expect(OpenApiSpecificationParser.parseOpenApiContent(JSON.stringify(source), undefined, "openapi.yaml", []))
    .rejects.toThrow(`Cannot resolve OpenAPI reference "${ref}" in "openapi.yaml"`);
});

test.each(["requestBody", "response"])(
  "preserves one-argument OpenAPI parsing when a %s references a missing external schema",
  async (location) => {
    const source = {
      openapi: "3.0.3",
      info: { title: "Orders", version: "1.0.0" },
      paths: {
        "/orders": {
          post: {
            operationId: "read",
            ...(location === "requestBody" && {
              requestBody: {
                content: {
                  "application/json": {
                    schema: { $ref: "./external.yaml#/components/schemas/Body" },
                  },
                },
              },
            }),
            responses: {
              "200":
                location === "response"
                  ? {
                      description: "OK",
                      content: {
                        "application/json": {
                          schema: { $ref: "./external.yaml#/components/schemas/Result" },
                        },
                      },
                    }
                  : { description: "OK" },
            },
          },
        },
      },
    };

    const parsed = await OpenApiSpecificationParser.parseOpenApiContent(JSON.stringify(source));
    expect((parsed.paths?.["/orders"] as any)?.post?.operationId).toBe("read");

    await expect(
      OpenApiSpecificationParser.parseOpenApiContent(JSON.stringify(source), undefined, "openapi.yaml", []),
    ).rejects.toThrow('Referenced file "external.yaml" is missing from the API sources');
  },
);

const OPENAPI_30 = JSON.stringify({
  openapi: "3.0.0",
  info: { title: "Test 3.0", version: "1.0.0" },
  paths: {
    "/pets": {
      get: { operationId: "listPets", responses: { "200": { description: "OK" } } },
    },
  },
});

// Mirrors the backend SwaggerSpecificationParser31Test fixture.
const OPENAPI_31 = JSON.stringify({
  openapi: "3.1.0",
  info: { title: "Test", version: "1.0.0" },
  paths: {
    "/things": {
      post: {
        operationId: "createThing",
        requestBody: {
          required: true,
          content: {
            "application/json": {
              schema: { $ref: "#/components/schemas/ThingRequest" },
            },
          },
        },
        responses: {
          "200": {
            description: "OK",
            content: {
              "application/json": {
                schema: { $ref: "#/components/schemas/ThingResponse" },
              },
            },
          },
        },
      },
    },
  },
  components: {
    schemas: {
      ThingRequest: {
        properties: {
          name: { type: "string" },
          labels: {
            type: "array",
            items: { $ref: "#/components/schemas/LabelDTO" },
          },
        },
      },
      ThingResponse: { properties: { id: { type: "string" } } },
      LabelDTO: { properties: { name: { type: "string" } } },
    },
  },
});

// Mirrors the backend SwaggerSpecificationParser32Test fixture.
const OPENAPI_32 = JSON.stringify({
  openapi: "3.2.0",
  info: { title: "Test 3.2", version: "1.0.0" },
  paths: {
    "/things": {
      post: {
        operationId: "createThing",
        requestBody: {
          content: {
            "application/json": {
              schema: { $ref: "#/components/schemas/ThingRequest" },
            },
          },
        },
        responses: { "200": { description: "OK" } },
      },
    },
    "/search": {
      query: {
        operationId: "queryThings",
        responses: { "200": { description: "OK" } },
      },
    },
  },
  components: {
    schemas: {
      ThingRequest: {
        properties: {
          name: { type: "string" },
          count: { type: ["integer", "null"] },
        },
      },
    },
  },
});

const SWAGGER_20 = JSON.stringify({
  swagger: "2.0",
  info: { title: "Legacy", version: "1.0.0" },
  host: "api.example.com",
  basePath: "/v1",
  schemes: ["https"],
  paths: {
    "/users": {
      get: { operationId: "listUsers", responses: { "200": { description: "OK" } } },
    },
  },
});

const OPENAPI_TRACE = JSON.stringify({
  openapi: "3.1.0",
  info: { title: "Trace", version: "1.0.0" },
  paths: {
    "/debug": {
      trace: { operationId: "traceDebug", responses: { "200": { description: "OK" } } },
    },
  },
});

async function operationsFor(content: string, warnings?: string[]) {
  const data = await OpenApiSpecificationParser.parseOpenApiContent(
    content,
    warnings,
  );
  return OpenApiSpecificationParser.createOperationsFromOpenApi(data, "spec-1");
}

describe("OpenApiSpecificationParser", () => {
  it("imports an OpenAPI 3.0 operation", async () => {
    const operations = await operationsFor(OPENAPI_30);
    expect(operations).toHaveLength(1);
    expect(operations[0]).toMatchObject({ name: "listPets", method: "GET", path: "/pets" });
  });

  it("preserves leaf types and inlines $refs into definitions (3.1)", async () => {
    const operations = await operationsFor(OPENAPI_31);
    expect(operations).toHaveLength(1);
    const request = operations[0].requestSchema["application/json"];
    expect(request.properties.name.type).toBe("string");
    expect(request.properties.labels.type).toBe("array");
    expect(request.properties.labels.items.$ref).toBe("#/definitions/LabelDTO");
    expect(request.definitions.LabelDTO.properties.name.type).toBe("string");

    const response =
      operations[0].responseSchemas["200"]["application/json"];
    expect(response.properties.id.type).toBe("string");
  });

  describe("OpenAPI 3.2 bridge", () => {
    it("warns that 3.2 is imported through the 3.1 parser", async () => {
      const warnings: string[] = [];
      await operationsFor(OPENAPI_32, warnings);
      expect(warnings.some((w) => w.includes("3.2"))).toBe(true);
    });

    it("rewrites the version to 3.1.0", async () => {
      const data = await OpenApiSpecificationParser.parseOpenApiContent(
        OPENAPI_32,
      );
      expect((data as any).openapi).toBe("3.1.0");
    });

    it("drops the 3.2-only QUERY operation and keeps path operations", async () => {
      const operations = await operationsFor(OPENAPI_32);
      const names = operations.map((o) => o.name);
      expect(names).toContain("createThing");
      expect(names).not.toContain("queryThings");
    });

    it("preserves multi-type arrays", async () => {
      const operations = await operationsFor(OPENAPI_32);
      const createThing = operations.find((o) => o.name === "createThing");
      const countType =
        createThing.requestSchema["application/json"].properties.count.type;
      expect(Array.isArray(countType)).toBe(true);
      expect(countType).toEqual(expect.arrayContaining(["integer", "null"]));
    });
  });

  it("imports the TRACE method (3.0/3.1)", async () => {
    const operations = await operationsFor(OPENAPI_TRACE);
    expect(operations.map((o) => o.name)).toContain("traceDebug");
  });

  it("converts Swagger 2.0 and imports operations", async () => {
    const operations = await operationsFor(SWAGGER_20);
    expect(operations.map((o) => o.name)).toContain("listUsers");
  });

  describe("extractAddressFromOpenApiData", () => {
    it("builds the address from Swagger host/basePath/schemes", () => {
      expect(
        OpenApiSpecificationParser.extractAddressFromOpenApiData({
          swagger: "2.0",
          host: "api.example.com",
          basePath: "/v1",
          schemes: ["https"],
        } as any),
      ).toBe("https://api.example.com/v1");
    });

    it("reads the first server url for OpenAPI 3.x", () => {
      expect(
        OpenApiSpecificationParser.extractAddressFromOpenApiData({
          openapi: "3.0.0",
          servers: [{ url: "https://api.example.com" }],
        } as any),
      ).toBe("https://api.example.com");
    });

    it("returns null when no address can be derived", () => {
      expect(
        OpenApiSpecificationParser.extractAddressFromOpenApiData({
          openapi: "3.0.0",
        } as any),
      ).toBeNull();
    });
  });

  it("rejects content that is neither OpenAPI nor Swagger", async () => {
    await expect(
      OpenApiSpecificationParser.parseOpenApiContent(
        JSON.stringify({ info: { title: "x", version: "1" } }),
      ),
    ).rejects.toThrow();
  });
});

describe("OpenAPI schema extraction and local bundle references", () => {
  it("keeps a definition for a recursive array item", async () => {
    const operations = await operationsFor(
      JSON.stringify({
        openapi: "3.0.3",
        info: { title: "Tree", version: "1.0" },
        paths: {
          "/nodes": {
            get: {
              responses: {
                "200": {
                  description: "Nodes",
                  content: {
                    "application/json": {
                      schema: {
                        type: "array",
                        items: { $ref: "#/components/schemas/Node" },
                      },
                    },
                  },
                },
              },
            },
          },
        },
        components: {
          schemas: {
            Node: {
              type: "object",
              properties: { child: { $ref: "#/components/schemas/Node" } },
            },
          },
        },
      }),
    );

    const schema = operations[0].responseSchemas["200"]["application/json"];
    expect(schema).toMatchObject({
      items: { properties: { child: { $ref: "#/definitions/Node" } } },
      definitions: {
        Node: { properties: { child: { $ref: "#/definitions/Node" } } },
      },
    });
  });

  it("keeps recursive references in a schema promoted from an external file", async () => {
    const api = await OpenApiSpecificationParser.parseOpenApiContent(
      JSON.stringify({
        openapi: "3.0.3",
        info: { title: "Trees", version: "1.0" },
        paths: {
          "/tree": {
            get: {
              responses: {
                "200": {
                  description: "Nodes",
                  content: {
                    "application/json": {
                      schema: { type: "array", items: { $ref: "./node.yaml#/Node" } },
                    },
                  },
                },
              },
            },
          },
        },
      }),
      undefined,
      "openapi.yaml",
      [{
        path: "node.yaml",
        text: "Node: {type: object, properties: {children: {type: array, items: {$ref: '#/Node'}}}}",
      }],
    );
    const [operation] = OpenApiSpecificationParser.createOperationsFromOpenApi(api, "trees");

    const children = { type: "array", items: { $ref: "#/definitions/Node" } };
    expect(operation.responseSchemas["200"]["application/json"]).toMatchObject({
      items: { type: "object", properties: { children } },
      definitions: { Node: { type: "object", properties: { children } } },
    });
  });

  it("keeps references to recursive schemas nested in an external file", async () => {
    const api = await OpenApiSpecificationParser.parseOpenApiContent(
      JSON.stringify({
        openapi: "3.0.3",
        info: { title: "Trees", version: "1.0" },
        paths: {
          "/tree": {
            get: {
              responses: {
                "200": {
                  description: "Tree",
                  content: { "application/json": { schema: { $ref: "tree.yaml#/Tree" } } },
                },
              },
            },
          },
        },
      }),
      undefined,
      "openapi.yaml",
      [
        { path: "tree.yaml", text: "Tree: {type: object, properties: {branch: {$ref: 'branch.yaml#/Branch'}}}" },
        { path: "branch.yaml", text: "Branch: {type: object, properties: {branch: {$ref: '#/Branch'}, tree: {$ref: 'tree.yaml#/Tree'}}}" },
      ],
    );
    const [operation] = OpenApiSpecificationParser.createOperationsFromOpenApi(api, "trees");

    const branch = { $ref: "#/definitions/branch" };
    expect(operation.responseSchemas["200"]["application/json"]).toMatchObject({
      type: "object",
      properties: { branch: { properties: { branch, tree: { $ref: "#/definitions/Tree" } } } },
      definitions: { branch: { type: "object" }, Tree: { type: "object" } },
    });
  });

  it.each(["Path Item", "Response"])("keeps recursive schemas behind an external %s", async (reference) => {
    const response = {
      description: "Node",
      content: { "application/json": { schema: { $ref: "node.yaml#/Node" } } },
    };
    const operation = { get: { responses: { "200": reference === "Response" ? { $ref: "response.yaml" } : response } } };
    const api = await OpenApiSpecificationParser.parseOpenApiContent(
      JSON.stringify({
        openapi: "3.0.3",
        info: { title: "Nodes", version: "1.0" },
        paths: { "/nodes": reference === "Path Item" ? { $ref: "path.yaml" } : operation },
      }),
      undefined,
      "openapi.yaml",
      [
        { path: "path.yaml", text: JSON.stringify(operation) },
        { path: "response.yaml", text: JSON.stringify(response) },
        { path: "node.yaml", text: "Node: {type: object, properties: {next: {$ref: '#/Node'}}}" },
      ],
    );
    const [result] = OpenApiSpecificationParser.createOperationsFromOpenApi(api, "nodes");
    const schema = result.responseSchemas["200"]["application/json"];
    const pointer = schema.properties.next.$ref;
    expect(pointer).toMatch(/^#\/definitions\//);
    const definition = pointer.slice("#/definitions/".length);
    expect(schema.definitions[definition]).toMatchObject({
      type: "object",
      properties: { next: { $ref: pointer } },
    });
  });

  it("keeps both paths that share an external Path Item", async () => {
    const api = await OpenApiSpecificationParser.parseOpenApiContent(
      JSON.stringify({
        openapi: "3.0.3",
        info: { title: "Routes", version: "1.0" },
        paths: {
          "/first": { $ref: "./routes.yaml#/common" },
          "/second": { $ref: "./routes.yaml#/common" },
        },
      }),
      undefined,
      "openapi.yaml",
      [
        {
          path: "routes.yaml",
          text: 'common: {get: {responses: {"204": {description: OK}}}}',
        },
      ],
    );

    expect(
      OpenApiSpecificationParser.createOperationsFromOpenApi(api, "routes"),
    ).toMatchObject([
      { method: "GET", path: "/first", responseSchemas: { "204": {} } },
      { method: "GET", path: "/second", responseSchemas: { "204": {} } },
    ]);
  });

  it.each(["value", "body"])("resolves external request body fragments through %s", async (fragment) => {
    const schemaRef = "./types.yaml#/Order";
    const body = (ref: string) => ({
      content: { "application/json": { schema: { $ref: ref } } },
    });
    const bodies = fragment === "value"
      ? { value: body(schemaRef) }
      : { body: body("#/value"), value: { $ref: schemaRef } };
    const api = await OpenApiSpecificationParser.parseOpenApiContent(
      JSON.stringify({
        openapi: "3.0.3",
        info: { title: "Orders", version: "1.0.0" },
        paths: {
          "/orders": {
            post: {
              requestBody: { $ref: `./bodies.yaml#/${fragment}` },
              responses: { "204": { description: "Order created" } },
            },
          },
        },
      }),
      undefined,
      "openapi.yaml",
      [
        { path: "bodies.yaml", text: JSON.stringify(bodies) },
        { path: "types.yaml", text: "Order: { type: object, properties: { amount: { type: integer } } }" },
      ],
    );

    const [operation] = OpenApiSpecificationParser.createOperationsFromOpenApi(api, "orders");
    expect(operation.requestSchema).toMatchObject({
      "application/json": { properties: { amount: { type: "integer" } } },
    });
  });

  it("inherits Path Item parameters and keeps operation overrides", async () => {
    const source = `openapi: 3.1.0
info: { title: Orders, version: '1.0' }
paths:
  /orders:
    $ref: '#/components/pathItems/Orders'
    post:
      parameters:
        - { name: limit, in: query, schema: { type: integer, maximum: 10 } }
      responses: { '204': { description: Created } }
components:
  pathItems:
    Orders:
      parameters:
        - $ref: '#/components/parameters/Region'
        - { name: limit, in: query, schema: { type: integer, maximum: 100 } }
      get:
        responses: { '204': { description: OK } }
  parameters:
    Region: { name: region, in: query, schema: { type: string } }
`;
    const api = await OpenApiSpecificationParser.parseOpenApiContent(source);
    const operations = OpenApiSpecificationParser.createOperationsFromOpenApi(api, "orders");

    expect(operations.find(({ method }) => method === "GET").specification.parameters).toMatchObject([
      { name: "region" },
      { name: "limit", schema: { maximum: 100 } },
    ]);
    const local = operations.find(({ method }) => method === "POST");
    expect(local.specification.parameters).toMatchObject([
      { name: "limit", schema: { maximum: 10 } },
      { name: "region" },
    ]);
    expect(local.requestSchema.parameters).toMatchObject([
      { name: "limit", schema: { maximum: 10 } },
      { name: "region" },
    ]);
  });

  it("resolves shared external parameters, request bodies and responses", async () => {
    const operation = {
      parameters: [{ $ref: "./parts.yaml#/filter" }],
      requestBody: { $ref: "./parts.yaml#/body" },
      responses: { "200": { $ref: "./parts.yaml#/result" } },
    };
    const api = await OpenApiSpecificationParser.parseOpenApiContent(
      JSON.stringify({
        openapi: "3.0.3",
        info: { title: "Shared bodies", version: "1.0" },
        paths: {
          "/first": { post: operation },
          "/second": { post: operation },
        },
      }),
      undefined,
      "openapi.yaml",
      [
        {
          path: "parts.yaml",
          text: JSON.stringify({
            filter: { in: "query", name: "limit", schema: { type: "integer" } },
            body: {
              content: { "application/json": { schema: { type: "integer" } } },
            },
            result: {
              description: "OK",
              content: { "application/json": { schema: { type: "string" } } },
            },
          }),
        },
      ],
    );

    expect(
      OpenApiSpecificationParser.createOperationsFromOpenApi(api, "bodies"),
    ).toMatchObject([
      {
        path: "/first",
        requestSchema: {
          parameters: [
            { in: "query", name: "limit", schema: { type: "integer" } },
          ],
          "application/json": { type: "integer" },
        },
        responseSchemas: { "200": { "application/json": { type: "string" } } },
      },
      {
        path: "/second",
        requestSchema: {
          parameters: [
            { in: "query", name: "limit", schema: { type: "integer" } },
          ],
          "application/json": { type: "integer" },
        },
        responseSchemas: { "200": { "application/json": { type: "string" } } },
      },
    ]);
  });

  it("discovers companion OpenAPI 3.1 schema by declared $id and $anchor before any physical-path reference", async () => {
    const companion = JSON.stringify({
      $id: "item-id",
      type: "integer",
      $defs: {
        amount: { $anchor: "amountAnchor", type: "integer", minimum: 1 },
      },
    });
    const root = JSON.stringify({
      openapi: "3.1.0",
      info: { title: "Items", version: "1.0.0" },
      paths: {
        "/items": {
          get: {
            operationId: "getItem",
            responses: {
              "200": {
                description: "OK",
                content: {
                  "application/json": {
                    schema: {
                      type: "object",
                      properties: {
                        byId: { $ref: "./defs/item-id" },
                        byAnchor: { $ref: "./defs/item-id#amountAnchor" },
                        byPath: { $ref: "./defs/types.json" },
                      },
                    },
                  },
                },
              },
            },
          },
        },
      },
    });

    const parsed = await OpenApiSpecificationParser.parseOpenApiContent(
      root,
      [],
      "openapi.json",
      [{ path: "defs/types.json", text: companion }],
    );
    const [op] = OpenApiSpecificationParser.createOperationsFromOpenApi(parsed, "items");
    const response = op.responseSchemas["200"]["application/json"];
    const resolveProp = (prop: any) =>
      prop.$ref ? response.definitions[prop.$ref.replace("#/definitions/", "")] : prop;
    expect(resolveProp(response.properties.byId)).toMatchObject({ type: "integer" });
    expect(resolveProp(response.properties.byAnchor)).toMatchObject({ type: "integer", minimum: 1 });
    expect(resolveProp(response.properties.byPath)).toMatchObject({ type: "integer" });
  });

  it("resolves a relative $id in a companion schema once when following sibling and $defs references (F274)", async () => {
    const valueSchema = JSON.stringify({ type: "integer", minimum: 1 });
    const orderSchema = JSON.stringify({
      $id: "schemas/order-id.json",
      type: "object",
      properties: {
        amount: { $ref: "value.json" },
      },
      $defs: {
        Details: {
          type: "object",
          properties: {
            amount: { $ref: "value.json" },
          },
        },
        Nested: {
          $id: "nested/details.json",
          type: "object",
          properties: {
            amount: { $ref: "../value.json" },
          },
        },
      },
    });
    const root = JSON.stringify({
      openapi: "3.1.0",
      info: { title: "Orders", version: "1.0.0" },
      paths: {
        "/orders": {
          get: {
            operationId: "getOrder",
            responses: {
              "200": {
                description: "OK",
                content: {
                  "application/json": {
                    schema: {
                      type: "object",
                      properties: {
                        whole: { $ref: "schemas/order-id.json" },
                        details: { $ref: "schemas/order-id.json#/$defs/Details" },
                        nested: { $ref: "schemas/order-id.json#/$defs/Nested" },
                      },
                    },
                  },
                },
              },
            },
          },
        },
      },
    });

    const parsed = await OpenApiSpecificationParser.parseOpenApiContent(
      root,
      [],
      "openapi.json",
      [
        { path: "order.json", text: orderSchema },
        { path: "schemas/value.json", text: valueSchema },
      ],
    );
    const [op] = OpenApiSpecificationParser.createOperationsFromOpenApi(parsed, "orders");
    const response = op.responseSchemas["200"]["application/json"];
    const deref = (node: any): any =>
      node?.$ref ? deref(response.definitions[node.$ref.replace("#/definitions/", "")]) : node;
    expect(deref(deref(response.properties.whole).properties.amount)).toMatchObject({
      type: "integer",
      minimum: 1,
    });
    expect(deref(deref(response.properties.details).properties.amount)).toMatchObject({
      type: "integer",
      minimum: 1,
    });
    expect(deref(deref(response.properties.nested).properties.amount)).toMatchObject({
      type: "integer",
      minimum: 1,
    });
  });

  it("opens a healthy selected operation when another operation or unused component has an invalid $id (F347)", async () => {
    const companion = JSON.stringify({ type: "integer", minimum: 1 });
    const root = JSON.stringify({
      openapi: "3.1.0",
      info: { title: "Orders", version: "1.0.0" },
      paths: {
        "/orders": {
          get: {
            operationId: "getOrder",
            responses: {
              "200": {
                description: "OK",
                content: {
                  "application/json": {
                    schema: { $ref: "./amount.json" },
                  },
                },
              },
            },
          },
        },
        "/inline": {
          get: {
            operationId: "getInline",
            responses: {
              "200": {
                description: "OK",
                content: {
                  "application/json": {
                    schema: { type: "integer" },
                  },
                },
              },
            },
          },
        },
        "/other": {
          get: {
            operationId: "getOther",
            responses: {
              "200": {
                description: "OK",
                content: {
                  "application/json": {
                    schema: { $id: "http://[invalid", type: "string" },
                  },
                },
              },
            },
          },
        },
      },
      components: {
        schemas: {
          UnusedBroken: { $id: "http://[invalid-component", type: "string" },
        },
      },
    });

    const parsedExternal = await OpenApiSpecificationParser.parseOpenApiContent(
      root,
      [],
      "openapi.json",
      [{ path: "amount.json", text: companion }],
      { path: "/orders", method: "get" },
    );
    const [orderOp] = OpenApiSpecificationParser.createOperationsFromOpenApi(
      parsedExternal,
      "orders",
      { path: "/orders", method: "get" },
    );
    expect(orderOp.responseSchemas["200"]["application/json"]).toMatchObject({
      type: "integer",
      minimum: 1,
    });

    const parsedInline = await OpenApiSpecificationParser.parseOpenApiContent(
      root,
      [],
      "openapi.json",
      [{ path: "amount.json", text: companion }],
      { path: "/inline", method: "get" },
    );
    const [inlineOp] = OpenApiSpecificationParser.createOperationsFromOpenApi(
      parsedInline,
      "orders",
      { path: "/inline", method: "get" },
    );
    expect(inlineOp.responseSchemas["200"]["application/json"]).toMatchObject({
      type: "integer",
    });

    await expect(
      OpenApiSpecificationParser.parseOpenApiContent(
        root,
        [],
        "openapi.json",
        [{ path: "amount.json", text: companion }],
        { path: "/other", method: "get" },
      ),
    ).rejects.toThrow(/invalid \$id/i);
  });

  it("redacts userinfo and query parameters from unresolved external $ref diagnostics (F348)", async () => {
    const root = JSON.stringify({
      openapi: "3.0.3",
      info: { title: "Orders", version: "1.0.0" },
      paths: {
        "/orders": {
          get: {
            operationId: "getOrder",
            responses: {
              "200": {
                description: "OK",
                content: {
                  "application/json": {
                    schema: {
                      $ref: "https://alice:topsecret@api.example.com/schemas/order.yaml?token=secret123",
                    },
                  },
                },
              },
            },
          },
        },
      },
    });

    let thrown: Error | undefined;
    try {
      await OpenApiSpecificationParser.parseOpenApiContent(root, [], "openapi.yaml", []);
    } catch (error) {
      thrown = error as Error;
    }
    expect(thrown).toBeDefined();
    expect(thrown!.message).toContain("https://api.example.com/schemas/order.yaml");
    expect(thrown!.message).not.toContain("alice");
    expect(thrown!.message).not.toContain("topsecret");
    expect(thrown!.message).not.toContain("secret123");
  });
});
