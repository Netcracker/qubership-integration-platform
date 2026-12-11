import Ajv from "ajv";
import { readdirSync, readFileSync } from "fs";
import { join, relative, sep } from "path";
import { parse, stringify } from "yaml";
import {
  getOperationInfo,
  getOperations,
} from "../../../src/web/response/serviceApiRead";
import { seedServiceDocument } from "../../helpers/seedServiceDocument";
import {
  errorMessagesShown,
  postImportGroup,
  resetImportWorkspace,
  serializedFile,
} from "../../helpers/importHarness";
import { seedWorkspace, workspaceTree } from "../../fake-vscode";
import { getApiResponse } from "../../../src/web/response/apiRouter";
import { ApiSpecificationType } from "../../../src/web/api-services/importApiTypes";
import { CIP_DOCUMENT_SCHEMA_URLS } from "../../../src/web/services/cipSchemas";

const CORPUS = join(
  __dirname,
  "../../../../schemas/src/test/resources/conformance",
);
const fixtures = readdirSync(CORPUS, { withFileTypes: true })
  .filter((entry) => entry.isDirectory())
  .map((entry) => entry.name)
  .sort();
const SERVICE_ID = "f7ae0000-0000-4000-8000-000000000000";

function normalizeSchema(value: unknown): unknown {
  if (Array.isArray(value)) {
    return value.map(normalizeSchema);
  }
  if (value !== null && typeof value === "object") {
    return Object.fromEntries(
      Object.entries(value).map(([key, field]) => [
        key,
        key === "required" &&
        Array.isArray(field) &&
        field.every((item) => typeof item === "string")
          ? [...field].sort()
          : normalizeSchema(field),
      ]),
    );
  }
  return value;
}

function emptyToObject(value: unknown): unknown {
  return value ?? {};
}

let ids: ReturnType<typeof resetImportWorkspace>;
beforeEach(() => {
  ids = resetImportWorkspace("f7ae0b00");
});
afterEach(() => ids.restore());

test.each(fixtures)(
  "imports %s from the shared corpus and reads operation schemas",
  async (fixture) => {
    const uri = seedServiceDocument({ id: SERVICE_ID });
    const dir = join(CORPUS, fixture);
    const entries = readdirSync(dir).sort();
    const cases = entries.filter((file) => file.endsWith(".expected.json"));
    expect(cases.length).toBeGreaterThan(0);
    const expectations = cases.map((file) => JSON.parse(readFileSync(join(dir, file), "utf8")));
    const sources = readdirSync(dir, { recursive: true, withFileTypes: true })
      .filter((entry) => entry.isFile())
      .map((entry) => relative(dir, join(entry.parentPath, entry.name)).split(sep).join("/"))
      .filter((file) => !cases.includes(file) && !file.endsWith(".saved.json"))
      .sort();
    const result = await postImportGroup(uri, {
      systemId: SERVICE_ID,
      name: fixture,
      files: sources.map((file) =>
        serializedFile(file, readFileSync(join(dir, file), "utf8")),
      ),
    });
    expect(errorMessagesShown()).toEqual([]);
    expect(result.warningMessage).toBe(expectations.find((expected) => expected.importWarning)?.importWarning);
    const written = Object.entries(workspaceTree()).find(([name]) =>
      name.endsWith(".api.cip.yaml"),
    );
    expect(written).toBeDefined();
    const api = parse(written![1]);
    const operations = await getOperations(uri, api.id);
    expect(api.content.operations.map(({ name }: { name: string }) => name)).toHaveLength(cases.length);
    expect(operations).toHaveLength(cases.length);
    for (const expected of expectations) {
      if (expected.sourceHash) {
        expect(
          api.content.specifications.find(
            (source: { isRoot: boolean }) => source.isRoot,
          )?.sourceHash,
        ).toBe(expected.sourceHash);
      }
      const typed = Object.fromEntries(
        Object.entries(expected.typed).filter(([, value]) => value !== null),
      );
      const matchingOperations = api.content.operations.filter((entry: Record<string, unknown>) =>
        (expected.typed.type !== "wsdl" || entry.name === expected.operationId) &&
        Object.entries(typed).every(([field, value]) => entry[field] === value),
      );
      expect(matchingOperations).toHaveLength(1);
      const [wire] = matchingOperations;
      const operation = operations.find(({ id }) => id === wire.id);
      expect(operation).toMatchObject({ method: expected.method, path: expected.path });
      expect(wire).toMatchObject(typed);
      expect(wire).not.toHaveProperty("requestSchema");
      expect(wire).not.toHaveProperty("responseSchemas");

      const info = await getOperationInfo(uri, operation!.id);
      if ("parameterNames" in expected) {
        const parameters = info.specification.parameters as Array<{ name: string }>;
        expect(parameters.map(({ name }) => name).sort()).toEqual(expected.parameterNames);
      }
      if ("parameters" in expected) {
        expect(info.specification.parameters).toEqual(expected.parameters);
      }
      for (const examples of [expected.schemaExamples, expected.responseSchemaExamples].filter(Boolean)) {
        const { mediaType, responseStatus, accepted, rejected } = examples;
        const media = responseStatus === undefined
          ? info.requestSchema
          : info.responseSchemas[responseStatus];
        const validate = new Ajv({ strict: false }).compile((media as Record<string, object>)[mediaType]);
        for (const value of accepted) {
          expect(validate(value)).toBe(true);
        }
        for (const value of rejected) {
          expect(validate(value)).toBe(false);
        }
      }
      if (!expected.schemaExamples || "requestSchema" in expected) {
        expect(normalizeSchema(info.requestSchema)).toEqual(
          normalizeSchema(emptyToObject(expected.requestSchema)),
        );
      }
      if (!expected.schemaExamples || "responseSchemas" in expected) {
        expect(normalizeSchema(info.responseSchemas)).toEqual(
          normalizeSchema(emptyToObject(expected.responseSchemas)),
        );
      }
      if (expected.typed.type === "protobuf") {
        const { "x-grpc": grpcMetadata, ...specification } =
          info.specification;
        if ("specification" in expected) {
          expect(specification).toEqual(emptyToObject(expected.specification));
        }
        expect(grpcMetadata).toMatchObject({
          servicePath: expected.path,
          methodName: expected.method,
          requestStream: false,
          responseStream: false,
        });
      } else if ("specification" in expected) {
        expect(info.specification).toEqual(
          emptyToObject(expected.specification),
        );
      }
    }
  },
);

