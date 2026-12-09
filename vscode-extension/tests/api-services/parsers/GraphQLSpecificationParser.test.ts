import { GraphQLSpecificationParser } from "../../../src/web/api-services/parsers/GraphQLSpecificationParser";

const SCHEMALESS_SDL = `
type Query {
  orders(limit: Int = 20): [Order!]!
}

type Mutation {
  createOrder(name: String!): Order
}

type Order {
  id: ID!
  name: String
}
`;

describe("GraphQLSpecificationParser", () => {
  it("falls back to the Query and Mutation root types when no schema definition is declared", async () => {
    const data = await GraphQLSpecificationParser.parseGraphQLContent(
      SCHEMALESS_SDL,
    );

    expect(data.schema).toBe("");
    expect(data.queries.map((query) => query.name)).toEqual(["orders"]);
    expect(data.mutations.map((mutation) => mutation.name)).toEqual([
      "createOrder",
    ]);

    const operations = GraphQLSpecificationParser.createOperationsFromGraphQL(
      data,
      "spec-1",
    );
    expect(operations).toEqual([
      {
        id: "spec-1-orders",
        name: "orders",
        method: "query",
        operationType: "query",
        path: "orders",
        sdl: "orders(limit: Int = 20): [Order!]!",
        specification: { operation: "orders(limit: Int = 20): [Order!]!" },
      },
      {
        id: "spec-1-createOrder",
        name: "createOrder",
        method: "mutation",
        operationType: "mutation",
        path: "createOrder",
        sdl: "createOrder(name: String!): Order",
        specification: { operation: "createOrder(name: String!): Order" },
      },
    ]);
  });

  it("preserves released 1.8.0 IDs by default when a query and mutation share a field name", async () => {
    const data = await GraphQLSpecificationParser.parseGraphQLContent(`
      type Query { order(id: ID!): String }
      type Mutation { order(id: ID!): Boolean renumber(id: ID!): Boolean }
    `);
    const released = GraphQLSpecificationParser.createOperationsFromGraphQL(data, "billing");
    expect(released.map(({ method, id }) => [method, id])).toEqual([
      ["query", "billing-order"],
      ["mutation", "billing-order"],
      ["mutation", "billing-renumber"],
    ]);

    const typed = GraphQLSpecificationParser.createOperationsFromGraphQL(data, "billing", {
      uniqueOperationIds: true,
    });
    expect(typed.map(({ method, id }) => [method, id])).toEqual([
      ["query", "billing-order"],
      ["mutation", "billing-order-1"],
      ["mutation", "billing-renumber"],
    ]);
  });

  it("keeps query and subscription IDs distinct when uniqueOperationIds is enabled", async () => {
    const data = await GraphQLSpecificationParser.parseGraphQLContent(`
      type Query { order: String }
      type Subscription { order: String }
    `);
    const operations = GraphQLSpecificationParser.createOperationsFromGraphQL(data, "spec-1", {
      uniqueOperationIds: true,
    });
    expect(operations.map(({ id, method }) => ({ id, method }))).toEqual([
      { id: "spec-1-order", method: "query" },
      { id: "spec-1-order-1", method: "subscription" },
    ]);
  });

  it("accepts GraphQL data created before subscriptions were supported", () => {
    const operations = GraphQLSpecificationParser.createOperationsFromGraphQL(
      {
        type: "GRAPHQL",
        schema: "",
        queries: [{ name: "health", sdl: "health: String" }],
        mutations: [],
        types: [],
        scalars: [],
      },
      "spec-1",
    );

    expect(operations.map(({ id }) => id)).toEqual(["spec-1-health"]);
  });

  it("names the failing companion file and line on syntax errors in selectArchiveRoot and parseGraphQLDocuments (F359)", async () => {
    const docs = [
      { path: "orders.graphql", content: "type Query {\n  order(id: ID!): Order\n}" },
      { path: "types.graphql", content: "type Order {\n  id\n}" },
    ];
    expect(() => GraphQLSpecificationParser.selectArchiveRoot(docs)).toThrow(
      /types\.graphql.*line 3/i,
    );
    await expect(GraphQLSpecificationParser.parseGraphQLDocuments(docs)).rejects.toThrow(
      /types\.graphql.*line 3/i,
    );
  });
});
