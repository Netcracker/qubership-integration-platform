import Ajv from "ajv";
import { walkSync } from "@nodelib/fs.walk";
import { parse as parseYaml } from "yaml";
import * as fs from "node:fs";

type Document = {
  path: string;
  content: string;
};

function getDocuments(directory: string, suffix: string): Document[] {
  return walkSync(directory)
    .filter((entry) => entry.path.endsWith(suffix))
    .map((entry) => entry.path)
    .map((path) => ({
      path,
      content: fs.readFileSync(path, "utf8"),
    }));
}

function getSchemas(): any[] {
  return getDocuments("src/main/resources/conf-model", ".schema.yaml");
}

function getSamples(): any[] {
  return getDocuments("src/test/resources/samples", ".yaml");
}

function getSchema(content: string): string {
  return content
    .split("\n")[0]
    ?.replace(/#\s*\$schema:\s*/, "")
    .trim();
}

test("Test schemas conformance", () => {
  const ajv = new Ajv({
    verbose: true,
    allErrors: true,
    discriminator: true,
  });
  const draft7Schema = ajv.getSchema("http://json-schema.org/draft-07/schema");
  expect(draft7Schema).toBeDefined();
  getSchemas()
    .map((document) => document.content)
    .map((content) => parseYaml(content))
    .forEach((schema) => {
      ajv.addSchema(schema, schema["$id"]);
      expect(draft7Schema!(schema)).toBeTruthy();
    });
});

describe("Test schemas over samples", () => {
  let ajv: Ajv;

  beforeAll(() => {
    ajv = new Ajv({
      verbose: true,
      allErrors: true,
      discriminator: true,
      keywords: ["subtype", "resourceType", "metaInfo", "$refSchema"]
    });
    getSchemas()
      .map((document) => document.content)
      .map((content) => parseYaml(content))
      .forEach((sch) => ajv.addSchema(sch, sch["$id"]));
  });

  test("requires an address only for a manual environment", () => {
    const schema = "http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/common-properties/environment";
    const environment = { id: "local", name: "Local" };
    expect(ajv.validate(schema, environment)).toBe(false);
    expect(ajv.errors?.map(({ params }) => params.missingProperty)).toEqual(["sourceType"]);
    expect(ajv.validate(schema, { ...environment, sourceType: "MANUAL" })).toBe(false);
    expect(ajv.errors).toContainEqual(expect.objectContaining({ params: { missingProperty: "address" } }));
    expect(ajv.validate(schema, { ...environment, sourceType: "MAAS_BY_CLASSIFIER" })).toBe(true);
  });

  test.each([
    { type: "openapi", id: "get-order", path: "/orders", method: "get" },
    { type: "graphql", id: "get-order", name: "order", operationType: "query" },
  ])("reports only the missing format for a $type operation", (operation) => {
    const schema = "http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/api";
    const document = {
      $schema: schema,
      id: "orders",
      name: "Orders",
      content: { specifications: [{ filePath: "orders.yaml" }], operations: [operation] },
    };

    expect(ajv.validate(schema, document)).toBe(false);
    expect(ajv.errors?.map(({ keyword, instancePath, params }) => ({ keyword, instancePath, params }))).toEqual([
      { keyword: "required", instancePath: "/content", params: { missingProperty: "specificationType" } },
    ]);
  });

  test.each(
    getSamples().map((document) => {
      const content = parseYaml(document.content);
      const schema = content["$schema"] ?? getSchema(document.content);
      return [schema, document.path, parseYaml(document.content)];
    }),
  )(
    "Test schema %s over sample %s",
    (schema: string, path: string, sample: any) => {
      const result = ajv.validate(schema, sample);
      const expected = !path.endsWith("__SHOULD_FAIL.yaml");
      if (result !== expected) {
        throw new Error(
          `Schema validation mismatch for ${path}: ${ajv.errorsText() || "unknown error"}`,
        );
      }
      expect(result).toBe(expected);
    },
  );
});
