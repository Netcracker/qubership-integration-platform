/**
 * The catalog imports the files the VS Code extension writes.
 *
 * `vscode-extension/src/web/test/golden/` holds eight files at its top level, written by the
 * extension's own integration suite, and that suite fails once the extension writes other bytes.
 * This spec imports seven of them, so a change on either side of the contract fails one of the two
 * suites:
 *
 * - the fixture chain after an `updateChain` change, zipped with the fixture's Groovy resource
 *   from `vscode-extension/src/web/test/workspace/`;
 * - the fixture context and MCP services after a name change;
 * - a chain from `cip.createChain`;
 * - an `EXTERNAL`, a `CONTEXT`, and an `MCP` service from `cip.createService`, one per import
 *   endpoint.
 *
 * A created file carries no `migrations`, so the catalog reads it as current and runs no migration on
 * it. Each case imports the file and checks that the catalog's export keeps the name and the
 * description the extension wrote. Migration 101 of a chain or a service, run on a file already in
 * the current format, nests its `content` a second time, and the description is then lost.
 *
 * The extension round-trips the workspace's INTERNAL service too, and that golden has no case here.
 * `specs/api/service-roundtrip.spec.ts` owns `3b2e9742-139c-4750-bb76-adaf1cc9e3f0` in this same
 * parallel-safe project: a one-document service imported under that id would race that case's own
 * import and export assertions, and each teardown would delete the other's subject. The extension
 * suite checks that golden on its own.
 *
 * `golden/import/` holds five more trees, one per protocol the import detects: SOAP, gRPC, GraphQL,
 * OpenAPI and AsyncAPI. Each tree's files are written and byte-compared by the Jest cases in
 * `vscode-extension/tests/web/import/`, not by the extension's integration suite, whose
 * `require.context` over `golden/` is non-recursive and never loads them. Each tree is the state of
 * a service folder after an import, so it carries the service document, the API group,
 * the API, and the source files under `resources/source-<specificationId>/`. Each import
 * case of this spec walks one tree into `services/<serviceId>/` and imports it, so their ids come
 * from the service document inside the tree rather than from a file name.
 *
 * Every golden carries fixed ids, so each case deletes whatever holds its id before importing, and
 * two suite runs against one stack import the same entities. The top-level goldens are addressed by
 * the ids in their file names; an `import/` tree is addressed by the id in its service document.
 *
 * Shown failing: limiting `ServiceSerializer` to one exported API link made the mixed project's
 * group YAML differ from the VS Code workspace.
 */
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import yaml from "js-yaml";
import type { APIResponse } from "@playwright/test";
import { currentMigrationVersions, floorKey } from "../../fixtures/archives/frozen.js";
import type { Catalog } from "../../support/catalog.js";
import { importChainArchive } from "../../support/chain-import.js";
import { test, expect } from "../../support/fixtures.js";
import { tokenized } from "../../support/run.js";
import { leftBehind } from "../../support/teardown.js";
import { expectImportedServices } from "../../support/service-import.js";
import {
  EXPORTED_API_CHAIN_ID,
  EXPORTED_API_SERVICE_CALL,
  EXPORTED_API_SERVICE_ID,
  fixture,
  fixturePath,
  serviceFile,
} from "../../support/vscode-workspace.js";
import { archiveOf, entryNames, entryText, zipOf } from "../../support/zip.js";

const EXTENSION = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "../../../vscode-extension/src/web/test");
const GOLDEN = path.join(EXTENSION, "golden");

/**
 * Whether the extension's test workspace holds `id`, as a chain or as a service. A golden the
 * extension wrote by changing a workspace document carries that document's id; one it wrote by
 * creating a document carries an id no fixture has.
 */
function inWorkspace(id: string): boolean {
  return ["chains", "services"].some((kind) => fs.existsSync(path.join(EXTENSION, "workspace", kind, id)));
}

