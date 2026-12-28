jest.mock("vscode", () => ({ Uri: class Uri {} }), { virtual: true });
jest.mock("../response/file/fileApiProvider", () => ({
  fileApi: {},
  setFileApi: jest.fn(),
}));

import { SpecificationTypeDetector } from "../services/SpecificationTypeDetector";
import { SpecificationProcessorService } from "./SpecificationProcessorService";
import * as structuredContentParser from "./parsers/structuredContentParser";

const OPENAPI_32 = JSON.stringify({
  openapi: "3.2.0",
  info: { title: "Test 3.2", version: "1.0.0" },
  paths: {
    "/things": {
      post: {
        operationId: "createThing",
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
});

function group(): any {
  return { id: "g1", name: "Group", specifications: [] };
}

function specFile(content: string, name: string): File {
  return new File([content], name, { type: "application/json" });
}

describe("SpecificationProcessorService", () => {
  it("propagates the OpenAPI 3.2 bridge warning and drops the QUERY operation", async () => {
    const service = new SpecificationProcessorService();
    const target = group();

    const warnings = await service.processSpecificationFiles(
      target,
      [specFile(OPENAPI_32, "api.json")],
      "sys1",
    );

    expect(warnings).toEqual(expect.arrayContaining([expect.stringContaining("3.2")]));
    expect(target.specifications).toHaveLength(1);

    const specification = target.specifications[0];
    const names = specification.operations.map((o: any) => o.name);
    expect(names).toContain("createThing");
    expect(names).not.toContain("queryThings");
  });

  it("classifies the OpenAPI files once when dependencies precede the root", async () => {
    const service = new SpecificationProcessorService();
    const target = group();
    const parse = jest.spyOn(SpecificationTypeDetector, "parse");
    try {
      const dependencies = ["order", "customer", "address"].map((name) =>
        specFile(JSON.stringify({ title: name, type: "object" }), `${name}.json`),
      );
      await service.processSpecificationFiles(target, [...dependencies, specFile(OPENAPI_32, "api.json")], "sys1");

      expect(target.specifications).toHaveLength(1);
      for (const file of dependencies) {
        const content = await file.text();
        expect(parse.mock.calls.filter(([input]) => input === content)).toHaveLength(1);
      }
    } finally {
      parse.mockRestore();
    }
  });

  it("returns no warnings for a clean OpenAPI 3.0 import", async () => {
    const service = new SpecificationProcessorService();
    const target = group();

    const warnings = await service.processSpecificationFiles(
      target,
      [
        specFile(
          JSON.stringify({
            openapi: "3.0.0",
            info: { title: "ok", version: "1.0.0" },
            paths: {
              "/p": { get: { operationId: "getP", responses: { "200": { description: "OK" } } } },
            },
          }),
          "ok.json",
        ),
      ],
      "sys1",
    );

    expect(warnings).toEqual([]);
    expect(target.specifications).toHaveLength(1);
  });

  it("isolates relative schema $id across loose OpenAPI 3.1 versions", async () => {
    const service = new SpecificationProcessorService();
    const target = group();
    const makeDoc = (version: string, type: string) =>
      JSON.stringify({
        openapi: "3.1.0",
        info: { title: "Payments", version },
        paths: {
          "/amount": {
            get: {
              operationId: "getAmount",
              responses: {
                "200": {
                  description: "OK",
                  content: {
                    "application/json": {
                      schema: { $ref: "./amount" },
                    },
                  },
                },
              },
            },
          },
        },
        components: {
          schemas: {
            Amount: { $id: "./amount", type },
          },
        },
      });

    await service.processSpecificationFilesWithSources(
      target,
      [specFile(makeDoc("1.0", "integer"), "a.json"), specFile(makeDoc("2.0", "string"), "b.json")],
      "sys1",
    );

    expect(target.specifications).toHaveLength(2);
    const v1 = target.specifications.find((s: any) => s.version === "1.0");
    const v2 = target.specifications.find((s: any) => s.version === "2.0");
    expect(JSON.stringify(v1.operations[0].responseSchemas["200"]["application/json"])).toContain('"type":"integer"');
    expect(JSON.stringify(v2.operations[0].responseSchemas["200"]["application/json"])).toContain('"type":"string"');
  });

  it("isolates absolute schema $id with $anchor across loose OpenAPI 3.1 versions and resolves companion by $id", async () => {
    const service = new SpecificationProcessorService();
    const target = group();
    const makeDoc = (version: string, type: string) =>
      JSON.stringify({
        openapi: "3.1.0",
        info: { title: "Payments", version },
        paths: {
          "/amount": {
            get: {
              operationId: "getAmount",
              responses: {
                "200": {
                  description: "OK",
                  content: {
                    "application/json": {
                      schema: {
                        type: "object",
                        properties: {
                          own: { $ref: "https://example.com/schemas/amount#amt" },
                          shared: { $ref: "https://example.com/schemas/currency" },
                        },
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
            Amount: {
              $id: "https://example.com/schemas/amount",
              $defs: {
                Value: { $anchor: "amt", type },
              },
            },
          },
        },
      });
    const companion = specFile(
      JSON.stringify({
        $id: "https://example.com/schemas/currency",
        type: "string",
        enum: ["USD", "EUR"],
      }),
      "defs/currency-schema.json",
    );

    await service.processSpecificationFilesWithSources(
      target,
      [
        specFile(makeDoc("1.0", "integer"), "a.json"),
        specFile(makeDoc("2.0", "boolean"), "b.json"),
        companion,
      ],
      "sys1",
    );

    expect(target.specifications).toHaveLength(2);
    const v1Schema = JSON.stringify(
      target.specifications.find((s: any) => s.version === "1.0").operations[0].responseSchemas["200"]["application/json"],
    );
    const v2Schema = JSON.stringify(
      target.specifications.find((s: any) => s.version === "2.0").operations[0].responseSchemas["200"]["application/json"],
    );
    expect(v1Schema).toContain('"type":"integer"');
    expect(v1Schema).toContain('"USD"');
    expect(v2Schema).toContain('"type":"boolean"');
    expect(v2Schema).toContain('"USD"');
  });

  it("parses loose OpenAPI 3.1 selections in linear time instead of O(N^2)", async () => {
    const service = new SpecificationProcessorService();
    const target = group();
    const companion = specFile(
      JSON.stringify({
        $id: "https://example.com/shared/money",
        type: "number",
      }),
      "defs/money.json",
    );
    const rootFiles = Array.from({ length: 15 }, (_, index) =>
      specFile(
        JSON.stringify({
          openapi: "3.1.0",
          info: { title: `API ${index}`, version: `${index + 1}.0.0` },
          paths: {
            "/pay": {
              get: {
                operationId: `pay${index}`,
                responses: {
                  "200": {
                    description: "OK",
                    content: {
                      "application/json": {
                        schema: { $ref: "https://example.com/shared/money" },
                      },
                    },
                  },
                },
              },
            },
          },
        }),
        `api-${index}.json`,
      ),
    );

    const parseSpy = jest.spyOn(structuredContentParser, "parseStructuredContent");
    try {
      await service.processSpecificationFilesWithSources(target, [...rootFiles, companion], "sys1");
      expect(target.specifications).toHaveLength(15);
      // 16 files parsed for detection + 16 files parsed once in OpenApiSourceCache + 15 version reads = 47 (O(N)),
      // far below the O(N^2) ~480+ parses when each root reparsed every sibling.
      expect(parseSpy.mock.calls.length).toBeLessThan(80);
    } finally {
      parseSpy.mockRestore();
    }
  });

  it("derives AsyncAPI environment candidates only from eligible operation servers (F334)", () => {
    const service = new SpecificationProcessorService();
    const specData = {
      asyncapi: "3.0.0",
      info: { title: "Orders", version: "1.0.0" },
      servers: {
        unusedKafka: { url: "kafka.example.test:9092", protocol: "kafka" },
        activeAmqp: { url: "amqp.example.test:5672", protocol: "amqp" },
      },
      channels: {
        "orders.created": {
          servers: ["activeAmqp"],
          publish: { operationId: "publishOrder" },
        },
      },
    };
    const candidates = service.extractEnvironmentCandidates(specData);
    expect(candidates).toEqual([
      { name: "activeAmqp", address: "amqp.example.test:5672", protocol: "AMQP" },
    ]);
  });

  test.each(["with an unrelated literal server", "as the sole server"])("uses a Kafka server reference %s", (layout) => {
    const service = new SpecificationProcessorService();
    const candidates = service.extractEnvironmentCandidates({
      asyncapi: "2.6.0",
      servers: {
        production: { $ref: "#/components/servers/kafka" },
        ...(layout === "with an unrelated literal server" && {
          unused: { url: "amqp.example.test:5672", protocol: "amqp" },
        }),
      },
      components: {
        servers: { kafka: { url: "kafka.example.test:9092", protocol: "kafka" } },
      },
      channels: {
        orders: { servers: ["production"], publish: { operationId: "sendOrder" } },
      },
    });

    expect(candidates).toEqual([
      { name: "production", address: "kafka.example.test:9092", protocol: "KAFKA" },
    ]);
  });

  it("uses the root version when an archived OpenAPI Path Item has another version", async () => {
    const target = group();
    const root = specFile(JSON.stringify({
      openapi: "3.1.0",
      info: { title: "Orders", version: "2.0.0" },
      paths: { "/orders": { $ref: "shared.json#/paths/~1orders" } },
    }), "orders.json");
    const shared = specFile(JSON.stringify({
      openapi: "3.1.0",
      info: { title: "Shared", version: "3.0.0" },
      paths: { "/orders": { get: { operationId: "listOrders", responses: { "204": { description: "OK" } } } } },
    }), "shared.json");

    await new SpecificationProcessorService().processSpecificationFilesWithSources(
      target, [shared, root], "sys1", undefined, undefined, { archiveUpload: true },
    );

    expect(target.specifications).toEqual([
      expect.objectContaining({ version: "2.0.0", operations: [expect.objectContaining({ name: "listOrders" })] }),
    ]);
  });

  it("chooses the Query source version for a split GraphQL archive", async () => {
    const target = group();

    await new SpecificationProcessorService().processSpecificationFilesWithSources(
      target,
      [specFile("type Mutation { cancel: Boolean }", "a-mutations.graphql"),
       specFile("type Query { orders: [String] }", "z-orders-v2.0.0.graphql")],
      "sys1",
      undefined,
      undefined,
      { archiveUpload: true },
    );

    expect(target.specifications.map(({ version }: { version: string }) => version)).toEqual(["2.0.0"]);
  });

  it("includes failing filename and line number on Protobuf syntax errors in multi-file uploads (F360)", async () => {
    const service = new SpecificationProcessorService();
    const group: any = { id: "g1", name: "Orders", specifications: [] };
    const validService = new File(
      [
        `syntax = "proto3";\npackage orders;\nimport "events.proto";\nservice Orders { rpc Send (Event) returns (Event); }`,
      ],
      "orders.proto",
    );
    const brokenCompanion = new File(
      [`syntax = "proto3";\npackage orders;\nmessage Event {\n  string id = ;\n}`],
      "events.proto",
    );
    await expect(
      service.processSpecificationFilesWithSources(
        group,
        [validService, brokenCompanion],
        "sys1",
        undefined,
        undefined,
        { archiveUpload: true },
      ),
    ).rejects.toThrow(/events\.proto.*line 4|line 4.*events\.proto/i);

    await expect(
      service.processSpecificationFilesWithSources(
        group,
        [validService, brokenCompanion],
        "sys1",
        undefined,
        undefined,
        { archiveUpload: false },
      ),
    ).rejects.toThrow(/events\.proto.*line 4|line 4.*events\.proto/i);
  });
});
