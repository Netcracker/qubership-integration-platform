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
        path: "orders(limit: Int = 20): [Order!]!",
        sdl: "orders(limit: Int = 20): [Order!]!",
        specification: { operation: "orders(limit: Int = 20): [Order!]!" },
      },
      {
        id: "spec-1-createOrder",
        name: "createOrder",
        method: "mutation",
        operationType: "mutation",
        path: "createOrder(name: String!): Order",
        sdl: "createOrder(name: String!): Order",
        specification: { operation: "createOrder(name: String!): Order" },
      },
    ]);
  });

  it("keeps query and subscription IDs distinct for the same field name", async () => {
    const data = await GraphQLSpecificationParser.parseGraphQLContent(`
      type Query { order: String }
      type Subscription { order: String }
    `);
    const operations = GraphQLSpecificationParser.createOperationsFromGraphQL(data, "spec-1");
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
});