/** The id of the one golden file whose name ends in `suffix` and whose id passes `which`. */
function goldenId(suffix: string, which: (id: string) => boolean = () => true): string {
  const ids = fs.readdirSync(GOLDEN).filter((name) => name.endsWith(suffix)).map((name) => name.slice(0, -suffix.length)).filter(which);
  if (ids.length !== 1) throw new Error(`${GOLDEN} holds ${ids.length} matching *${suffix} files, not one: ${ids.join(", ")}`);
  return ids[0];
}

const CHANGED_CHAIN = goldenId(".chain.cip.yaml", inWorkspace);
const CREATED_CHAIN = goldenId(".chain.cip.yaml", (id) => !inWorkspace(id));
const CHANGED_CONTEXT = goldenId(".context-service.cip.yaml", inWorkspace);
const CHANGED_MCP = goldenId(".mcp-service.cip.yaml", inWorkspace);
// Every service suffix matches a created golden and a round-tripped one, so each of these three
// takes the negated predicate: without it `goldenId` throws on the second match.
const EXTERNAL = goldenId(".service.cip.yaml", (id) => !inWorkspace(id));
const CONTEXT = goldenId(".context-service.cip.yaml", (id) => !inWorkspace(id));
const MCP = goldenId(".mcp-service.cip.yaml", (id) => !inWorkspace(id));

/** Deletes what the catalog holds at `location` with `remove`, if it holds anything there. */
async function removeIfPresent(catalog: Catalog, location: string, remove: () => Promise<void>): Promise<void> {
  if (await catalog.holds(location)) await remove();
}

function goldenText(fileName: string): string {
  return fs.readFileSync(path.join(GOLDEN, fileName), "utf8");
}

/** A chain archive holding one golden chain file, plus the resources its elements name. */
async function chainArchive(id: string, resources: Record<string, string> = {}): Promise<Buffer> {
  const entries: Record<string, string> = { [`chains/${id}/${id}.chain.cip.yaml`]: goldenText(`${id}.chain.cip.yaml`) };
  for (const [name, text] of Object.entries(resources)) entries[`chains/${id}/resources/${name}`] = text;
  return await zipOf(Object.entries(entries));
}

async function serviceArchive(id: string, suffix: string): Promise<Buffer> {
  return await zipOf([[`services/${id}/${id}${suffix}`, goldenText(`${id}${suffix}`)]]);
}

interface ImportRow {
  id: string;
  status: string;
}

/** The rows of an import answer: a bare array for services, `{chains}` for chains. */
async function rowsOf(response: APIResponse): Promise<ImportRow[]> {
  const body = await response.json().catch(() => null);
  return ((Array.isArray(body) ? body : body?.chains) as ImportRow[] | undefined) ?? [];
}

