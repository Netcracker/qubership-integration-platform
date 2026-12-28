// What the user is told when a specification import is refused, driven end to end through the
// router over the Jest fake of `vscode`, as `tests/web/import/soap.test.ts` drives a successful
// SOAP import.
//
// Once an import ID exists, refusals return a terminal result that polling can retrieve. The
// webview shows the failure reason and lets the user correct the input. Request validation and
// service or group lookup can also reject before an import ID exists.
import JSZip = require("jszip");
import { TextReader, Uint8ArrayWriter, ZipWriter } from "@zip.js/zip.js";
import type { ExtensionContext, Uri } from "vscode";
import * as yaml from "yaml";
import { seedWorkspace, workspaceTree, workspaceUri } from "../../fake-vscode";
import type { FrozenIds } from "../../helpers/freezeSourceIds";
import {
  errorMessagesShown,
  fixtureFile,
  fixtureText,
  postImportGroup,
  resetImportWorkspace,
  serializedFile,
} from "../../helpers/importHarness";
import { seedServiceDocument, serviceFilePath } from "../../helpers/seedServiceDocument";
import { postImportVersion } from "../../helpers/importHarness";
import { getApiResponse } from "../../../src/web/response/apiRouter";
import { ApiSpecificationType } from "../../../src/web/api-services/importApiTypes";
import type { SerializedFile } from "../../../src/web/api-services/importApiTypes";
import { IntegrationSystemType } from "../../../src/web/api-services/servicesTypes";

// Its own service id and frozen prefix, as each golden case has: nothing here reaches the catalog,
// but a shared id would make a failure here read as a failure there.
const SERVICE_ID = "7e110000-0000-4000-8000-000000000000";
const ID_PREFIX = "7e11fa11";
const IMPORT_ID = `${ID_PREFIX}-0000-4000-8000-000000000001`;

const GROUP_NAME = "orders";
const GROUP_ID = `${SERVICE_ID}-${GROUP_NAME}`;
const SPECIFICATION_ID = `${GROUP_ID}-1.0.0`;
const SERVICE_DIR = `services/${SERVICE_ID}`;
const SERVICE_FILE = serviceFilePath(SERVICE_ID);

function importGroup(
  serviceFileUri: Uri | undefined,
  files: SerializedFile[],
  systemId = SERVICE_ID,
) {
  return postImportGroup(serviceFileUri, { systemId, name: GROUP_NAME, files });
}

function pollImport(serviceFileUri: Uri, importId: string) {
  return getApiResponse(
    { type: "getImportSpecificationResult", payload: { importId } } as any,
    serviceFileUri,
    {} as ExtensionContext,
  );
}

