import Ajv from "ajv";
import { AsyncApiSchemaResolver } from "./AsyncApiSchemaResolver";

const components = {
  messages: {
    OrderEvent: {
      payload: {
        type: "object",
        properties: {
          order: { $ref: "#/components/schemas/Order" },
          lines: {
            type: "array",
            items: { $ref: "#/components/schemas/Item" },
          },
          meta: { allOf: [{ $ref: "#/components/schemas/Meta" }] },
        },
      },
      headers: { type: "object", properties: { traceId: { type: "string" } } },
    },
    ListEvent: {
      payload: {
        type: "array",
        items: { $ref: "#/components/schemas/Item" },
      },
    },
  },
  schemas: {
    Order: {
      type: "object",
      properties: {
        id: { type: "string" },
        item: { $ref: "#/components/schemas/Item" },
      },
    },
    Item: { type: "object", properties: { sku: { type: "string" } } },
    Meta: { type: "object", properties: { ts: { type: "string" } } },
  },
};

describe("AsyncApiSchemaResolver", () => {
  const resolver = new AsyncApiSchemaResolver();

  it("returns null for refs outside #/components", () => {
    expect(resolver.resolveRef("#/definitions/Foo", components)).toBeNull();
  });

  it("flattens the message payload and stamps draft-07 markers", () => {
    const resolved = resolver.resolveRef(
      "#/components/messages/OrderEvent",
      components,
    );
    expect(resolved).not.toBeNull();
    expect(resolved!.name).toBe("OrderEvent");
    const schema = resolved!.schema;
    // payload flattened to the top level; headers dropped.
    expect(schema.type).toBe("object");
    expect(schema.headers).toBeUndefined();
    expect(schema.$schema).toBe("http://json-schema.org/draft-07/schema#");
    expect(schema.$id).toContain("OrderEvent");
  });

  it("rewrites $refs to #/definitions and inlines nested schemas (object, array items, allOf)", () => {
    const { schema } = resolver.resolveRef(
      "#/components/messages/OrderEvent",
      components,
    )!;
    expect(schema.properties.order.$ref).toBe("#/definitions/Order");
    expect(schema.properties.lines.items.$ref).toBe("#/definitions/Item");
    expect(schema.properties.meta.allOf[0].$ref).toBe("#/definitions/Meta");

    // Transitively referenced schemas are inlined into definitions.
    expect(schema.definitions.Order).toBeDefined();
    expect(schema.definitions.Item).toBeDefined();
    expect(schema.definitions.Meta).toBeDefined();
    // Nested ref inside Order is rewritten too.
    expect(schema.definitions.Order.properties.item.$ref).toBe(
      "#/definitions/Item",
    );
  });

  it("resolves a top-level array payload with $ref items", () => {
    const { schema } = resolver.resolveRef(
      "#/components/messages/ListEvent",
      components,
    )!;
    expect(schema.type).toBe("array");
    expect(schema.items.$ref).toBe("#/definitions/Item");
    expect(schema.definitions.Item).toBeDefined();
  });

  it.each([
    ["contains", ["priority"], ["normal"]],
    ["not", "normal", "priority"],
  ] as const)("validates a payload with a component reference in %s", (keyword, accepted, rejected) => {
    const { schema } = resolver.resolveSchema(
      "payload",
      { [keyword]: { $ref: "#/components/schemas/Priority" } },
      { schemas: { Priority: { const: "priority" } } },
    );
    const validate = new Ajv({ strict: false }).compile(schema);

    expect([validate(accepted), validate(rejected)]).toEqual([true, false]);
  });

  it("resolves draft-07 tuple items and additional items", () => {
    const { schema } = resolver.resolveSchema(
      "payload",
      {
        type: "array",
        items: [{ $ref: "#/components/schemas/Label" }],
        additionalItems: { $ref: "#/components/schemas/Count" },
      },
      { schemas: { Label: { type: "string" }, Count: { type: "integer" } } },
    );
    const validate = new Ajv({ strict: false }).compile(schema);

    expect([validate(["label", 2]), validate([2]), validate(["label", "two"])]).toEqual([
      true, false, false,
    ]);
  });

  it("resolves a nested ref by its component section, not by definition name", () => {
    // A message and a schema share the name "Shared"; a nested ref points at the
    // message. Resolving by the original `#/components/messages/...` path must
    // pick the message, not the same-named schema.
    const collisionComponents = {
      messages: {
        Evt: {
          payload: {
            type: "object",
            properties: { shared: { $ref: "#/components/messages/Shared" } },
          },
        },
        Shared: {
          payload: {
            type: "object",
            properties: { fromMessage: { type: "string" } },
          },
        },
      },
      schemas: {
        Shared: {
          type: "object",
          properties: { fromSchema: { type: "string" } },
        },
      },
    };

    const { schema } = resolver.resolveRef(
      "#/components/messages/Evt",
      collisionComponents,
    )!;
    expect(schema.properties.shared.$ref).toBe("#/definitions/Shared");
    expect(schema.definitions.Shared.properties.fromMessage).toBeDefined();
    expect(schema.definitions.Shared.properties.fromSchema).toBeUndefined();
  });

  it("resolves a message alias to what the message it names resolves to", () => {
    const aliasComponents = {
      messages: {
        Alias: { $ref: "#/components/messages/Real" },
        Real: { payload: { $ref: "#/components/schemas/Item" } },
      },
      schemas: components.schemas,
    };
    const withoutId = (ref: string) => {
      const { $id, ...schema } = resolver.resolveRef(ref, aliasComponents)!
        .schema as Record<string, unknown>;
      return schema;
    };

    expect(withoutId("#/components/messages/Alias")).toEqual(
      withoutId("#/components/messages/Real"),
    );
    expect(withoutId("#/components/messages/Alias").payload).toBeUndefined();
  });

  // The backend's payload model has no `definitions`, so the shared fixture cannot carry this case.
  it("keeps the definitions an inline payload declares", () => {
    const { schema } = resolver.resolveSchema(
      "payload",
      {
        type: "object",
        properties: {
          code: { $ref: "#/definitions/Code" },
          item: { $ref: "#/components/schemas/Item" },
        },
        definitions: { Code: { type: "string", maxLength: 3 } },
      },
      components,
    );
    expect(schema.properties.code.$ref).toBe("#/definitions/Code");
    expect(schema.definitions.Code).toEqual({ type: "string", maxLength: 3 });
    expect(schema.definitions.Item).toBeDefined();
  });
});

test.each(["id", "order%20id", "order~1id"])("resolves the nested property %s as a standalone definition", (token) => {
  const keys: Record<string, string> = { id: "id", "order%20id": "order id", "order~1id": "order/id" };
  const { schema } = new AsyncApiSchemaResolver().resolveSchema("event", {
    type: "object", properties: { id: { $ref: `#/components/schemas/Order/properties/${token}` } },
  }, { schemas: { Order: { properties: { [keys[token]]: { type: "integer" } } } } });
  const validate = new Ajv({ strict: false }).compile(schema);
  expect([validate({ id: 1 }), validate({ id: "one" })]).toEqual([true, false]);
});

it("reads only referenced components and returns independent schemas", () => {
  const resolver = new AsyncApiSchemaResolver();
  const source = {
    ...components,
    get unrelated() {
      throw new Error("Read unrelated components");
    },
  };
  const ref = "#/components/messages/OrderEvent";
  const first = resolver.resolveRef(ref, source)!;
  const second = resolver.resolveRef(ref, source)!;
  expect(first).toEqual(second);
  expect(first.schema.properties).not.toBe(second.schema.properties);
  expect(first.schema.definitions.Order).not.toBe(second.schema.definitions.Order);
});