test.describe("extension output", { tag: ["@catalog"] }, () => {
  test("a changed chain imports and exports the same document", async ({ catalog }) => {
    const script = "54b4728d-7000-4350-b310-c58b792311c5.element.script.cip.groovy";
    const resource = fs.readFileSync(path.join(EXTENSION, "workspace/chains", CHANGED_CHAIN, "resources", script), "utf8");
    const archive = await chainArchive(CHANGED_CHAIN, { [script]: resource });
    const location = `/v1/chains/${CHANGED_CHAIN}`;
    try {
      await removeIfPresent(catalog, location, () => catalog.deleteChain(CHANGED_CHAIN));

      const response = await catalog.importChains(archive);
      expect(response.status(), await response.text()).toBe(200);
      expect(await rowsOf(response)).toEqual([expect.objectContaining({ id: CHANGED_CHAIN, status: "CREATED" })]);

      const exported = await catalog.exportChain(CHANGED_CHAIN);
      const document = yaml.load(await entryText(exported, `chains/${CHANGED_CHAIN}/${CHANGED_CHAIN}.chain.cip.yaml`));
      expect(document, "the catalog's export of the imported chain").toEqual(yaml.load(goldenText(`${CHANGED_CHAIN}.chain.cip.yaml`)));
      expect(await entryText(exported, `chains/${CHANGED_CHAIN}/resources/${script}`)).toBe(resource);
    } finally {
      await removeIfPresent(catalog, location, () => catalog.deleteChain(CHANGED_CHAIN)).catch(leftBehind(`chain ${CHANGED_CHAIN}`));
    }
  });

  /** The round-tripped service goldens, each with the endpoint that imports it. */
  const CHANGED_SERVICES = [
    {
      title: "a round-tripped context service imports into the catalog",
      id: CHANGED_CONTEXT,
      archive: () => serviceArchive(CHANGED_CONTEXT, ".context-service.cip.yaml"),
      importPath: "/v1/catalog/context-system/import",
      location: `/v1/catalog/context-system/${CHANGED_CONTEXT}`,
      remove: (catalog: Catalog) => catalog.deleteContextSystem(CHANGED_CONTEXT),
    },
    {
      title: "a round-tripped MCP service imports into the catalog",
      id: CHANGED_MCP,
      archive: () => serviceArchive(CHANGED_MCP, ".mcp-service.cip.yaml"),
      importPath: "/v1/catalog/mcp-system/import",
      location: `/v1/catalog/mcp-system/${CHANGED_MCP}`,
      remove: (catalog: Catalog) => catalog.deleteMcpSystem(CHANGED_MCP),
    },
  ];

  for (const each of CHANGED_SERVICES) {
    test(each.title, async ({ catalog }) => {
      try {
        await removeIfPresent(catalog, each.location, () => each.remove(catalog));

        const response = await catalog.importArchive(each.importPath, await each.archive());
        expect(response.status(), await response.text()).toBe(200);
        expect(await rowsOf(response)).toEqual([expect.objectContaining({ id: each.id, status: "CREATED" })]);
      } finally {
        await removeIfPresent(catalog, each.location, () => each.remove(catalog)).catch(leftBehind(each.location));
      }
    });
  }

  interface Document {
    id: string;
    name: string;
    content: { description?: string };
  }

  /** The fields of `document` that a migration run on a current file would lose. */
  function keptFields(document: Document): Record<string, unknown> {
    const { description } = document.content;
    return { id: document.id, name: document.name, content: description === undefined ? {} : { description } };
  }

  /** The files the extension creates, each with the endpoint that imports it and the one that exports it. */
  const CREATED = [
    {
      title: "a created chain imports into the catalog",
      id: CREATED_CHAIN,
      entry: `chains/${CREATED_CHAIN}/${CREATED_CHAIN}.chain.cip.yaml`,
      archive: () => chainArchive(CREATED_CHAIN),
      importPath: "/v1/catalog/import",
      location: `/v1/chains/${CREATED_CHAIN}`,
      remove: (catalog: Catalog) => catalog.deleteChain(CREATED_CHAIN),
      export: (catalog: Catalog) => catalog.exportChain(CREATED_CHAIN),
    },
    {
      title: "a created external service imports into the catalog",
      id: EXTERNAL,
      entry: `services/${EXTERNAL}/${EXTERNAL}.service.cip.yaml`,
      archive: () => serviceArchive(EXTERNAL, ".service.cip.yaml"),
      importPath: "/v1/import/system",
      location: `/v1/systems/${EXTERNAL}`,
      remove: (catalog: Catalog) => catalog.deleteSystem(EXTERNAL),
      export: (catalog: Catalog) => catalog.exportSystems([EXTERNAL]),
    },
    {
      title: "a created context service imports into the catalog",
      id: CONTEXT,
      entry: `services/${CONTEXT}/${CONTEXT}.context-service.cip.yaml`,
      archive: () => serviceArchive(CONTEXT, ".context-service.cip.yaml"),
      importPath: "/v1/catalog/context-system/import",
      location: `/v1/catalog/context-system/${CONTEXT}`,
      remove: (catalog: Catalog) => catalog.deleteContextSystem(CONTEXT),
      export: async (catalog: Catalog) => await archiveOf(await catalog.exportContextSystems([CONTEXT])),
    },
    {
      title: "a created MCP service imports into the catalog",
      id: MCP,
      entry: `services/${MCP}/${MCP}.mcp-service.cip.yaml`,
      archive: () => serviceArchive(MCP, ".mcp-service.cip.yaml"),
      importPath: "/v1/catalog/mcp-system/import",
      location: `/v1/catalog/mcp-system/${MCP}`,
      remove: (catalog: Catalog) => catalog.deleteMcpSystem(MCP),
      export: (catalog: Catalog) => catalog.exportMcpSystems([MCP]),
    },
  ];

  for (const each of CREATED) {
    test(each.title, async ({ catalog }) => {
      try {
        await removeIfPresent(catalog, each.location, () => each.remove(catalog));

        const response = await catalog.importArchive(each.importPath, await each.archive());
        expect(response.status(), await response.text()).toBe(200);
        expect(await rowsOf(response)).toEqual([expect.objectContaining({ id: each.id, status: "CREATED" })]);

        const exported = yaml.load(await entryText(await each.export(catalog), each.entry));
        const written = yaml.load(goldenText(path.basename(each.entry))) as Document;
        expect(exported, "the catalog's export of the imported file").toMatchObject(keptFields(written));
      } finally {
        await removeIfPresent(catalog, each.location, () => each.remove(catalog)).catch(leftBehind(each.location));
      }
    });
  }

  // ---------------------------------------------------------------------------
  // The specification imports under golden/import/
  // ---------------------------------------------------------------------------

  const IMPORT_GOLDEN = path.join(GOLDEN, "import");

  /**
   * Every file under `dir`, as a `/`-separated path relative to it, sorted. The separator is written
   * out rather than taken from `path.join`, because these strings become zip entry names and the
   * export's expected entry names, and a zip entry name is `/`-separated on every platform.
   */
  function filesUnder(dir: string, within = ""): string[] {
    return fs
      .readdirSync(path.join(dir, within), { withFileTypes: true })
      .flatMap((entry) => {
        const relative = within ? `${within}/${entry.name}` : entry.name;
        return entry.isDirectory() ? filesUnder(dir, relative) : [relative];
      })
      .sort();
  }

  interface GoldenDocument<Content> {
    id: string;
    name: string;
    $schema: string;
    content: Content;
  }

  interface GoldenService {
    integrationSystemType?: string;
    environments?: Array<{ id: string; name: string; address: string }>;
  }

  interface GoldenApi {
    version: string;
    operations: Array<{ id: string; name: string }>;
    specifications: Array<{ filePath: string; isRoot: boolean }>;
  }

  /** One protocol's golden import: the files the extension wrote into a service folder. */
  interface ImportGolden {
    protocol: string;
    serviceId: string;
    /** Relative to `golden/import/<protocol>/`; the archive mirrors them under `services/<id>/`. */
    entries: string[];
    service: GoldenDocument<GoldenService>;
    group: GoldenDocument<unknown>;
    api: GoldenDocument<GoldenApi>;
  }

  function importGolden(protocol: string): ImportGolden {
    const directory = path.join(IMPORT_GOLDEN, protocol);
    const entries = filesUnder(directory);
    function read<Content>(suffix: string): GoldenDocument<Content> {
      const names = entries.filter((entry) => entry.endsWith(suffix));
      if (names.length !== 1) throw new Error(`${directory} holds ${names.length} *${suffix} files, not one: ${names.join(", ")}`);
      return yaml.load(fs.readFileSync(path.join(directory, names[0]), "utf8")) as GoldenDocument<Content>;
    }
    const service = read<GoldenService>(".service.cip.yaml");
    return {
      protocol,
      serviceId: service.id,
      entries,
      service,
      group: read(".api-group.cip.yaml"),
      api: read<GoldenApi>(".api.cip.yaml"),
    };
  }

  const IMPORTED = ["soap", "grpc", "graphql", "openapi", "asyncapi"].map(importGolden);

  for (const golden of IMPORTED) {
    test(`an imported ${golden.protocol} specification imports into the catalog`, async ({ catalog, run }) => {
      const archive = await zipOf(
        golden.entries.map((entry) => [
          `services/${golden.serviceId}/${entry}`,
          fs.readFileSync(path.join(IMPORT_GOLDEN, golden.protocol, entry), "utf8"),
        ]),
      );
      const location = `/v1/systems/${golden.serviceId}`;
      let sourceServiceId: string | undefined;
      try {
        await removeIfPresent(catalog, location, () => catalog.deleteSystem(golden.serviceId));

        const response = await catalog.importArchive("/v1/import/system", archive, `${golden.protocol}.zip`);
        // The row before any read: a refused import would otherwise be reported as a service that
        // holds no specification group. The likeliest refusal is `LIB_COMPILATION_ERROR`:
        // `SystemExportImportService.enrichAndSaveIntegrationSystem` compiles a library for every new
        // specification, which shells out to `protoc` and the grpc-java plugin for GRPC and runs the
        // graphql-java-generator codegen and in-process `javac` for GRAPHQL.
        await expectImportedServices(response, [{ id: golden.serviceId }], `the import row of the ${golden.protocol} service`);

        const system = await catalog.getSystem(golden.serviceId);
        expect({ name: system.name, type: system.type }, `the service ${golden.serviceId}`).toEqual({
          name: golden.service.name,
          type: golden.service.content.integrationSystemType ?? golden.service.$schema.split("/").at(-1)?.replace("-service", "").toUpperCase(),
        });

        const groups = await catalog.listSpecificationGroups(golden.serviceId);
        expect(
          groups.map((group) => ({ id: group.id, name: group.name })),
          `the specification groups of the ${golden.protocol} service`,
        ).toEqual([{ id: golden.group.id, name: golden.group.name }]);

        const models = await catalog.listModels(golden.group.id);
        expect(models.map((each) => each.id), `the specifications of ${golden.group.id}`).toEqual([golden.api.id]);

        // `type` and `format` come back absent: the extension writes neither into the specification
        // document, and `SystemModelBaseDTO` declares neither.
        const model = models[0] as unknown as Record<string, unknown>;
        expect(
          { name: model.name, version: model.version, type: model.type, format: model.format },
          `the specification ${golden.api.id}`,
        ).toEqual({
          name: golden.api.name,
          version: golden.api.content.version,
          type: undefined,
          format: undefined,
        });

        const byId = (a: { id: string }, b: { id: string }) => a.id.localeCompare(b.id);
        const operations = await catalog.listOperations(golden.api.id);
        expect(operations.map(({ id, name }) => ({ id, name })).sort(byId)).toEqual(
          golden.api.content.operations.map(({ id, name }) => ({ id, name })).sort(byId),
        );

        const sourceService = await catalog.createSystem(tokenized(run, `source-${golden.protocol}`), "EXTERNAL");
        sourceServiceId = sourceService.id;
        const readSource = (filePath: string) => fs.readFileSync(path.join(IMPORT_GOLDEN, golden.protocol, "resources", filePath));
        const sources = golden.api.content.specifications;
        const rootSource = sources.find(({ isRoot }) => isRoot)!.filePath;
        const sourceInput = sources.length === 1
          ? { name: path.basename(rootSource), mimeType: "application/octet-stream", buffer: readSource(rootSource) }
          : { name: `${golden.protocol}.zip`, mimeType: "application/zip", buffer: await zipOf(
            sources.map(({ filePath }) => [filePath.split("/").slice(1).join("/"), readSource(filePath).toString("utf8")]),
          ) };
        const result = await catalog.awaitSpecificationImport(await catalog.importSpecificationGroup(
          sourceService.id, tokenized(run, `group-${golden.protocol}`), sourceInput,
        ));
        expect(result.specifications.map(({ version }) => version)).toEqual([golden.api.content.version]);
        const shape = ({ name, method, path }: { name: string; method: string; path: string }) => ({ name, method, path });
        const byName = (a: { name: string }, b: { name: string }) => a.name.localeCompare(b.name);
        expect(operations.map(shape).sort(byName)).toEqual(result.operations.map(shape).sort(byName));
        for (const operation of operations) {
          const fromSource = result.operations.find(({ name }) => name === operation.name)!;
          const sourceInfo = await catalog.operationInfo(fromSource.id);
          const projectInfo = await catalog.operationInfo(operation.id);
          expect(projectInfo.requestSchema).toEqual(sourceInfo.requestSchema);
          expect(projectInfo.responseSchemas).toEqual(sourceInfo.responseSchemas);
          const { "x-grpc": grpcMetadata, ...specification } = projectInfo.specification ?? {};
          if (golden.protocol === "grpc") {
            expect(grpcMetadata).toMatchObject({ methodName: operation.method, servicePath: operation.path });
          }
          expect(specification).toEqual(sourceInfo.specification ?? {});
        }

        // SOAP takes its environment from the WSDL's `soap:address`, gRPC from the fallback candidate,
        // and OpenAPI and AsyncAPI from their declared server. GraphQL produces none, so this is an
        // empty list for one tree of the five.
        const environments = await catalog.listEnvironments(golden.serviceId);
        expect(
          environments.map((environment) => ({ id: environment.id, name: environment.name, address: environment.address })),
          `the environments of the ${golden.protocol} service`,
        ).toEqual(
          (golden.service.content.environments ?? []).map((environment) => ({
            id: environment.id,
            name: environment.name,
            address: environment.address,
          })),
        );

        // The source round trip: the reader loads each specification source's text out of the
        // archive directory, so the export carries `resources/source-<specificationId>/<name>` back
        // with the bytes the extension copied there.
        const exported = await catalog.exportSystems([golden.serviceId]);
        expect(await entryNames(exported), `the entries of the export of the ${golden.protocol} service`).toEqual(
          golden.entries.map((entry) => `services/${golden.serviceId}/${entry}`).sort(),
        );
        for (const source of golden.api.content.specifications) {
          const entry = `resources/${source.filePath}`;
          expect(
            await entryText(exported, `services/${golden.serviceId}/${entry}`),
            `${source.filePath} in the export of ${golden.api.id}`,
          ).toBe(fs.readFileSync(path.join(IMPORT_GOLDEN, golden.protocol, entry), "utf8"));
        }
      } finally {
        if (sourceServiceId) await catalog.deleteSystem(sourceServiceId).catch(leftBehind(sourceServiceId));
        await removeIfPresent(catalog, location, () => catalog.deleteSystem(golden.serviceId)).catch(leftBehind(location));
      }
    });
  }

  test("a mixed VS Code project preserves the chain binding", async ({ catalog }) => {
    const directory = path.join(IMPORT_GOLDEN, "mixed");
    const serviceId = EXPORTED_API_SERVICE_ID;
    const chainId = EXPORTED_API_CHAIN_ID;
    const callerId = EXPORTED_API_SERVICE_CALL;
    const groupId = "payments";
    const oldModel = "payments-v1";
    const newModel = `${serviceId}-Payments-1.1`;
    const selection = {
      systemType: "EXTERNAL",
      integrationSystemId: serviceId,
      integrationSpecificationGroupId: groupId,
      integrationSpecificationId: oldModel,
      integrationOperationId: "get-customer",
      integrationOperationPath: "/customers",
      integrationOperationMethod: "GET",
      integrationOperationProtocolType: "http",
    };
    const chain = yaml.dump({
      id: chainId,
      $schema: "http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/chain",
      name: "Call the first Payments API",
      content: {
        elements: [{ id: callerId, type: "service-call", name: "Get customer", properties: selection }],
        dependencies: [],
        deployAction: "NONE",
      },
    });
    const chainEntry = [`chains/${chainId}/${chainId}.chain.cip.yaml`, chain] as const;
    const serviceEntries = filesUnder(directory).map((entry) => [
      `services/${serviceId}/${entry}`,
      fs.readFileSync(path.join(directory, entry), "utf8"),
    ] as const);
    const removeChain = () => removeIfPresent(catalog, `/v1/chains/${chainId}`, () => catalog.deleteChain(chainId));
    const removeService = () => removeIfPresent(catalog, `/v1/systems/${serviceId}`, () => catalog.deleteSystem(serviceId));

    async function expectProject() {
      expect((await catalog.getElement(chainId, callerId)).properties).toMatchObject(selection);
      expect((await catalog.listModels(groupId)).map(({ id }) => id).sort()).toEqual([oldModel, newModel].sort());
      expect(await catalog.getOperation("get-customer")).toMatchObject({ name: "get-customer", modelId: oldModel });
      expect(await catalog.getOperation(`${newModel}-get-customer`)).toMatchObject({ name: "get-customer", modelId: newModel });
    }

    try {
      await test.step("Import VS Code files and check the chain binding", async () => {
        await removeChain();
        await removeService();
        await importChainArchive(catalog, await zipOf([...serviceEntries, chainEntry]), chainId);
        await expectProject();
      });

      const { apiOutput, chainOutput, exportEntries } = await test.step("Export the two APIs and the chain", async () => {
        const apiOutput = await catalog.exportSystems([serviceId]);
        const entries = await entryNames(apiOutput);
        expect(entries).toContain(`services/${serviceId}/${oldModel}.api.cip.yaml`);
        expect(entries).toContain(`services/${serviceId}/${newModel}.api.cip.yaml`);
        const services = await Promise.all(entries.map(async (entry) => [entry, await entryText(apiOutput, entry)] as const));
        const chainOutput = await catalog.exportChain(chainId);
        const chains = await Promise.all((await entryNames(chainOutput)).map(async (entry) => [entry, await entryText(chainOutput, entry)] as const));
        return { apiOutput, chainOutput, exportEntries: [...services, ...chains] };
      });

      await test.step("Compare the export with the VS Code workspace", () => {
        const exportedServiceDirectory = path.dirname(fixturePath(serviceFile(serviceId)));
        const workspaceEntries = filesUnder(exportedServiceDirectory)
          .map((file) => `services/${serviceId}/${file}`);
        expect(exportEntries.map(([file]) => file).sort()).toEqual([...workspaceEntries, chainEntry[0]].sort());
        for (const [file, text] of exportEntries) {
          const saved = fixture(file);
          if (file.includes("/resources/")) {
            expect(text, file).toBe(saved);
          } else {
            const expected = yaml.load(saved);
            if (file === serviceFile(serviceId)) {
              const service = expected as { content: { migrations: string } };
              service.content.migrations = floorKey(currentMigrationVersions("service"));
            }
            expect(yaml.load(text), file).toEqual(expected);
          }
        }
      });

      await test.step("Reimport the original archives and check the chain binding", async () => {
        await removeChain();
        await removeService();
        await expectImportedServices(await catalog.importArchive("/v1/import/system", apiOutput), [{ id: serviceId }]);
        await importChainArchive(catalog, chainOutput, chainId);
        await expectProject();
      });
    } finally {
      await removeChain().catch(leftBehind(`chain ${chainId}`));
      await removeService().catch(leftBehind(`service ${serviceId}`));
    }
  });

});
