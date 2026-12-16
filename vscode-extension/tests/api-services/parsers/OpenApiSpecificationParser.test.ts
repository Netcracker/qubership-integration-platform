import Ajv from "ajv";
import { OpenApiSpecificationParser } from "../../../src/web/api-services/parsers/OpenApiSpecificationParser";

const info = { title: "Orders", version: "1.0.0" };
const selected = { path: "/orders", method: "get" };

describe("OpenAPI operation schemas", () => {
  test.each([
    { items: false, extra: false },
    { items: { type: "string" }, extra: true },
    { items: undefined, extra: true },
  ])("converts tuple positions and trailing items ($items) to Draft 7", async ({ items, extra }) => {
    const number = { $ref: "#/components/schemas/Coordinate" };
    const schema = { type: "array", minItems: 2, prefixItems: [number, number], items };
    const response = { description: "Coordinates", content: { "application/json": { schema } } };
    const spec = {
      openapi: "3.1.0", info,
      paths: { "/orders": { get: { responses: { "200": response } } } },
      components: { schemas: { Coordinate: { type: "number" } } },
    };
    for (const operation of [undefined, selected]) {
      const parsed = await OpenApiSpecificationParser.parseOpenApiContent(
        JSON.stringify(spec), undefined, "orders.json", [], operation,
      );
      const [order] = OpenApiSpecificationParser.createOperationsFromOpenApi(parsed, "orders", operation);
      const result = order.responseSchemas["200"]["application/json"];
      const validate = new Ajv({ strict: false }).compile(result);
      expect(validate([1, 2])).toBe(true);
      expect(validate([1, 2, "label"])).toBe(extra);
      expect(validate([1, 2, 3])).toBe(items === undefined);
      expect(validate(["x", 2])).toBe(false);
      expect(validate([1])).toBe(false);
      expect(result).not.toHaveProperty("prefixItems");
    }
  });

  test.each(["uploaded", "reopened"])("preserves shared Swagger responses when %s", async (mode) => {
    const responses = Object.fromEntries(["400", "409", "default"].map((status) =>
      [status, { $ref: "./error.json" }],
    ));
    const spec = { swagger: "2.0", info, paths: { "/orders": { get: { responses } } } };
    const documents = [{
      path: "error.json",
      text: JSON.stringify({ description: "Invalid order", schema: { type: "integer", minimum: 1 } }),
    }];
    const operation = mode === "reopened" ? selected : undefined;
    const parsed = await OpenApiSpecificationParser.parseOpenApiContent(
      JSON.stringify(spec), undefined, "orders.json", documents, operation,
    );

    const [order] = OpenApiSpecificationParser.createOperationsFromOpenApi(parsed, "orders", operation);
    expect(order.responseSchemas).toMatchObject({
      "400": { "application/json": { minimum: 1 } },
      "409": { "application/json": { minimum: 1 } },
      default: { "application/json": { minimum: 1 } },
    });
  });

  test("opens a Swagger operation when an unrelated POST parameter is missing", async () => {
    const spec = {
      swagger: "2.0",
      info,
      paths: {
        "/orders": {
          get: { responses: { "200": { description: "Orders", schema: { type: "integer", minimum: 1 } } } },
          post: {
            parameters: [{ $ref: "#/parameters/RemovedLimit" }],
            responses: { "200": { description: "Order" } },
          },
        },
      },
    };
    const parsed = await OpenApiSpecificationParser.parseOpenApiContent(
      JSON.stringify(spec), undefined, "orders.json", [], selected,
    );

    const [order] = OpenApiSpecificationParser.createOperationsFromOpenApi(parsed, "orders", selected);
    expect(order.responseSchemas["200"]["application/json"]).toMatchObject({ minimum: 1 });
  });

  test.each(["direct", "conditional"])("retains a %s dependent schema from a companion", async (shape) => {
    const dependentSchemas = { creditCard: { $ref: "./billing.json" } };
    const dependent = shape === "conditional" ? { then: { dependentSchemas } } : { dependentSchemas };
    const spec = {
      openapi: "3.1.0",
      info,
      paths: {
        "/orders": { get: { responses: { "200": { description: "Order", content: {
          "application/json": { schema: { type: "object", ...dependent } },
        } } } } },
      },
    };
    const documents = [{ path: "billing.json", text: JSON.stringify({ required: ["billingAddress"] }) }];
    const parsed = await OpenApiSpecificationParser.parseOpenApiContent(
      JSON.stringify(spec), undefined, "orders.json", documents, selected,
    );

    const [order] = OpenApiSpecificationParser.createOperationsFromOpenApi(parsed, "orders", selected);
    const schema = order.responseSchemas["200"]["application/json"];
    const constraint = shape === "conditional" ? schema.then : schema;
    expect(constraint.allOf).toContainEqual({
      if: { type: "object", required: ["creditCard"] },
      then: { $ref: "#/definitions/billing" },
    });
    expect(schema.definitions.billing).toMatchObject({ required: ["billingAddress"] });
  });
});
