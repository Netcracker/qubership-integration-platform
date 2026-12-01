jest.mock("vscode", () => ({ Uri: class Uri {} }), { virtual: true });
jest.mock("../response/file/fileApiProvider", () => ({
  fileApi: {},
  setFileApi: jest.fn(),
}));

import { SpecificationTypeDetector } from "../services/SpecificationTypeDetector";
import { SpecificationProcessorService } from "./SpecificationProcessorService";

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
});