describe("a refused specification import", () => {
  let frozen: FrozenIds;
  // Every case here triggers a logged error on purpose, each with a stack trace.
  let consoleError: jest.SpyInstance;

  beforeEach(() => {
    frozen = resetImportWorkspace(ID_PREFIX);
    consoleError = jest.spyOn(console, "error").mockImplementation(() => {});
  });

  afterEach(() => {
    frozen.restore();
    consoleError.mockRestore();
  });

  test("requires Add API Version to import into an existing group", async () => {
    const service = seedServiceDocument({ id: SERVICE_ID });
    const source = fixtureText("orders-openapi.yaml");
    const first = await importGroup(service, [serializedFile("orders.yaml", source)]);
    expect(first.errorMessage).toBeUndefined();
    const before = workspaceTree();
    const files = [serializedFile("orders-v2.yaml", source.replace(/\bversion:[^\n]+/, 'version: "2.0.0"'))];
    const duplicate = await importGroup(service, files);
    expect(duplicate.errorMessage).toBe('API group "orders" already exists. Open that group and choose Add API Version.');
    expect(workspaceTree()).toEqual(before);
    const next = await postImportVersion(service, { systemId: SERVICE_ID, specificationGroupId: GROUP_ID, files });
    expect(next.errorMessage).toBeUndefined();
    expect(workspaceTree()[`${SERVICE_DIR}/${GROUP_ID}-2.0.0.api.cip.yaml`]).toBeDefined();
  });

  describe("rejects before the import starts", () => {
    test("when the request carries no files", async () => {
      const serviceFileUri = seedServiceDocument({ id: SERVICE_ID });
      const seeded = workspaceTree();

      await expect(importGroup(serviceFileUri, [])).rejects.toThrow(
        "Invalid import request: At least one file is required",
      );

      // `validateImportRequest` runs ahead of the `importId`, so not even a uuid is minted.
      expect(frozen.issued).toEqual([]);
      expect(workspaceTree()).toEqual(seeded);
      expect(errorMessagesShown()).toEqual([]);
    });

    test("when no workspace file carries the system id", async () => {
      const serviceFileUri = seedServiceDocument({ id: SERVICE_ID });
      const seeded = workspaceTree();

      await expect(
        importGroup(serviceFileUri, [fixtureFile("orders.wsdl")], "no-such-system"),
      ).rejects.toThrow("System with id no-such-system not found");

      expect(frozen.issued).toEqual([]);
      expect(workspaceTree()).toEqual(seeded);
      expect(errorMessagesShown()).toEqual([]);
    });

    test("when the group a specification is imported into does not exist", async () => {
      // The third rejecting message, raised in `importSpecification` rather than in
      // `importSpecificationGroup`: `getSpecificationGroupById` resolves the id through
      // `fileApi.findFileById`, finds no document, logs and returns `null`. Nothing here creates
      // the group file, so this is the refusal a second import into a deleted group reaches.
      const serviceFileUri = seedServiceDocument({ id: SERVICE_ID });
      const seeded = workspaceTree();

      await expect(
        getApiResponse(
          {
            type: "importSpecification",
            payload: {
              specificationGroupId: GROUP_ID,
              systemId: SERVICE_ID,
              files: [fixtureFile("orders.wsdl")],
            },
          } as any,
          serviceFileUri,
          {} as ExtensionContext,
        ),
      ).rejects.toThrow(`API group with id ${GROUP_ID} not found`);

      // The lookup runs ahead of `runImport`, so no uuid is minted and the user is shown nothing.
      expect(frozen.issued).toEqual([]);
      expect(workspaceTree()).toEqual(seeded);
      expect(errorMessagesShown()).toEqual([]);
    });
  });

  describe("resolves before the service file is rewritten", () => {
    test("a missing OpenAPI response file leaves the workspace unchanged", async () => {
      const service = seedServiceDocument({ id: SERVICE_ID });
      const before = workspaceTree();
      const definition = {
        openapi: "3.0.3",
        info: { title: "Orders", version: "1.0.0" },
        paths: { "/orders": { get: { responses: { "200": { $ref: "./responses/order.yaml" } } } } },
      };

      const result = await importGroup(service, [
        serializedFile("orders.json", JSON.stringify(definition)),
      ]);

      expect(result.errorMessage).toContain("responses/order.yaml");
      await expect(pollImport(service, result.id)).resolves.toMatchObject({
        done: true,
        errorMessage: result.errorMessage,
      });
      expect(workspaceTree()).toEqual(before);
    });

    test.each([false, true])("refuses OpenAPI and GraphQL in one group (GraphQL first: %s)", async (graphqlFirst) => {
      const serviceFileUri = seedServiceDocument({ id: SERVICE_ID });
      const seeded = workspaceTree();
      const http = fixtureFile("orders-openapi.yaml");
      const graphql = serializedFile("orders-2.0.0.graphql", fixtureText("orders.graphql"));
      const files = graphqlFirst ? [graphql, http] : [http, graphql];

      const result = await importGroup(serviceFileUri, files);

      const message = `Files "${files[0].name}" and "${files[1].name}" use different API formats. Import each format separately.`;
      await expect(pollImport(serviceFileUri, result.id)).resolves.toEqual({
        ...result,
        errorMessage: message,
      });
      expect(result).toMatchObject({ done: true, specificationGroupId: "", warningMessage: message });
      expect(workspaceTree()).toEqual(seeded);
      expect(errorMessagesShown()).toEqual([]);
    });

    test("refuses OpenAPI and AsyncAPI over HTTP in one group", async () => {
      const serviceFileUri = seedServiceDocument({ id: SERVICE_ID });
      const seeded = workspaceTree();
      const asyncApi = fixtureText("orders-asyncapi.yaml")
        .replace("protocol: kafka", "protocol: http")
        .replace("version: 1.0.0", "version: 2.0.0");

      const result = await importGroup(serviceFileUri, [
        fixtureFile("orders-openapi.yaml"),
        serializedFile("orders-asyncapi.yaml", asyncApi),
      ]);

      expect(result.warningMessage).toContain('Files "orders-openapi.yaml" and "orders-asyncapi.yaml" use different API formats.');
      expect(workspaceTree()).toEqual(seeded);
    });

    test("refuses Kafka and AMQP AsyncAPI versions in one group", async () => {
      const serviceFile = seedServiceDocument({ id: SERVICE_ID });
      const before = workspaceTree();
      const kafka = fixtureText("orders-asyncapi.yaml");
      const amqp = kafka
        .replace("protocol: kafka", "protocol: amqp")
        .replace("version: 1.0.0", "version: 2.0.0");

      const result = await importGroup(serviceFile, [
        serializedFile("orders-kafka.yaml", kafka),
        serializedFile("orders-amqp.yaml", amqp),
      ]);

      const message = 'Files "orders-kafka.yaml" and "orders-amqp.yaml" use different API protocols. Select files for one protocol.';
      await expect(pollImport(serviceFile, result.id)).resolves.toEqual({
        ...result,
        errorMessage: message,
      });
      expect(result).toMatchObject({ done: true, specificationGroupId: "", warningMessage: message });
      expect(errorMessagesShown()).toEqual([]);
      expect(workspaceTree()).toEqual(before);
    });

    test("when no protocol can be detected from the posted file", async () => {
      const serviceFileUri = seedServiceDocument({ id: SERVICE_ID });
      const seeded = workspaceTree();

      const result = await importGroup(serviceFileUri, [
        serializedFile("notes.txt", "just a note\n"),
      ]);

      expect(result).toEqual({
        id: IMPORT_ID,
        // Empty, not the group id: `runImport` raised this before the group was created.
        specificationGroupId: "",
        done: true,
        errorMessage: "Unsupported specification format: unable to detect protocol",
        warningMessage: "Unsupported specification format: unable to detect protocol",
      });
      expect(workspaceTree()).toEqual(seeded);
      expect(errorMessagesShown()).toEqual([]);
    });

    test("a damaged ZIP reports the archive name and recovery action without writing the group", async () => {
      const serviceFileUri = seedServiceDocument({ id: SERVICE_ID });
      const seeded = workspaceTree();

      const result = await importGroup(serviceFileUri, [
        serializedFile("orders.zip", "PK\u0003\u0004 not really an archive"),
      ]);

      const message =
        'ZIP archive "orders.zip" is incomplete or damaged. Download it again or create a new ZIP and retry.';
      expect(result).toEqual({
        id: IMPORT_ID,
        specificationGroupId: "",
        done: true,
        errorMessage: message,
        warningMessage: message,
      });
      expect(workspaceTree()).toEqual(seeded);
      expect(errorMessagesShown()).toEqual([]);
    });

    test("a password-protected ZIP reports the archive name and password recovery action", async () => {
      const serviceFileUri = seedServiceDocument({ id: SERVICE_ID });
      const seeded = workspaceTree();
      const writer = new ZipWriter(new Uint8ArrayWriter(), { useWebWorkers: false });
      await writer.add("payments.yaml", new TextReader(fixtureText("orders-openapi.yaml")), { password: "fixture" });
      const bytes = Uint8Array.from(await writer.close());
      const result = await importGroup(serviceFileUri, [
        { name: "payments.zip", type: "application/zip", lastModified: 0, size: bytes.length, content: bytes.buffer },
      ]);

      const message = 'ZIP archive "payments.zip" is password-protected. Create a ZIP without a password and retry.';
      expect(result).toEqual({
        id: IMPORT_ID,
        specificationGroupId: "",
        done: true,
        errorMessage: message,
        warningMessage: message,
      });
      expect(workspaceTree()).toEqual(seeded);
      expect(errorMessagesShown()).toEqual([]);
    });

    test("an unexpected ZIP read failure uses the fallback message", async () => {
      const serviceFileUri = seedServiceDocument({ id: SERVICE_ID });
      const seeded = workspaceTree();
      const loadSpy = jest.spyOn(JSZip, "loadAsync").mockRejectedValueOnce(
        new Error("I/O failure"),
      );

      try {
        const zipBytes = new Uint8Array([0x50, 0x4b, 0x03, 0x04]).buffer;
        const result = await importGroup(serviceFileUri, [
          { name: "orders.zip", type: "application/zip", lastModified: 0, size: 4, content: zipBytes },
        ]);

        expect(result).toEqual({
          id: IMPORT_ID,
          specificationGroupId: "",
          done: true,
          errorMessage: 'Cannot read ZIP archive "orders.zip".',
          warningMessage: 'Cannot read ZIP archive "orders.zip".',
        });
        expect(workspaceTree()).toEqual(seeded);
        expect(errorMessagesShown()).toEqual([]);
      } finally {
        loadSpy.mockRestore();
      }
    });

    test("when the service protocol differs from the imported one", async () => {
      const serviceFileUri = seedServiceDocument({
        id: SERVICE_ID,
        protocol: ApiSpecificationType.HTTP,
      });
      const seeded = workspaceTree();

      const result = await importGroup(serviceFileUri, [fixtureFile("orders.wsdl")]);

      const message =
        "Protocol mismatch: Cannot import SOAP specification into HTTP service. " +
        "The specification protocol (SOAP) must match the service protocol (HTTP).";
      expect(result).toEqual({
        id: IMPORT_ID,
        specificationGroupId: "",
        done: true,
        errorMessage: message,
        warningMessage: message,
      });
      expect(workspaceTree()).toEqual(seeded);
      expect(errorMessagesShown()).toEqual([]);
    });

    test("when an IMPLEMENTED service does not allow the imported protocol", async () => {
      // `ALLOWED_PROTOCOL_MAP` restricts `IMPLEMENTED` to `HTTP`, `SOAP` and `GRAPHQL`, and leaves
      // the other three system types unrestricted. `EXTERNAL` and `INTERNAL` carry every protocol,
      // and `CONTEXT` is absent from the map, which `validateAllowedSystemProtocol` reads as
      // unrestricted through its `allowedProtocols &&` guard rather than through an entry of its
      // own. So gRPC on an `IMPLEMENTED` service is the cheapest way into this refusal.
      const serviceFileUri = seedServiceDocument({
        id: SERVICE_ID,
        integrationSystemType: IntegrationSystemType.IMPLEMENTED,
      });
      const seeded = workspaceTree();

      const result = await importGroup(serviceFileUri, [fixtureFile("orders.proto")]);

      const message = "Specification type is not allowed for implemented system: GRPC";
      expect(result).toEqual({
        id: IMPORT_ID,
        specificationGroupId: "",
        done: true,
        errorMessage: message,
        warningMessage: message,
      });
      expect(workspaceTree()).toEqual(seeded);
      expect(errorMessagesShown()).toEqual([]);
    });
  });

  describe("resolves without rewriting the service", () => {
    test("when the selected file is not a service file", async () => {
      seedServiceDocument({ id: SERVICE_ID });
      seedWorkspace({ "notes.txt": "not a service document\n" });
      const seededService = workspaceTree()[SERVICE_FILE];

      const result = await importGroup(workspaceUri("notes.txt"), [fixtureFile("orders.wsdl"), fixtureFile("orders-types.xsd")]);

      const message = "Service file must be selected";
      expect(result).toEqual({
        id: IMPORT_ID,
        // The group id, not an empty string: the group was created before the write failed.
        specificationGroupId: GROUP_ID,
        done: true,
        errorMessage: message,
        warningMessage: message,
      });
      expect(errorMessagesShown()).toEqual([]);

      const tree = workspaceTree();
      expect(Object.keys(tree).sort()).toEqual(
        ["notes.txt", "services", SERVICE_DIR, SERVICE_FILE].sort(),
      );
      expect(tree[SERVICE_FILE]).toBe(seededService);
      // Only the `importId`: the source ids are minted inside `saveSpecificationFiles`, after the
      // call that threw.
      expect(frozen.issued).toEqual([IMPORT_ID]);
    });
  });

  describe("a malformed specification", () => {
    test("a WSDL whose root is in no WSDL namespace reaches the user as a refusal", async () => {
      // The file is detected as SOAP by its extension alone, so it reaches `WsdlParser`, which
      // refuses a root element in neither WSDL namespace. Until that guard the document parsed as
      // a WSDL with nothing in it, and the import wrote the whole tree — a specification with an
      // empty operation list, its group file and the source copy — and reported neither an error
      // nor a warning. The route out is the one the proto case below takes: `runImport` turns the
      // parser's text into the error returned to the webview before writing any files.
      const serviceFileUri = seedServiceDocument({ id: SERVICE_ID });

      const result = await importGroup(serviceFileUri, [
        serializedFile("broken.wsdl", "<notDefinitions><oops/></notDefinitions>\n"),
      ]);

      const message =
        "Unsupported WSDL: root element <notDefinitions> is in no WSDL namespace";
      expect(result).toEqual({
        id: IMPORT_ID,
        specificationGroupId: GROUP_ID,
        done: true,
        errorMessage: message,
        warningMessage: message,
      });
      expect(errorMessagesShown()).toEqual([]);

      const tree = workspaceTree();
      expect(Object.keys(tree).sort()).toEqual(
        ["services", SERVICE_DIR, SERVICE_FILE].sort(),
      );
      expect(yaml.parse(tree[SERVICE_FILE]).content.protocol).toBeUndefined();
    });

    test("a proto with a syntax error reaches the user as the parser's own message", async () => {
      // `createOperationsFromFile` rethrows, `processSpecificationFiles` does not catch, and
      // The import result carries the parser's error. The group id is already on
      // the result. The parser fails before writing any files.
      const serviceFileUri = seedServiceDocument({ id: SERVICE_ID });

      const result = await importGroup(serviceFileUri, [
        serializedFile("broken.proto", 'syntax = "proto3"\nservice {{{ Oops\n'),
      ]);

      const message = 'Invalid Protobuf in "broken.proto": illegal token \'service\', \';\' expected (line 2)';
      expect(result).toEqual({
        id: IMPORT_ID,
        specificationGroupId: GROUP_ID,
        done: true,
        errorMessage: message,
        warningMessage: message,
      });
      expect(errorMessagesShown()).toEqual([]);

      const tree = workspaceTree();
      expect(Object.keys(tree).sort()).toEqual(["services", SERVICE_DIR, SERVICE_FILE].sort());
      expect(yaml.parse(tree[SERVICE_FILE]).content.protocol).toBeUndefined();
    });
  });
});