test("reads GraphQL operation paths when the API file omits SDL", async () => {
  const uri = seedServiceDocument({ id: SERVICE_ID, protocol: ApiSpecificationType.GRAPHQL });
  const fixture = join(CORPUS, "graphql-subscription");
  const modelId = "events-v1";
  const source = "source-events/events.graphql";
  const apiPath = `services/${SERVICE_ID}/${modelId}.api.cip.yaml`;
  const expected = ["health", "orderChanged"].map((name) => ({
    name,
    ...JSON.parse(readFileSync(join(fixture, `${name}.expected.json`), "utf8")),
  }));
  const api = stringify({
    $schema: CIP_DOCUMENT_SCHEMA_URLS.API,
    id: modelId,
    name: "Events",
    content: {
      specificationType: "graphql",
      version: "1.0.0",
      operations: expected.map(({ name, method }) => ({
        id: `${modelId}-${name}`, name, type: "graphql", operationType: method,
      })),
      specifications: [{ filePath: source, isRoot: true }],
    },
  });
  seedWorkspace({
    [apiPath]: api,
    [`services/${SERVICE_ID}/events.api-group.cip.yaml`]: stringify({
      $schema: CIP_DOCUMENT_SCHEMA_URLS.API_GROUP,
      id: "events",
      name: "Events",
      content: { parentId: SERVICE_ID, apis: [modelId] },
    }),
    [`services/${SERVICE_ID}/resources/${source}`]: readFileSync(join(fixture, "source.input.graphql"), "utf8"),
  });

  const operations = await getApiResponse({
    type: "getOperations", payload: modelId, requestId: "event-operations",
  }, uri);

  for (const { name, method, path, specification } of expected) {
    const id = `${modelId}-${name}`;
    expect(operations).toContainEqual(expect.objectContaining({ id, method, path }));
    const info = await getApiResponse({ type: "getOperationInfo", payload: id, requestId: id }, uri);
    expect(info).toMatchObject({ id, specification });
  }
  expect(workspaceTree()[apiPath]).toBe(api);
});

test.each(["field names", "SDL"])("reads historical GraphQL operations stored with %s", async (paths) => {
  const uri = seedServiceDocument({ id: SERVICE_ID });
  const dir = join(CORPUS, "graphql-historical");
  const saved = JSON.parse(readFileSync(join(dir, "operations.saved.json"), "utf8")) as {
    operations: { name: string; method: string; path: string; specification: { operation: string } }[];
    replacementSource: string;
  };
  const filename = "source-graphql/schema.graphql";
  const service = `services/${SERVICE_ID}`;
  const sourceFile = `${service}/resources/${filename}`;
  seedWorkspace({
    [sourceFile]: readFileSync(join(dir, "source.input.graphql"), "utf8"),
    [`${service}/audit.api.cip.yaml`]: stringify({
      id: "audit",
      name: "Audit",
      content: {
        specificationType: "graphql",
        specifications: [{ filePath: filename, isRoot: true }],
        operations: saved.operations.map(({ name, method, path, specification }) => ({
          id: name,
          name,
          type: "graphql",
          operationType: method,
          sdl: paths === "SDL" ? specification.operation : path,
          specification,
        })),
      },
    }),
  });
  for (const { name, specification } of saved.operations) {
    await expect(getOperationInfo(uri, name)).resolves.toEqual({
      id: name, specification, requestSchema: {}, responseSchemas: {},
    });
  }

  seedWorkspace({ [sourceFile]: saved.replacementSource });
  for (const { name, method, specification } of saved.operations) {
    await expect(getOperationInfo(uri, name)).rejects.toThrow(
      `Cannot extract schemas from "${filename}" for operation ${name}: No matching ${method} field for ${specification.operation}`,
    );
  }
});
