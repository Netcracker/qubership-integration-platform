/**
 * Shown failing: scan all OpenAPI operations and components during extraction. The operation read returns 400 after reimport.
 * Shown failing: require every listed source file. A healthy operation returns 400 after reimport.
 * Shown failing: ignore a missing local schema target. The affected operation returns 200.
 * Shown failing: require an external example file. The operation read returns 400 after reimport.
 * Shown failing: skip webhook links during root discovery. The linked document upload returns 400.
 * Shown failing: require webhook references during extraction. The operation read returns 400 after reimport.
 * Shown failing: reject two source roots after creating the API group. The group list contains an empty group.
 * Shown failing: infer an old extension WSDL binding from the operation ID. The export selects the first endpoint binding.
 * Shown failing: convert a WSDL with two matching bindings. The export drops the saved schemas.
 * Shown failing: skip adding a new model to an existing group. The mixed project loses version 1.2.
 * Shown failing: ignore the missing owner during service archive validation. The unrelated service is created.
 * Shown failing: ignore duplicate owners during service archive validation. The unrelated service is created.
 * Shown failing: ignore reassignment during service archive validation. The unrelated service is created.
 * Shown failing: ignore duplicate owners during project archive validation. The import session has no error.
 * Shown failing: skip the local OpenAPI alias while preparing source files. The multi-file upload returns 400.
 * Shown failing: read an OpenAPI file with unresolved local request bodies. The single-file upload returns 400.
 * Shown failing: reuse an occupied API ID. The sequential collision case finds the same ID on both models.
 * Shown failing: remove the lock around ID allocation. The concurrent case hits the model ID constraint.
 * Shown failing: match WSDL bindings by name alone. The legacy export gives the two operations the same binding.
 * Shown failing: omit WSDL binding namespaces. The operation read cannot distinguish two bindings named HelloBinding.
 * Shown failing: number historical WSDL operations by distinct binding. The third operation loses its binding.
 * Shown failing: omit XML schema extraction in the WSDL parser. The operation read returns empty schemas after reimport.
 * Shown failing: skip subscription root types. The GraphQL source import lists only the query.
 * Shown failing: leave GraphQL paths without SDL unset. The operation list omits their paths.
 * Shown failing: use only current root types when reading a historical operation. The archived mutation returns 400 after reimport.
 * Shown failing: require an SDL path for a historical GraphQL operation. The old VS Code mutation returns 400 after reimport.
 * Shown failing: drop the operation ID from the rollout chain. The imported element loses its API selection.
 * Shown failing: change an integer to a string in the rollout resource. The imported request schema gives quantity the wrong type.
 * Shown failing: clear the service protocol on archive update. The retained operation schema returns 400.
 * Shown failing: replace the protocol of a service with APIs. The conflicting archive returns 200.
 * Shown failing: count referenced OpenAPI documents as roots. The linked document upload returns 400.
 * Shown failing: choose a Protobuf root by filename without following imports. The upload reports 1.0.0.
 * Shown failing: join an absent Protobuf package to the service name. The import without a Protobuf package returns 400.
 * Shown failing: use the Protobuf package as the Java package on import. The archived RPC returns 400.
 * Shown failing: omit the source package lookup on Protobuf export. The exported API writes the Java package as package.
 * Shown failing: keep the leading dot in a Protobuf message name. The request schema references a missing definition.
 * Shown failing: omit the imported Protobuf well-known type. The response schema has no definition for google.protobuf.Empty.
 * Shown failing: pass a missing WSDL source to the parser. Both operation reads return 500.
 * Shown failing: leave local OpenAPI path references unresolved. The operation read returns 400.
 * Shown failing: allocate an operation ID within one API only. A second version import returns 400.
 * Shown failing: assign a random ID on source import. The exported chain retains an ID absent from the destination.
 * Shown failing: keep a colliding operation ID from a project archive. The service import returns 207.
 * Shown failing: compare only the original operation ID. The repaired WSDL still returns 400 after reimport.
 * Shown failing: skip restoring operation IDs on YAML import. The chain points to the first API version.
 * Shown failing: skip reversing an assigned operation ID. The reimported chain points to an ID absent from the destination.
 * Shown failing: replace a Path Item with its reference target. The local operation cannot be read.
 * Shown failing: follow a secondary Path Item reference without reading its sibling fields. The source import lists only POST.
 * Shown failing: skip references in parameter arrays. The operation returns a parameter with an unresolved reference.
 * Shown failing: nested request and response schemas shared a file name. The catalog returned the request field type in the response.
 * Shown failing: write a shared API resource twice. The service export returns 500.
 */
import { randomUUID } from "node:crypto";
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import yaml from "js-yaml";
import JSZip from "jszip";
import { SCHEMA_BASE_URL } from "../../registry/discriminators.js";
import { readSpecificationFixture } from "../../fixtures/templating.js";
import { validateDocument } from "../../fixtures/validate.js";
import type { Catalog, ImportSessionV3, RolloutConfigurationItem, RolloutImportRequest } from "../../support/catalog.js";
import { chainEntry, importChainArchive } from "../../support/chain-import.js";
import { test, expect } from "../../support/fixtures.js";
import { tokenized } from "../../support/run.js";
import { expectImportedServices } from "../../support/service-import.js";
import { leftBehind } from "../../support/teardown.js";
import { entryNames, entryText, zipOf } from "../../support/zip.js";

const CONFORMANCE = resolve(import.meta.dirname, "../../../schemas/src/test/resources/conformance");

function conformanceFile(fixture: string, file: string): string {
  return readFileSync(resolve(CONFORMANCE, fixture, file), "utf8");
}

function projectDocument(
  directory: string, id: string, schema: string, name: string, content: Record<string, unknown>, suffix = schema,
): [string, string] {
  return [
    `${directory}/${id}.${suffix}.cip.yaml`,
    yaml.dump({ id, $schema: `${SCHEMA_BASE_URL}${schema}`, name, content }, { noRefs: true }),
  ];
}

function orderSpecification(version: string, route: string) {
  const source = readSpecificationFixture("orders.openapi.yaml").buffer.toString();
  return {
    name: "openapi.yaml",
    mimeType: "application/yaml",
    buffer: Buffer.from(source.replace("version: 1.0.0", `version: "${version}"`).replace("/orders:", `/${route}:`)),
  };
}

function wsdlWithSameNamedOperations(
  fixture: string, { repeatFirstPort = false, distinctRequest = true } = {},
): string {
  const contract = fixture.match(/  <portType [\s\S]+?<\/portType>/)![0];
  const binding = fixture.match(/  <binding [\s\S]+?<\/binding>/)![0];
  const port = fixture.match(/    <port [\s\S]+?<\/port>/)![0];
  const extraPort = repeatFirstPort ? "\n" + port.replace('name="HelloPort"', 'name="HelloSecondPort"') : "";
  const otherPortType = contract.replace("HelloPortType", "OtherPortType");
  const otherContract = distinctRequest
    ? otherPortType.replace(/message="tns:(s)ayHelloRequest"/i, 'message="tns:$1ayHelloResponse"')
    : otherPortType;
  return fixture
    .replace(contract, contract + "\n" + otherContract)
    .replace(binding, binding + "\n" + binding.replace("HelloBinding", "HelloOtherBinding")
      .replace("HelloPortType", "OtherPortType"))
    .replace(port, port + extraPort + "\n" + port.replaceAll("HelloBinding", "HelloOtherBinding")
      .replaceAll("HelloPort", "HelloOtherPort"));
}

function project(systemId: string, name: string, run: string) {
  const scope = `${run}-${systemId}`;
  const root = `services/${systemId}`;
  const groupId = `orders-${scope}`;
  const otherGroupId = `other-orders-${scope}`;
  const legacyId = `orders-v1-${scope}`;
  const legacyOperation = `create-old-order-${scope}`;
  const apiId = (version: string) => `orders-v${version}-${scope}`;
  const operationId = (version: string) => `create-order-v${version}-${scope}`;
  const sourcePath = (version: string) => `source-orders-v${version}/openapi.yaml`;
  const source = readSpecificationFixture("orders.openapi.yaml");
  const sourceText = (version: string) => source.buffer.toString().replace("version: 1.0.0", `version: "${version}"`);
  const historicalResponse = { "201": { "application/json": { type: "string" } } };

  const service = projectDocument(root, systemId, "external-service", name, { protocol: "HTTP" }, "service");
  const group = (id: string, versions: string[], schema: string) =>
    projectDocument(root, id, schema, id, { parentId: systemId, apis: versions.map(apiId) });
  const legacy = projectDocument(root, legacyId, "specification", "1.0", {
    parentId: groupId,
    source: "MANUAL",
    version: "1.0",
    operations: [{
      id: legacyOperation,
      name: "createOrder",
      method: "POST",
      path: "/orders",
      responseSchemas: historicalResponse,
    }],
  });
  const api = (version: string): [string, string][] => [
    projectDocument(root, apiId(version), "api", version, {
      source: "MANUAL",
      version,
      specificationType: "openapi",
      specificationVersion: "3.0.3",
      specifications: [{ filePath: sourcePath(version), isRoot: true }],
      operations: [{ id: operationId(version), name: "createOrder", type: "openapi", method: "post", path: "/orders" }],
    }),
    [`${root}/resources/${sourcePath(version)}`, sourceText(version)],
  ];

  return { root, groupId, otherGroupId, legacyId, legacyOperation, historicalResponse, apiId, operationId, sourcePath, sourceText, service, group, legacy, api };
}

async function importProject(catalog: Catalog, entries: readonly [string, string][], id: string) {
  const response = await catalog.importArchive("/v1/import/system", await zipOf(entries), "api-project.zip");
  await expectImportedServices(response, [{ id }]);
}

test.describe("API project archives", { tag: ["@catalog"] }, () => {
  test("rollout preserves a chain's API link and operation schemas", { tag: ["@v3"] }, async ({ catalog, folder, run }) => {
    const name = tokenized(run, "rollout-api");
    const { id } = await catalog.createSystem(name, "EXTERNAL");
    let chainId: string | undefined;
    try {
      const { chain, caller, selection, info, request } = await test.step("Build a rollout package from catalog exports", async () => {
        const started = await catalog.importSpecificationGroup(id, "Orders", readSpecificationFixture("orders.openapi.yaml"));
        const { operations } = await catalog.awaitSpecificationImport(started);
        const operation = operations.find(({ name }) => name === "createOrder")!;
        const selection = {
          integrationSystemId: id,
          integrationSpecificationGroupId: started.specificationGroupId!,
          integrationSpecificationId: operation.modelId,
          integrationOperationId: operation.id,
          integrationOperationPath: operation.path,
          integrationOperationMethod: operation.method,
        };
        const chain = await catalog.createChain(tokenized(run, "rollout-api-caller"), folder.id);
        chainId = chain.id;
        const caller = await catalog.createElement(chain.id, "service-call");
        await catalog.patchElementProperties(chain.id, caller.id, { systemType: "EXTERNAL", ...selection });
        const info = await catalog.operationInfo(operation.id);
        expect(info.requestSchema["application/json"]).toMatchObject({ properties: { quantity: { type: "integer" } } });
        expect(info.responseSchemas["201"]["application/json"]).toMatchObject({ properties: { id: { type: "string" } } });

        const serviceZip = await catalog.exportSystems([id]);
        const chainZip = await catalog.exportChain(chain.id);
        const prefix = `services/${id}/resources/`;
        const entries = await entryNames(serviceZip);
        const serviceDocuments = entries.filter((path) => path.endsWith(".cip.yaml") && !path.startsWith(prefix));
        const resourcePaths = entries.filter((path) => path.startsWith(prefix));
        const document = async (zip: Buffer, path: string) =>
          yaml.load(await entryText(zip, path)) as RolloutConfigurationItem;
        const request: RolloutImportRequest = {
          id: name,
          packageContent: {
            name,
            configurations: [
              await document(chainZip, chainEntry(chain.id)),
              ...await Promise.all(serviceDocuments.map((path) => document(serviceZip, path))),
            ],
            resources: await Promise.all(resourcePaths.map(async (path) => ({
              name: path.slice(prefix.length), resourceContent: await entryText(serviceZip, path),
            }))),
          },
        };
        return { chain, caller, selection, info, request };
      });

      await test.step("Import the package into the catalog without the original records", async () => {
        await catalog.deleteChain(chain.id);
        await catalog.deleteSystem(id);
        expect((await catalog.rolloutImport(name, request)).status()).toBe(202);
        await expect.poll(() => catalog.holds(`/v1/chains/${chain.id}`), { timeout: 30_000 }).toBe(true);
      });

      await test.step("Read the imported links and schemas by their original IDs", async () => {
        expect((await catalog.getElement(chain.id, caller.id)).properties).toMatchObject(selection);
        expect(await catalog.getOperation(selection.integrationOperationId)).toMatchObject({
          id: selection.integrationOperationId, modelId: selection.integrationSpecificationId,
        });
        expect(await catalog.operationInfo(selection.integrationOperationId)).toEqual(info);
      });
    } finally {
      if (chainId && await catalog.holds(`/v1/chains/${chainId}`)) await catalog.deleteChain(chainId);
      if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
    }
  });

  test("rollout preserves the bytes of an encoded WSDL source", { tag: ["@v3"] }, async ({ catalog, run }) => {
    const name = tokenized(run, "rollout-wsdl-bytes");
    const { id } = await catalog.createSystem(name, "EXTERNAL");
    const source = Buffer.from(conformanceFile("wsdl-hello-service", "source.input.wsdl")
      .replace("UTF-8", "ISO-8859-1").replace("HelloService", "Hello\u00e9Service"), "latin1");
    try {
      const { operations: [operation] } = await catalog.awaitSpecificationImport(
        await catalog.importSpecificationGroup(id, "Hello", { name: "hello.wsdl", buffer: source, mimeType: "text/xml" }),
      );
      const archive = await catalog.exportSystems([id]);
      const paths = await entryNames(archive);
      const prefix = `services/${id}/resources/`;
      const resource = paths.find((path) => path.startsWith(prefix))!;
      const configurationPaths = paths.filter((path) => path.endsWith(".cip.yaml"));
      const configurations = await Promise.all(configurationPaths.map(async (path) =>
        yaml.load(await entryText(archive, path)) as RolloutConfigurationItem,
      ));
      const request: RolloutImportRequest = { id: name, packageContent: {
        name, configurations, resources: [{
          name: resource.slice(prefix.length), encoded: true, resourceContent: source.toString("base64"),
        }],
      } };
      const before = await catalog.operationInfo(operation.id);
      await catalog.deleteSystem(id);
      expect((await catalog.rolloutImport(name, request)).status()).toBe(202);
      await expect.poll(() => catalog.holds(`/v1/systems/${id}`), { timeout: 30_000 }).toBe(true);
      const reexported = await JSZip.loadAsync(await catalog.exportSystems([id]));
      expect(await reexported.file(resource)?.async("nodebuffer")).toEqual(source);
      expect(await catalog.operationInfo(operation.id)).toEqual(before);
    } finally {
      if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
    }
  });

  for (const malformed of ["YAML syntax", "migration metadata"]) {
    test(`imports a healthy service beside invalid ${malformed}`, async ({ catalog, run }) => {
      const healthy = randomUUID();
      const broken = randomUUID();
      const { service } = project(healthy, tokenized(run, "healthy-service"), run);
      const [brokenPath, brokenDocument] = project(broken, tokenized(run, "invalid-service"), run).service;
      const invalid = malformed === "YAML syntax" ? "content: [" : `${brokenDocument.trimEnd()}\n  migrations: '[100, draft]'\n`;
      const archive = await zipOf([service, [brokenPath, invalid]]);
      try {
        const response = await catalog.importArchive("/v1/import/system", archive);
        expect(response.status(), await response.text()).toBe(207);
        expect(await response.json()).toEqual(expect.arrayContaining([
          expect.objectContaining({ id: healthy, status: "CREATED" }),
          expect.objectContaining({ id: broken, status: "ERROR" }),
        ]));
        expect(await catalog.holds(`/v1/systems/${healthy}`)).toBe(true);
      } finally {
        if (await catalog.holds(`/v1/systems/${healthy}`)) await catalog.deleteSystem(healthy);
        if (await catalog.holds(`/v1/systems/${broken}`)) await catalog.deleteSystem(broken);
      }
    });
  }

  test("reads AsyncAPI schemas through local references", async ({ catalog, run }) => {
    const id = randomUUID();
    const root = `services/${id}`;
    const group = `${id}-orders`;
    const model = `${group}-1.0.0`;
    const operation = `${model}-sendOrder`;
    const sourcePath = "source-orders/orders.yaml";
    const source = `asyncapi: 3.0.0
info: { title: Orders, version: '1.0.0' }
servers:
  broker: { host: 'broker.example.test:9092', protocol: kafka }
channels:
  orders/eu: { $ref: '#/components/channels/Orders' }
operations:
  sendOrder: { $ref: '#/components/operations/Send' }
components:
  channels:
    Orders:
      address: orders.eu
      messages:
        Order: { payload: { type: string, minLength: 3 } }
  operations:
    Send:
      action: send
      channel: { $ref: '#/channels/orders~1eu' }
`;
    try {
      await importProject(catalog, [
        projectDocument(root, id, "external-service", tokenized(run, "reference-orders"), { protocol: "KAFKA" }, "service"),
        projectDocument(root, group, "api-group", "Orders", { parentId: id, apis: [model] }),
        projectDocument(root, model, "api", "1.0.0", {
          source: "MANUAL", version: "1.0.0", specificationType: "asyncapi", specificationVersion: "3.0.0",
          specifications: [{ filePath: sourcePath, isRoot: true }],
          operations: [{ id: operation, name: "sendOrder", type: "asyncapi", channel: "orders.eu", method: "send" }],
        }),
        [`${root}/resources/${sourcePath}`, source],
      ], id);
      expect((await catalog.listOperations(model)).map(({ id: saved }) => saved)).toEqual([operation]);
      expect((await catalog.operationInfo(operation)).responseSchemas).toMatchObject({
        payload: { type: "string", minLength: 3 },
      });
    } finally {
      if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
    }
  });

  test("keeps the first API readable during a service edit", async ({ catalog, run }) => {
    const service = await catalog.createSystem(tokenized(run, "new-graphql-service"), "EXTERNAL");
    const newName = tokenized(run, "renamed-graphql-service");
    try {
      const group = await catalog.createSpecificationGroup(service.id, "Orders");
      const started = await catalog.importSpecification(group.id, {
        name: "orders.graphql",
        mimeType: "text/plain",
        buffer: Buffer.from("type Query { find: Order } type Order { id: ID! }"),
      });
      const [imported, saved] = await Promise.all([
        catalog.awaitSpecificationImport(started),
        catalog.updateSystem(service.id, { ...service, name: newName }),
      ]);
      expect(saved.name).toBe(newName);
      expect(imported.operations.map(({ name }) => name)).toEqual(["find"]);
      const operation = imported.operations[0];
      expect(await catalog.operationInfo(operation.id)).toMatchObject({ id: operation.id });
      expect(await catalog.getSystem(service.id)).toMatchObject({ name: newName, protocol: "graphql" });
    } finally {
      if (await catalog.holds(`/v1/systems/${service.id}`)) await catalog.deleteSystem(service.id);
    }
  });

  test("export reports a conflict for a shared source path", async ({ catalog, run }) => {
    const id = randomUUID();
    const fixture = project(id, tokenized(run, "shared-source-path"), run);
    const path = "contracts/openapi.yaml";
    try {
      for (const [version, status] of [["1.0", "CREATED"], ["2.0", "UPDATED"]]) {
        const entries: [string, string][] = fixture.api(version).map(([name, value]) => [
          name.replace(fixture.sourcePath(version), path), value.replace(fixture.sourcePath(version), path),
        ]);
        const imported = await catalog.importArchive("/v1/import/system", await zipOf([
          fixture.service, fixture.group(fixture.groupId, [version], "api-group"), ...entries,
        ]));
        expect(imported.status(), await imported.text()).toBe(200);
        expect(await imported.json()).toEqual([expect.objectContaining({ id, status })]);
      }
      const response = await catalog.raw("get", `/v1/export/system?systemIds=${id}`);
      expect(response.status(), await response.text()).toBe(409);
      expect(await response.text()).toContain(path);
      expect(await response.text()).toContain(fixture.apiId("1.0"));
      expect(await response.text()).toContain(fixture.apiId("2.0"));
    } finally {
      if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
    }
  });

  test("a mixed project keeps operation IDs and merges versions", async ({ catalog, folder, run }) => {
    const name = tokenized(run, "mixed-api");
    const { id } = await catalog.createSystem(name, "EXTERNAL");
    const fixture = project(id, name, run);
    const { groupId, legacyId, legacyOperation, apiId, operationId, sourcePath, sourceText, service, group, legacy, api, root } = fixture;
    let chainId: string | undefined;
    try {
      const { chain, caller, selection, info } = await test.step("Import the mixed project and link a chain", async () => {
        await catalog.deleteSystem(id);
        await importProject(catalog, [service, group(groupId, ["1.1"], "specification-group"), legacy, ...api("1.1")], id);

        const chain = await catalog.createChain(tokenized(run, "mixed-api-caller"), folder.id);
        chainId = chain.id;
        const caller = await catalog.createElement(chain.id, "service-call");
        const selection = {
          integrationSystemId: id,
          integrationSpecificationGroupId: groupId,
          integrationSpecificationId: legacyId,
          integrationOperationId: legacyOperation,
          integrationOperationPath: "/orders",
          integrationOperationMethod: "POST",
        };
        await catalog.patchElementProperties(chain.id, caller.id, { systemType: "EXTERNAL", ...selection });

        const historical = await catalog.operationInfo(legacyOperation);
        expect(historical.requestSchema).toEqual({});
        expect(historical.responseSchemas).toEqual(fixture.historicalResponse);
        const info = await catalog.operationInfo(operationId("1.1"));
        expect(info).toMatchObject({
          requestSchema: { "application/json": { properties: { quantity: { type: "integer" } } } },
          responseSchemas: { "201": { "application/json": { properties: { id: { type: "string" } } } } },
        });
        return { chain, caller, selection, info };
      });

      await test.step("Merge a new version and check the existing links", async () => {
        const additionalVersion = await zipOf([service, group(groupId, ["1.2"], "api-group"), ...api("1.2")]);
        const merged = await catalog.importArchive("/v1/import/system", additionalVersion, "api-update.zip");
        expect(merged.status(), await merged.text()).toBe(200);
        expect(await merged.json()).toEqual([expect.objectContaining({ id, status: "UPDATED" })]);
        expect((await catalog.listModels(groupId)).map((model) => model.id).sort()).toEqual([legacyId, apiId("1.1"), apiId("1.2")].sort());
        expect((await catalog.getElement(chain.id, caller.id)).properties).toMatchObject(selection);
        expect(await catalog.getOperation(legacyOperation)).toMatchObject({ modelId: legacyId, name: "createOrder" });
        expect(await catalog.getOperation(operationId("1.1"))).toMatchObject({
          modelId: apiId("1.1"),
          name: "createOrder",
        });
      });

      await test.step("Compare the archive and source imports", async () => {
        const comparison = await catalog.importSpecificationGroup(
          id, tokenized(run, "orders-source"),
          { name: "openapi.yaml", mimeType: "application/yaml", buffer: Buffer.from(sourceText("1.1")) },
        );
        const comparisonGroup = await catalog.awaitSpecificationImport(comparison);
        expect(comparisonGroup.operations.map(({ name, method, path }) => ({ name, method, path }))).toEqual([
          { name: "createOrder", method: "POST", path: "/orders" },
        ]);
        const comparisonInfo = await catalog.operationInfo(comparisonGroup.operations[0].id);
        expect(comparisonInfo).toEqual({ ...info, id: comparisonInfo.id });
        await catalog.deleteSpecificationGroup(comparison.specificationGroupId!);
      });

      await test.step("Reject a complete export and a chain export that selects the historical version", async () => {
        const responses = [
          await catalog.raw("get", `/v1/export/system?systemIds=${id}`),
          await catalog.exportSystemsByPost([id], [selection.integrationSpecificationId]),
        ];
        for (const response of responses) {
          expect(response.status()).toBe(409);
          expect(response.headers()["content-disposition"]).toBeUndefined();
          const { errorMessage } = await response.json();
          for (const part of [id, groupId, legacyId, "source", "CIP_EXPORT_LEGACY_FORMAT=true"]) {
            expect(errorMessage).toContain(part);
          }
        }
      });

      const exported = await test.step("Export only the two selected API versions", async () => {
        const response = await catalog.exportSystemsByPost([id], [apiId("1.1"), apiId("1.2")]);
        expect(response.status()).toBe(200);
        const archive = await response.body();
        expect(await entryNames(archive)).toEqual([
          service[0], `${root}/${groupId}.api-group.cip.yaml`,
          ...api("1.1").map(([file]) => file), ...api("1.2").map(([file]) => file),
        ].sort());
        expect(yaml.load(await entryText(archive, service[0]))).toMatchObject({
          id,
          content: { migrations: expect.stringContaining("103") },
        });
        expect(yaml.load(await entryText(archive, `${root}/${groupId}.api-group.cip.yaml`))).toMatchObject({
          id: groupId,
          content: { apis: expect.arrayContaining([apiId("1.1"), apiId("1.2")]) },
        });
        for (const file of [service[0], `${root}/${groupId}.api-group.cip.yaml`,
          `${root}/${apiId("1.1")}.api.cip.yaml`, `${root}/${apiId("1.2")}.api.cip.yaml`]) {
          expect(validateDocument(yaml.load(await entryText(archive, file))), file).toEqual([]);
        }
        expect(await entryText(archive, `${root}/resources/${sourcePath("1.1")}`)).toBe(sourceText("1.1"));
        return archive;
      });

      await test.step("Reimport the selected versions without losing the chain's historical version", async () => {
        const repeated = await catalog.importArchive("/v1/import/system", exported, "api-project-export.zip");
        expect(repeated.status(), await repeated.text()).toBe(200);
        expect(await repeated.json()).toEqual([expect.objectContaining({ id, status: "UPDATED" })]);
        expect((await catalog.listModels(groupId)).map((model) => model.id).sort()).toEqual([legacyId, apiId("1.1"), apiId("1.2")].sort());
        expect(await catalog.operationInfo(operationId("1.1"))).toEqual(info);
        expect(await catalog.operationInfo(legacyOperation)).toMatchObject({ responseSchemas: fixture.historicalResponse });
        expect((await catalog.getElement(chain.id, caller.id)).properties).toMatchObject(selection);
      });
    } finally {
      if (chainId) await catalog.deleteChain(chainId);
      if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
    }
  });

  test("an older archive keeps the protocol for existing APIs", async ({ catalog, run }) => {
    const { id } = await catalog.createSystem(tokenized(run, "older-service-archive"), "EXTERNAL");
    try {
      const archive = await test.step("Export the service without APIs", () => catalog.exportSystems([id]));
      const { operation, info } = await test.step("Import OpenAPI and read the operation", async () => {
        const { operations } = await catalog.awaitSpecificationImport(await catalog.importSpecificationGroup(
          id, "Orders", readSpecificationFixture("orders.openapi.yaml"),
        ));
        const operation = operations.find(({ name }) => name === "createOrder")!;
        const info = await catalog.operationInfo(operation.id);
        expect(info.requestSchema).toHaveProperty("application/json");
        return { operation, info };
      });
      await test.step("Reimport the older archive", async () => {
        const imported = await catalog.importArchive("/v1/import/system", archive);
        expect(imported.status(), await imported.text()).toBe(200);
        expect(await imported.json()).toEqual([expect.objectContaining({ id, status: "UPDATED" })]);
      });
      await test.step("Read the retained protocol and operation", async () => {
        expect(await catalog.operationInfo(operation.id)).toEqual(info);
        expect(await catalog.getSystem(id)).toMatchObject({ protocol: "http" });
      });
    } finally {
      await catalog.deleteSystem(id);
    }
  });

  test("service import rejects a conflicting protocol", async ({ catalog, run }) => {
    const { id } = await catalog.createSystem(tokenized(run, "conflicting-service-archive"), "EXTERNAL");
    try {
      const emptyArchive = await test.step("Export the service without APIs", () => catalog.exportSystems([id]));
      const { graphql, graphqlArchive } = await test.step("Import the GraphQL API and export the service", async () => {
        const { specifications: [graphql] } = await catalog.awaitSpecificationImport(await catalog.importSpecificationGroup(
          id, "Events", {
            name: "events.graphql",
            mimeType: "application/graphql",
            buffer: Buffer.from(conformanceFile("graphql-subscription", "source.input.graphql")),
          },
        ));
        return { graphql, graphqlArchive: await catalog.exportSystems([id]) };
      });
      await test.step("Restore the service without APIs", async () => {
        await catalog.deleteSystem(id);
        await expectImportedServices(await catalog.importArchive("/v1/import/system", emptyArchive), [{ id }]);
      });
      const { operation, info } = await test.step("Import OpenAPI and read the operation", async () => {
        const { operations } = await catalog.awaitSpecificationImport(await catalog.importSpecificationGroup(
          id, "Orders", readSpecificationFixture("orders.openapi.yaml"),
        ));
        const operation = operations.find(({ name }) => name === "createOrder")!;
        return { operation, info: await catalog.operationInfo(operation.id) };
      });
      await test.step("Check that the conflicting archive is rejected", async () => {
        const rejected = await catalog.importArchive("/v1/import/system", graphqlArchive);
        expect(rejected.status(), await rejected.text()).toBe(207);
        expect(await rejected.json()).toEqual([expect.objectContaining({
          id, status: "ERROR", message: expect.stringMatching(/HTTP.*GRAPHQL/),
        })]);
        expect(await catalog.holds(`/v1/models/${graphql.id}`)).toBe(false);
        expect(await catalog.operationInfo(operation.id)).toEqual(info);
      });
    } finally {
      if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
    }
  });

  for (const version of ["1.0", "1.1"]) {
    for (const contentCase of ["same source", "changed route"]) {
      test(`rejects duplicate version ${version} with the ${contentCase}`, async ({ catalog, run }) => {
        const id = randomUUID();
        const { service, group, groupId, legacy, api, operationId, sourceText } =
          project(id, tokenized(run, "duplicate-api"), run);
        const byId = (left: { id: string }, right: { id: string }) => left.id.localeCompare(right.id);
        try {
          await importProject(catalog, [service, group(groupId, ["1.1"], "api-group"), legacy, ...api("1.1")], id);
          const before = (await catalog.listModels(groupId)).sort(byId);
          const operation = await catalog.operationInfo(operationId("1.1"));
          const original = sourceText(version);
          const buffer = Buffer.from(contentCase === "same source" ? original : original.replace("/orders:", "/other-orders:"));
          const started = await catalog.importSpecification(groupId, {
            name: "openapi.yaml", mimeType: "application/yaml", buffer,
          });
          await expect.poll(async () => {
            const response = await catalog.raw("get", `/v1/import/${started.id}`);
            return { status: response.status(), body: await response.json() };
          }).toMatchObject({
            status: 400,
            body: { errorMessage: `Specification with the version '${version}' already exists` },
          });

          expect((await catalog.listModels(groupId)).sort(byId)).toEqual(before);
          expect(await catalog.operationInfo(operationId("1.1"))).toEqual(operation);
        } finally {
          if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
        }
      });
    }
  }

  const replacementCases = [
    { title: "replaces an API after deleting the version", section: "specifications", link: false },
    { title: "replaces an API after deleting the group", section: "specificationGroups", link: false },
    { title: "replaces an API after deleting its calling chain", section: "specifications", link: true },
    { title: "replaces an API after deleting its owner service", section: "services", link: false },
  ] as const;

  for (const { title, section, link } of replacementCases) {
    test(title, async ({ catalog, folder, run }) => {
      const id = randomUUID();
      const { service, group, groupId, otherGroupId, api, apiId, operationId } =
        project(id, tokenized(run, "replace-api-owner"), run);
      let chainId: string | undefined;
      try {
        await importProject(catalog, [service, group(groupId, ["1.1"], "api-group"), ...api("1.1")], id);
        const modelId = apiId("1.1");
        const original = await catalog.operationInfo(operationId("1.1"));
        if (link) {
          const chain = await catalog.createChain(tokenized(run, "replace-api-owner-caller"), folder.id);
          chainId = chain.id;
          const caller = await catalog.createElement(chainId, "service-call");
          await catalog.patchElementProperties(chainId, caller.id, {
            systemType: "EXTERNAL",
            integrationSystemId: id,
            integrationSpecificationGroupId: groupId,
            integrationSpecificationId: modelId,
            integrationOperationId: operationId("1.1"),
            integrationOperationMethod: "POST",
            integrationOperationPath: "/orders",
          });
        }
        const deleteId = section === "specifications" ? modelId : section === "services" ? id : groupId;
        const instructions = yaml.dump({
          [section]: { delete: [deleteId] },
          ...(chainId ? { chains: { delete: [chainId] } } : {}),
        });
        const archive = await zipOf([
          service, group(otherGroupId, ["1.1"], "api-group"), ...api("1.1"),
          ["import-instructions.yaml", instructions],
        ]);

        const started = await catalog.importV3(archive);
        expect(started.status(), await started.text()).toBe(202);
        const { importId } = await started.json();
        await expect.poll(async () => {
          const result: ImportSessionV3 = await (await catalog.importSessionV3(importId)).json();
          if (result.error) {
            return result.error;
          }
          return (await catalog.listSpecificationGroups(id)).map(({ id: importedGroupId }) => importedGroupId)
            .includes(otherGroupId);
        }).toBe(true);

        expect((await catalog.listModels(otherGroupId)).map(({ id: importedModelId }) => importedModelId)).toEqual([modelId]);
        expect(await catalog.operationInfo(operationId("1.1"))).toEqual(original);
        if (chainId) expect(await catalog.holds(`/v1/chains/${chainId}`)).toBe(false);
      } finally {
        if (chainId && await catalog.holds(`/v1/chains/${chainId}`)) await catalog.deleteChain(chainId);
        if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
      }
    });
  }

  const ownershipCases = [
    { title: "service import rejects an API with no owner", original: [], other: false, version: "v1" },
    { title: "service import rejects two owners for an API", original: ["1.1"], other: true, version: "v1" },
    { title: "service import refuses to move an API to another group", original: null, other: true, version: "v1" },
    { title: "project import rejects two owners for an API", original: ["1.1"], other: true, version: "v3" },
  ] as const;

  for (const { title, original, other, version } of ownershipCases) {
    test(title, async ({ catalog, run }) => {
      const id = randomUUID();
      const { service, group, groupId, otherGroupId, api, apiId, operationId } =
        project(id, tokenized(run, "api-owners"), run);
      const independentId = randomUUID();
      const independentService = project(independentId, tokenized(run, "independent-api"), run).service;
      try {
        const snapshot = await test.step("Import a project with one API owner", async () => {
          await importProject(catalog, [service, group(groupId, ["1.1"], "api-group"), ...api("1.1")], id);
          return catalog.operationInfo(operationId("1.1"));
        });
        await test.step("Reject the invalid project before any writes", async () => {
          const groupFiles = [
            ...(original ? [group(groupId, [...original], "api-group")] : []),
            ...(other ? [group(otherGroupId, ["1.1"], "api-group")] : []),
          ];
          const archive = await zipOf([independentService, service, ...groupFiles, ...api("1.1")]);
          const ids = other ? [apiId("1.1"), groupId, otherGroupId] : [apiId("1.1")];
          if (version === "v3") {
            const started = await catalog.importV3(archive);
            expect(started.status(), await started.text()).toBe(202);
            const { importId } = await started.json();
            await expect.poll(async () => {
              const result: ImportSessionV3 = await (await catalog.importSessionV3(importId)).json();
              return result.error;
            }).toEqual(expect.stringContaining(apiId("1.1")));
          } else {
            const response = await catalog.importArchive("/v1/import/system", archive, "invalid-api-project.zip");
            expect(response.status()).toBe(207);
            const rows: Array<{ id: string; message: string }> = await response.json();
            expect(rows).toEqual([expect.objectContaining({ id, status: "ERROR" })]);
            for (const affected of ids) expect(rows[0].message).toContain(affected);
          }
          expect(await catalog.holds(`/v1/systems/${independentId}`)).toBe(false);
        });
        await test.step("Read the original project and operation", async () => {
          expect((await catalog.listSpecificationGroups(id)).map((item) => item.id)).toEqual([groupId]);
          expect((await catalog.listModels(groupId)).map((model) => model.id)).toEqual([apiId("1.1")]);
          expect(await catalog.operationInfo(operationId("1.1"))).toEqual(snapshot);
        });
      } finally {
        if (await catalog.holds(`/v1/systems/${independentId}`)) await catalog.deleteSystem(independentId);
        if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
      }
    });
  }

  for (const [mode, field] of [["service", "operationList"], ["project", "specificationList"]] as const) {
    test(`${mode} import continues past a bad ${field} field`, async ({ catalog, run }) => {
      const badId = randomUUID();
      const goodId = randomUUID();
      const bad = project(badId, tokenized(run, "api-bad-field"), run);
      const good = project(goodId, tokenized(run, "api-healthy-sibling"), run);
      const badFiles = bad.api("1.1");
      const document = yaml.load(badFiles[0][1]) as { content: Record<string, unknown> };
      const correctField = field === "operationList" ? "operations" : "specifications";
      document.content[field] = document.content[correctField];
      delete document.content[correctField];
      badFiles[0][1] = yaml.dump(document);
      const archive = await zipOf([
        bad.service, bad.group(bad.groupId, ["1.1"], "api-group"), ...badFiles,
        good.service, good.group(good.groupId, ["1.1"], "api-group"), ...good.api("1.1"),
      ]);
      try {
        let rows: Array<{ id: string; status: string; message?: string }>;
        if (mode === "project") {
          const started = await catalog.importV3(archive);
          expect(started.status(), await started.text()).toBe(202);
          const { importId } = await started.json();
          await expect.poll(async () => {
            const session = await catalog.importSessionV3(importId);
            return ((await session.json()) as ImportSessionV3).done;
          }).toBe(true);
          const session = await catalog.importSessionV3(importId);
          expect(session.status()).toBe(207);
          const data = await session.json() as { result: { systems: typeof rows } };
          rows = data.result.systems;
        } else {
          const response = await catalog.importArchive("/v1/import/system", archive);
          expect(response.status(), await response.text()).toBe(207);
          rows = await response.json();
        }
        expect(rows).toEqual(expect.arrayContaining([
          expect.objectContaining({ id: goodId, status: "CREATED" }),
          expect.objectContaining({ id: badId, status: "ERROR", message: expect.stringContaining(`content.${field}`) }),
        ]));
        expect(await catalog.holds(`/v1/systems/${badId}`)).toBe(false);
        expect(await catalog.operationInfo(good.operationId("1.1"))).toMatchObject({
          id: good.operationId("1.1"),
        });
      } finally {
        for (const id of [badId, goodId]) {
          if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
        }
      }
    });
  }

  test("a failed first import leaves the service protocol unset", async ({ catalog, run }) => {
    const service = await catalog.createSystem(tokenized(run, "failed-first-import"), "EXTERNAL");
    const name = tokenized(run, "retry-group");
    try {
      const job = await catalog.importSpecificationGroup(service.id, name, {
        name: "broken.graphql", mimeType: "application/graphql", buffer: Buffer.from("type Query {"),
      });
      await expect.poll(async () => (await catalog.raw("get", `/v1/import/${job.id}`)).status()).toBe(400);
      await expect.poll(() => catalog.listSpecificationGroups(service.id)).toEqual([]);
      expect(await catalog.getSystem(service.id)).not.toHaveProperty("protocol");

      const result = await catalog.awaitSpecificationImport(
        await catalog.importSpecificationGroup(service.id, name, orderSpecification("1.0.0", "payments")),
      );
      expect(result.operations).toContainEqual(expect.objectContaining({ path: "/payments" }));
      expect(await catalog.getSystem(service.id)).toMatchObject({ protocol: "http" });
    } finally {
      await catalog.deleteSystem(service.id);
    }
  });

  test("a rejected source upload leaves the new group name available", async ({ catalog, run }) => {
    const service = await catalog.createSystem(tokenized(run, "rejected-source"), "EXTERNAL");
    const groupName = tokenized(run, "source-retry");
    const first = orderSpecification("1.0.0", "payments");
    const second = orderSpecification("2.0.0", "orders");
    try {
      await test.step("Reject an archive with two independent OpenAPI roots", async () => {
        const archive = await zipOf([["payments.yaml", first.buffer.toString()], ["orders.yaml", second.buffer.toString()]]);
        await expect(catalog.importSpecificationGroup(service.id, groupName, {
          name: "two-roots.zip", mimeType: "application/zip", buffer: archive,
        })).rejects.toThrow(/POST .* answered 400:.*multiple OpenAPI definitions \(payments\.yaml, orders\.yaml\)/s);
        expect(await catalog.listSpecificationGroups(service.id)).toEqual([]);
        expect(await catalog.getSystem(service.id)).not.toHaveProperty("protocol");
      });

      await test.step("Retry the same group with one specification", async () => {
        const result = await catalog.awaitSpecificationImport(
          await catalog.importSpecificationGroup(service.id, groupName, first),
        );
        expect(result.specifications.map(({ version }) => version)).toEqual(["1.0.0"]);
        expect(result.operations).toContainEqual(expect.objectContaining({ path: "/payments" }));
      });
    } finally {
      await catalog.deleteSystem(service.id);
    }
  });

  for (const { fixture, title, dependencies, responseSchema, otherOperation, missingReference } of [
    {
      fixture: "openapi31-unreferenced-webhook",
      title: "keeps OpenAPI operations with unused webhooks on reimport",
      dependencies: [],
      responseSchema: { type: "string" },
    },
    {
      fixture: "openapi31-missing-example",
      title: "keeps an OpenAPI response schema without its example file",
      dependencies: ["types.yaml"],
      responseSchema: { type: "string", pattern: "^ORD-" },
    },
    {
      fixture: "openapi31-example-file-chain",
      title: "keeps a response schema with an unavailable example alias",
      dependencies: ["types.yaml", "examples.yaml"],
      responseSchema: { type: "string", pattern: "^ORD-" },
    },
    {
      fixture: "openapi31-unused-component",
      title: "reads OpenAPI schemas despite an unused component",
      dependencies: [],
      responseSchema: { type: "string", pattern: "^ORD-" },
    },
    {
      fixture: "openapi31-other-operation",
      title: "isolates OpenAPI schemas by operation",
      dependencies: [],
      responseSchema: { type: "string", pattern: "^ORD-" },
      otherOperation: true,
    },
    {
      fixture: "openapi31-other-operation",
      title: "reports a missing local schema for its operation",
      dependencies: [],
      responseSchema: { type: "string", pattern: "^ORD-" },
      otherOperation: true,
      missingReference: "#/components/schemas/Details",
    },
  ]) {
    test(title, async ({ catalog, run }) => {
      const id = randomUUID();
      const groupId = `${id}-orders`;
      const modelId = `${groupId}-1.0.0`;
      const operationId = `${modelId}-listOrders`;
      const directory = `services/${id}`;
      const sourceDirectory = `source-${modelId}`;
      const rootSource = otherOperation
        ? readSpecificationFixture("openapi31-other-operation.yaml").buffer.toString()
          .replace("./details.yaml#/Details", missingReference ?? "./details.yaml#/Details")
        : conformanceFile(fixture, "source.input.yaml");
      const sources = [
        { name: "orders.yaml", text: rootSource, mainSource: true },
        ...dependencies.map((name) => ({ name, text: conformanceFile(fixture, name), mainSource: false })),
      ];
      const expected = {
        id: operationId,
        requestSchema: {},
        responseSchemas: { "200": { "application/json": responseSchema } },
      };

      try {
        await test.step("Import the historical archive and read the saved operation", async () => {
          await importProject(catalog, [
            projectDocument(directory, id, "service", tokenized(run, fixture), {
              integrationSystemType: "EXTERNAL", protocol: "HTTP",
            }),
            projectDocument(directory, groupId, "specification-group", "Orders", { parentId: id }),
            projectDocument(directory, modelId, "specification", "1.0.0", {
              parentId: groupId,
              version: "1.0.0",
              specificationSources: sources.map(({ name, mainSource }) => ({
                id: randomUUID(), name, fileName: `${sourceDirectory}/${name}`, mainSource,
              })),
              operations: [
                { ...expected, name: "listOrders", method: "GET", path: "/orders" },
                ...(otherOperation ? [{
                  id: `${modelId}-readOther`, name: "readOther", method: "GET", path: "/other",
                  requestSchema: {}, responseSchemas: {},
                }] : []),
              ],
            }),
            ...sources.map(({ name, text }): [string, string] => [`${directory}/resources/${sourceDirectory}/${name}`, text]),
          ], id);
          expect(await catalog.operationInfo(operationId)).toMatchObject(expected);
        });
        const archive = await test.step("Export the API with its original OpenAPI source", async () => {
          const exported = await catalog.exportSystems([id]);
          expect(await entryNames(exported)).toContain(`${directory}/${modelId}.api.cip.yaml`);
          for (const { name, text } of sources) {
            expect(await entryText(exported, `${directory}/resources/${sourceDirectory}/${name}`)).toBe(text);
          }
          return exported;
        });
        await test.step("Reimport the archive and read the same operation", async () => {
          await catalog.deleteSystem(id);
          await expectImportedServices(await catalog.importArchive("/v1/import/system", archive), [{ id }]);
          expect(await catalog.operationInfo(operationId)).toMatchObject(expected);
          if (otherOperation) {
            const brokenId = `${modelId}-readOther`;
            const broken = await catalog.raw("get", `/v1/operations/${brokenId}/info`);
            expect(broken.status()).toBe(400);
            const { errorMessage } = await broken.json();
            expect(errorMessage).toContain(brokenId);
            expect(errorMessage).toContain(missingReference ?? "details.yaml");
          }
        });
      } finally {
        if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
      }
    });
  }

  async function reimportApiWithoutSource(
    catalog: Catalog,
    run: string,
    id: string,
    files: [string, string][],
    removed: string,
  ) {
    const { operation, original } = await test.step("Import and read the complete API", async () => {
      const imported = await catalog.awaitSpecificationImport(await catalog.importSpecificationGroup(
        id, tokenized(run, "orders"),
        { name: "orders.zip", mimeType: "application/zip", buffer: await zipOf(files) },
      ));
      const operation = imported.operations.find(({ name }) => name === "listOrders")!;
      const original = await catalog.operationInfo(operation.id);
      expect(original.responseSchemas["200"]["application/json"]).toMatchObject({ type: "string", pattern: "^ORD-" });
      return { operation, original };
    });

    await test.step("Reimport with the listed source missing", async () => {
      const exported = await catalog.exportSystems([id]);
      const filenames = await entryNames(exported);
      const removedPath = `services/${id}/resources/source-${operation.modelId}/${removed}`;
      expect(filenames).toContain(removedPath);
      const entries = await Promise.all(filenames.filter((name) => name !== removedPath)
        .map(async (name): Promise<[string, string]> => [name, await entryText(exported, name)]));
      await catalog.deleteSystem(id);
      await expectImportedServices(await catalog.importArchive("/v1/import/system", await zipOf(entries)), [{ id }]);
    });
    return { operation, original };
  }

  test("a missing source blocks only the operation that needs it", async ({ catalog, run }) => {
    const { id } = await catalog.createSystem(tokenized(run, "missing-api-source"), "EXTERNAL");
    try {
      const { operation, original } = await reimportApiWithoutSource(catalog, run, id, [
        ["orders.yaml", readSpecificationFixture("openapi31-other-operation.yaml").buffer.toString()],
        ["details.yaml", "Details: {type: integer}\n"],
      ], "details.yaml");

      expect((await catalog.operationInfo(operation.id)).responseSchemas).toEqual(original.responseSchemas);
      const operations = await catalog.listOperations(operation.modelId);
      const broken = operations.find(({ name }) => name === "readOther")!;
      const response = await catalog.raw("get", `/v1/operations/${broken.id}/info`);
      expect(response.status()).toBe(400);
      const { errorMessage } = await response.json();
      expect(errorMessage).toContain(broken.id);
      expect(errorMessage).toContain("details.yaml");
    } finally {
      if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
    }
  });

  test("reads a schema with a missing listed example file", async ({ catalog, run }) => {
    const { id } = await catalog.createSystem(tokenized(run, "missing-api-example"), "EXTERNAL");
    try {
      const fixture = "openapi31-example-fragment";
      const { operation, original } = await reimportApiWithoutSource(catalog, run, id, [
        ["orders.yaml", conformanceFile(fixture, "source.input.yaml")],
        ["types.yaml", conformanceFile(fixture, "types.yaml")],
        ["examples.yaml", "recent: {value: ORD-1}\n"],
      ], "examples.yaml");

      expect((await catalog.operationInfo(operation.id)).responseSchemas).toEqual(original.responseSchemas);
    } finally {
      if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
    }
  });

  for (const variant of ["root", "secondary file", "local alias"]) {
    test(`reads operations from a Path Item overlay at the ${variant}`, async ({ catalog, run }) => {
      const { id } = await catalog.createSystem(tokenized(run, "external-path"), "EXTERNAL");
      const fixture = variant === "root" ? "openapi31-external-path-parameters" : "openapi31-nested-path-parameters";
      let source = conformanceFile(fixture, "source.input.yaml");
      const files: [string, string][] = ["path.yaml", "parameters.yaml"]
        .map((filename) => [filename, conformanceFile(fixture, filename)]);
      if (variant !== "root") {
        source = variant === "secondary file"
          ? source.replace('"#/components/pathItems/Orders"', '"./paths/overlay.yaml#/Orders"').split("\ncomponents:")[0] + "\n"
          : source.replace('"./overlay.yaml#/Orders"', '"./paths/overlay.yaml#/Orders"');
        const overlay = conformanceFile(fixture, "overlay.yaml").replaceAll("'./", "'../");
        files.push(["paths/overlay.yaml", overlay]);
      }
      files.unshift(["source.input.yaml", source]);
      try {
        const operations = await test.step("Upload the path and its dependencies", async () => {
          const imported = await catalog.awaitSpecificationImport(await catalog.importSpecificationGroup(
            id, tokenized(run, "orders"),
            { name: "orders.zip", mimeType: "application/zip", buffer: await zipOf(files) },
          ));
          expect(imported.operations.map(({ name }) => name).sort()).toEqual(["createOrder", "listOrders"]);
          return imported.operations;
        });
        const parameter = { in: "query", name: "limit", required: true, schema: { type: "integer", minimum: 5 } };
        const parameters = [parameter, { in: "query", name: "region", required: true, schema: { type: "string" } }];
        const expected = await test.step("Read query parameters declared on the operation and the path", async () => {
          const infos = await Promise.all(operations.map(({ id }) => catalog.operationInfo(id)));
          for (const info of infos) {
            expect(info.specification).toMatchObject({ parameters });
            expect(info.requestSchema).toMatchObject({ parameters });
          }
          return infos;
        });
        await test.step("Reimport without changing operation IDs or schemas", async () => {
          const archive = await catalog.exportSystems([id]);
          const resourcePath = `services/${id}/resources/source-${operations[0].modelId}`;
          for (const [filename, source] of files) {
            expect(await entryText(archive, `${resourcePath}/${filename}`)).toBe(source);
          }
          await catalog.deleteSystem(id);
          await expectImportedServices(await catalog.importArchive("/v1/import/system", archive), [{ id }]);
          expect(await Promise.all(operations.map(({ id }) => catalog.operationInfo(id)))).toEqual(expected);
        });
      } finally {
        if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
      }
    });
  }

  test("a multi-file source resolves request schemas", async ({ catalog, run }) => {
    const { id } = await catalog.createSystem(tokenized(run, "multi-source"), "EXTERNAL");
    const openapi = {
      openapi: "3.0.3",
      info: { title: "Payments", version: "1.1" },
      paths: {
        "/payments": {
          post: {
            operationId: "createPayment",
            requestBody: { $ref: "./bodies.yaml#/body" },
            responses: { "204": { description: "Payment created" } },
          },
        },
      },
    };
    const schemas = { Payment: { type: "object", properties: { amount: { type: "integer" } } } };
    const bodies = {
      body: { content: { "application/json": { schema: { $ref: "#/value" } } } },
      value: { $ref: "./schemas.json#/Payment" },
    };
    const files = [
      ["openapi.yaml", yaml.dump(openapi)],
      ["bodies.yaml", yaml.dump(bodies)],
      ["schemas.json", JSON.stringify(schemas)],
    ] as const;
    try {
      const { operation, info } = await test.step("Import the files and read the request schema", async () => {
        const result = await catalog.awaitSpecificationImport(await catalog.importSpecificationGroup(
          id,
          tokenized(run, "payments-multi"),
          { name: "payment-api.zip", mimeType: "application/zip", buffer: await zipOf(files) },
        ));
        const [operation] = result.operations;
        expect(result.operations).toEqual([
          expect.objectContaining({ name: "createPayment", path: "/payments", method: "POST" }),
        ]);
        const info = await catalog.operationInfo(operation.id);
        expect(info.requestSchema).toMatchObject({
          "application/json": { type: "object", properties: { amount: { type: "integer" } } },
        });
        expect(info.responseSchemas).toEqual({ "204": {} });
        return { operation, info };
      });
      const exported = await test.step("Export the original source files", async () => {
        const archive = await catalog.exportSystems([id]);
        for (const [name, contents] of files) {
          expect(await entryText(archive, `services/${id}/resources/source-${operation.modelId}/${name}`)).toBe(contents);
        }
        return archive;
      });
      await test.step("Reimport the archive and read the same operation", async () => {
        await catalog.deleteSystem(id);
        await expectImportedServices(await catalog.importArchive("/v1/import/system", exported), [{ id }]);
        expect(await catalog.operationInfo(operation.id)).toEqual(info);
      });
    } finally {
      if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
    }
  });

  test("a source import preserves an API with a colliding ID", async ({ catalog, run }) => {
    const { id } = await catalog.createSystem(tokenized(run, "api-id-collision"), "EXTERNAL");
    const name = tokenized(run, "Payments");
    try {
      const { firstModel, firstOperation, originalInfo, firstSource, originalSource } = await test.step("Import the first API and record its operation and source", async () => {
        const first = await catalog.awaitSpecificationImport(await catalog.importSpecificationGroup(
          id, name, orderSpecification("public-1.0", "payments"),
        ));
        const firstModel = first.specifications[0];
        const firstOperation = first.operations.find(({ name }) => name === "createOrder")!;
        const originalInfo = await catalog.operationInfo(firstOperation.id);
        const originalArchive = await catalog.exportSystems([id]);
        const firstSource = `services/${id}/resources/source-${firstModel.id}/openapi.yaml`;
        const originalSource = await entryText(originalArchive, firstSource);
        return { firstModel, firstOperation, originalInfo, firstSource, originalSource };
      });

      await test.step("Import the colliding API and verify both IDs", async () => {
        const second = await catalog.awaitSpecificationImport(await catalog.importSpecificationGroup(
          id, `${name}-public`, orderSpecification("1.0", "payments-public"),
        ));
        const secondModel = second.specifications[0];
        const secondOperation = second.operations.find(({ name }) => name === "createOrder")!;
        expect(secondModel.id).not.toBe(firstModel.id);
        expect((await catalog.listModels(firstModel.specificationGroupId)).map(({ id }) => id)).toEqual([firstModel.id]);
        expect(await catalog.operationInfo(firstOperation.id)).toEqual(originalInfo);
        expect(await entryText(await catalog.exportSystems([id]), firstSource)).toBe(originalSource);
        expect(secondOperation.path).toBe("/payments-public");
        expect(await catalog.getOperation(secondOperation.id)).toMatchObject({ modelId: secondModel.id });
      });
    } finally {
      await catalog.deleteSystem(id);
    }
  });

  test("source import collisions preserve exported chain links", async ({ catalog, folder, run }) => {
    const { id } = await catalog.createSystem(tokenized(run, "operation-id-collision"), "EXTERNAL");
    const source = (version: string, name: string, path: string) => {
      const file = orderSpecification(version, path);
      return { ...file, buffer: Buffer.from(file.buffer.toString().replace("operationId: createOrder", `operationId: ${name}`)) };
    };
    const secondSource = source("1.0-orders", "get", "second");
    let chainId: string | undefined;
    try {
      const { id: groupId } = await catalog.createSpecificationGroup(id, tokenized(run, "Orders"));
      const seed = await catalog.exportSystems([id]);
      const { first, second } = await test.step("Import both versions and read their operations", async () => {
        const firstResult = await catalog.awaitSpecificationImport(await catalog.importSpecification(
          groupId, source("1.0", "orders-get", "first"),
        ));
        const secondResult = await catalog.awaitSpecificationImport(await catalog.importSpecification(groupId, secondSource));
        const first = firstResult.operations.find(({ name }) => name === "orders-get")!;
        const second = secondResult.operations.find(({ name }) => name === "get")!;
        expect(second.id).not.toBe(first.id);
        expect(await catalog.getOperation(first.id)).toMatchObject({ path: "/first" });
        expect(await catalog.getOperation(second.id)).toMatchObject({ path: "/second" });
        return { first, second };
      });

      const { serviceZip, chainZip, exportedChainId, elementId, selection } = await test.step("Export the service and a chain calling the second operation", async () => {
        const chain = await catalog.createChain(tokenized(run, "source-collision-caller"), folder.id);
        chainId = chain.id;
        const caller = await catalog.createElement(chain.id, "service-call");
        const selection = {
          systemType: "EXTERNAL", integrationSystemId: id, integrationSpecificationGroupId: groupId,
          integrationSpecificationId: second.modelId, integrationOperationId: second.id,
          integrationOperationPath: "/second", integrationOperationMethod: "POST",
        };
        await catalog.patchElementProperties(chain.id, caller.id, selection);
        return {
          serviceZip: await catalog.exportSystems([id]),
          chainZip: await catalog.exportChains([chain.id]),
          exportedChainId: chain.id,
          elementId: caller.id,
          selection,
        };
      });

      await test.step("Set up a destination where the second version owns the original ID", async () => {
        await catalog.deleteChain(exportedChainId);
        await catalog.deleteSystem(id);
        await expectImportedServices(await catalog.importArchive("/v1/import/system", seed), [{ id }]);
        const result = await catalog.awaitSpecificationImport(await catalog.importSpecification(groupId, secondSource));
        expect(result.operations).toContainEqual(expect.objectContaining({
          id: first.id, modelId: second.modelId, path: "/second",
        }));
      });

      await test.step("Import both exports and follow the chain link to the destination operation", async () => {
        const response = await catalog.importArchive("/v1/import/system", serviceZip);
        expect(response.status(), await response.text()).toBe(200);
        expect(await response.json()).toEqual([expect.objectContaining({ id, status: "UPDATED" })]);
        await importChainArchive(catalog, chainZip, exportedChainId);
        const element = await catalog.getElement(exportedChainId, elementId);
        expect(element.properties).toMatchObject({ ...selection, integrationOperationId: first.id });
        expect(await catalog.getOperation(first.id)).toMatchObject({ modelId: second.modelId, path: "/second" });
      });
    } finally {
      if (chainId && await catalog.holds(`/v1/chains/${chainId}`)) await catalog.deleteChain(chainId).catch(leftBehind(chainId));
      if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
    }
  });

  test("an archive keeps operation links after an ID collision", async ({ catalog, run }) => {
    const name = tokenized(run, "archive-operation-id");
    const { id } = await catalog.createSystem(name, "EXTERNAL");
    const root = `services/${id}`;
    const chainId = randomUUID();
    const elementId = randomUUID();
    try {
      const { groupId, first } = await test.step("Import the version that owns the operation ID", async () => {
        const source = orderSpecification("1.0", "first");
        const result = await catalog.awaitSpecificationImport(await catalog.importSpecificationGroup(
          id, tokenized(run, "Orders"),
          { ...source, buffer: Buffer.from(source.buffer.toString().replace("operationId: createOrder", "operationId: orders-get")) },
        ));
        return {
          first: result.operations.find(({ name }) => name === "orders-get")!,
          groupId: result.specifications[0].specificationGroupId,
        };
      });

      const version = "1.0-orders";
      const modelId = `${groupId}-${version}`;
      const filePath = `source-${modelId}/openapi.yaml`;
      const archive = await zipOf([
        projectDocument(root, id, "external-service", name, { protocol: "HTTP" }, "service"),
        projectDocument(root, groupId, "api-group", tokenized(run, "Orders"), { parentId: id, apis: [modelId] }),
        projectDocument(root, modelId, "api", version, {
          version, source: "MANUAL", specificationType: "openapi",
          specifications: [{ filePath, isRoot: true }],
          operations: [{ id: first.id, name: "get", type: "openapi", method: "post", path: "/second" }],
        }),
        [`${root}/resources/${filePath}`, orderSpecification(version, "second").buffer.toString()
          .replace("operationId: createOrder", "operationId: get")],
      ]);
      const selection = {
        systemType: "EXTERNAL", integrationSystemId: id, integrationSpecificationGroupId: groupId,
        integrationSpecificationId: modelId, integrationOperationId: first.id,
      };
      await test.step("Merge the archived API and keep both operations", async () => {
        const merged = await catalog.importArchive("/v1/import/system", archive, "workspace.zip");
        expect(merged.status(), await merged.text()).toBe(200);
        expect(await catalog.getOperation(first.id)).toMatchObject({ modelId: first.modelId, path: "/first" });
      });
      const [second] = await catalog.listOperations(modelId);
      expect(second).toMatchObject({ name: "get", path: "/second" });
      expect(second.id).not.toBe(first.id);
      await test.step("Reimport the service archive and retain the assigned ID", async () => {
        const repeated = await catalog.importArchive("/v1/import/system", archive, "workspace.zip");
        expect(repeated.status(), await repeated.text()).toBe(200);
        expect((await catalog.listOperations(modelId)).map(({ id }) => id)).toEqual([second.id]);
      });

      const chain = projectDocument(`chains/${chainId}`, chainId, "chain", tokenized(run, "archive-caller"), {
        elements: [{ id: elementId, type: "service-call", name: "Call the second version", properties: selection }],
        dependencies: [], deployAction: "NONE",
      });
      await test.step("Import the chain and resolve its operation in the selected API", async () => {
        await importChainArchive(catalog, await zipOf([chain]), chainId);
        expect((await catalog.getElement(chainId, elementId)).properties)
          .toMatchObject({ ...selection, integrationOperationId: second.id });
      });

      await test.step("Reimport the original chain as a standalone YAML file", async () => {
        const response = await catalog.upload("post", "/v1/catalog/import", {
          multipart: {
            file: { name: `${chainId}.chain.cip.yaml`, mimeType: "application/yaml", buffer: Buffer.from(chain[1]) },
            chainCommitRequests: JSON.stringify([{ id: chainId, deployAction: "NONE" }]),
          },
        });
        expect(response.status(), await response.text()).toBe(200);
        expect(await response.json()).toMatchObject({ chains: [{ id: chainId, status: "UPDATED" }] });
        expect((await catalog.getElement(chainId, elementId)).properties)
          .toMatchObject({ ...selection, integrationOperationId: second.id });
      });

      const chainZip = await test.step("Export the chain with the assigned ID", async () => {
        const archive = await catalog.exportChains([chainId]);
        expect(yaml.load(await entryText(archive, chain[0]))).toMatchObject({
          content: { elements: [{ id: elementId, properties: { integrationOperationId: second.id } }] },
        });
        return archive;
      });

      await test.step("Recreate the destination with the original operation ID", async () => {
        await catalog.deleteChain(chainId);
        await catalog.deleteSystem(id);
        await expectImportedServices(await catalog.importArchive("/v1/import/system", archive, "destination.zip"), [{ id }]);
        expect(await catalog.getOperation(first.id)).toMatchObject({ modelId, path: "/second" });
      });

      await test.step("Import the re-export and resolve the destination operation ID", async () => {
        await importChainArchive(catalog, chainZip, chainId);
        expect((await catalog.getElement(chainId, elementId)).properties).toMatchObject(selection);
        expect(await catalog.getOperation(first.id)).toMatchObject({ modelId, path: "/second" });
      });
    } finally {
      const existing = await catalog.raw("get", `/v1/chains/${chainId}`);
      if (existing.ok()) await catalog.deleteChain(chainId).catch(leftBehind(chainId));
      if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
    }
  });

  test("concurrent source imports allocate different API IDs", async ({ catalog, run }) => {
    const { id } = await catalog.createSystem(tokenized(run, "concurrent-api-import"), "EXTERNAL");
    const name = tokenized(run, "Concurrent Payments");

    try {
      const [firstGroup, secondGroup] = await test.step("Create both API groups", async () => {
        const first = await catalog.awaitSpecificationImport(await catalog.importSpecificationGroup(
          id, name, orderSpecification("0.1", "first"),
        ));
        const second = await catalog.awaitSpecificationImport(await catalog.importSpecificationGroup(
          id, `${name}-public`, orderSpecification("0.1", "second"),
        ));
        const [firstGroup, secondGroup] = [first.specifications[0], second.specifications[0]]
          .map(({ specificationGroupId }) => specificationGroupId);
        return [firstGroup, secondGroup];
      });

      await test.step("Import both versions and check their distinct IDs", async () => {
        const started = await Promise.all([
          catalog.importSpecification(firstGroup, orderSpecification("public-1.0", "private-payments")),
          catalog.importSpecification(secondGroup, orderSpecification("1.0", "public-payments")),
        ]);
        const imports = await Promise.allSettled(started.map((each) => catalog.awaitSpecificationImport(each)));
        const [privateApi, publicApi] = imports.map((result) => {
          if (result.status === "rejected") throw result.reason;
          return result.value;
        });

        expect(privateApi.specifications[0].id).not.toBe(publicApi.specifications[0].id);
        expect(privateApi.operations).toContainEqual(expect.objectContaining({ path: "/private-payments" }));
        expect(publicApi.operations).toContainEqual(expect.objectContaining({ path: "/public-payments" }));
        for (const { operations } of [privateApi, publicApi]) {
          const operation = operations.find(({ name }) => name === "createOrder")!;
          expect(await catalog.operationInfo(operation.id)).toMatchObject({ id: operation.id });
        }
      });
    } finally {
      await catalog.deleteSystem(id);
    }
  });

  test("an old WSDL archive keeps each operation's binding on export", async ({ catalog, run }) => {
    const name = tokenized(run, "historical-wsdl");
    const id = randomUUID();
    const groupId = `${id}-hello`;
    const apiId = `${groupId}-1.0.0`;
    const operationId = `${apiId}-sayHello`;
    const directory = `services/${id}`;
    const sourcePath = `source-${apiId}/hello.wsdl`;
    const wsdl = wsdlWithSameNamedOperations(readSpecificationFixture("hello.wsdl").buffer.toString(), {
      repeatFirstPort: true,
    });

    try {
      await test.step("Import the historical WSDL archive", () => importProject(catalog, [
        projectDocument(directory, id, "service", name, { integrationSystemType: "EXTERNAL", protocol: "SOAP" }),
        projectDocument(directory, groupId, "specification-group", "hello", { parentId: id }),
        projectDocument(directory, apiId, "specification", "1.0.0", {
          parentId: groupId,
          version: "1.0.0",
          operations: [operationId, `${operationId}-1`, `${operationId}-2`]
            .map((id) => ({ id, name: "sayHello", method: "POST", path: "" })),
          specificationSources: [{ id: randomUUID(), name: "hello.wsdl", fileName: sourcePath, mainSource: true }],
        }),
        [`${directory}/resources/${sourcePath}`, wsdl],
      ], id));
      const exported = await test.step("Export both bindings with their original operation IDs", async () => {
        const archive = await catalog.exportSystems([id]);
        const api = yaml.load(await entryText(archive, `${directory}/${apiId}.api.cip.yaml`)) as {
          content: { operations: Array<{ id: string; binding: string }> };
        };
        expect(Object.fromEntries(api.content.operations.map(({ id, binding }) => [id, binding]))).toEqual({
          [operationId]: "HelloBinding",
          [`${operationId}-1`]: "HelloBinding",
          [`${operationId}-2`]: "HelloOtherBinding",
        });
        return archive;
      });
      await test.step("Reimport the API and read each binding's XML schema", async () => {
        await catalog.deleteSystem(id);
        await expectImportedServices(await catalog.importArchive("/v1/import/system", exported), [{ id }]);
        for (const [id, binding, property] of [
          [operationId, "HelloBinding", "firstName"],
          [`${operationId}-1`, "HelloBinding", "firstName"],
          [`${operationId}-2`, "HelloOtherBinding", "greeting"],
        ]) {
          expect(await catalog.operationInfo(id)).toMatchObject({
            specification: { protocol: "SOAP", binding },
            requestSchema: { "application/xml": { properties: { [property]: { type: "string" } } } },
            responseSchemas: { "200": { "application/xml": { properties: { greeting: { type: "string" } } } } },
          });
        }
      });
    } finally {
      if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
    }
  });

  test("rejects a stale SOAP binding on archive reimport", async ({ catalog, run }) => {
    const { id } = await catalog.createSystem(tokenized(run, "renamed-wsdl-binding"), "EXTERNAL");
    try {
      const { operations: [operation] } = await catalog.awaitSpecificationImport(
        await catalog.importSpecificationGroup(id, "Hello", readSpecificationFixture("hello.wsdl")),
      );
      const original = await catalog.operationInfo(operation.id);
      const originalArchive = await catalog.exportSystems([id]);
      const archive = await JSZip.loadAsync(originalArchive);
      const source = Object.keys(archive.files).find((path) => path.endsWith("/hello.wsdl"))!;
      const wsdl = await archive.file(source)!.async("string");
      archive.file(source, wsdl.replaceAll("HelloBinding", "GreetingBinding"));

      await catalog.deleteSystem(id);
      const response = await catalog.importArchive("/v1/import/system", await archive.generateAsync({ type: "nodebuffer" }));

      expect(response.status(), await response.text()).toBe(207);
      expect(await response.text()).toContain(`Operation ${operation.id}`);
      expect(await catalog.holds(`/v1/systems/${id}`)).toBe(false);
      await expectImportedServices(await catalog.importArchive("/v1/import/system", originalArchive), [{ id }]);
      expect(await catalog.operationInfo(operation.id)).toEqual(original);
    } finally {
      if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
    }
  });

  test("restores a WSDL after import assigned a new operation ID", async ({ catalog, run }) => {
    const first = await catalog.createSystem(tokenized(run, "occupied-soap-id"), "EXTERNAL");
    const second = await catalog.createSystem(tokenized(run, "restore-soap-id"), "EXTERNAL");
    try {
      const upload = async (id: string) => catalog.awaitSpecificationImport(
        await catalog.importSpecificationGroup(id, "Hello", readSpecificationFixture("hello.wsdl")),
      );
      const occupied = (await upload(first.id)).operations[0];
      const original = (await upload(second.id)).operations[0];
      const before = await catalog.operationInfo(original.id);
      const archive = await JSZip.loadAsync(await catalog.exportSystems([second.id]));
      const paths = Object.keys(archive.files);
      const apiPath = paths.find((path) => path.endsWith(".api.cip.yaml"))!;
      const api = yaml.load(await archive.file(apiPath)!.async("string")) as { content: { operations: { id: string }[] } };
      api.content.operations[0].id = occupied.id;
      archive.file(apiPath, yaml.dump(api));
      const complete = await archive.generateAsync({ type: "nodebuffer" });
      archive.remove(paths.find((path) => path.endsWith("/hello.wsdl"))!);
      await catalog.deleteSystem(second.id);
      await expectImportedServices(
        await catalog.importArchive("/v1/import/system", await archive.generateAsync({ type: "nodebuffer" })),
        [{ id: second.id }],
      );
      const [saved] = await catalog.listOperations(original.modelId);
      expect(saved.id).not.toBe(occupied.id);
      expect((await catalog.raw("get", `/v1/operations/${saved.id}/info`)).status()).toBe(400);

      for (let attempt = 0; attempt < 2; attempt++) {
        const response = await catalog.importArchive("/v1/import/system", complete);
        expect(response.status(), await response.text()).toBe(200);
        expect(await catalog.operationInfo(saved.id)).toEqual({ ...before, id: saved.id });
      }
      expect((await catalog.getOperation(occupied.id)).modelId).toBe(occupied.modelId);
    } finally {
      await catalog.deleteSystem(first.id);
      if (await catalog.holds(`/v1/systems/${second.id}`)) await catalog.deleteSystem(second.id);
    }
  });

  test("restores a missing WSDL on archive reimport", async ({ catalog, run }) => {
    const { id } = await catalog.createSystem(tokenized(run, "missing-soap-source"), "EXTERNAL");
    try {
      const { operations: [operation] } = await catalog.awaitSpecificationImport(
        await catalog.importSpecificationGroup(id, "Hello", readSpecificationFixture("hello.wsdl")),
      );
      const original = await catalog.operationInfo(operation.id);
      const complete = await catalog.exportSystems([id]);
      const incomplete = await JSZip.loadAsync(complete);
      const source = Object.keys(incomplete.files).find((path) => path.endsWith("/hello.wsdl"))!;
      incomplete.remove(source);

      await catalog.deleteSystem(id);
      await expectImportedServices(
        await catalog.importArchive("/v1/import/system", await incomplete.generateAsync({ type: "nodebuffer" })),
        [{ id }],
      );
      const operationPath = `/v1/operations/${operation.id}/info`;
      const missing = await catalog.raw("get", operationPath);
      expect(missing.status()).toBe(400);
      expect(await missing.text()).toContain("hello.wsdl");

      const restored = await catalog.importArchive("/v1/import/system", complete);
      expect(restored.status(), await restored.text()).toBe(200);
      expect(await restored.json()).toEqual([expect.objectContaining({ id, status: "UPDATED" })]);
      const operationResponse = await catalog.raw("get", operationPath);
      expect(operationResponse.status(), await operationResponse.text()).toBe(200);
      expect(await operationResponse.json()).toEqual(original);
    } finally {
      if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
    }
  });

  test("exports a historical OpenAPI project with one root", async ({ catalog, run }) => {
    const id = randomUUID();
    const directory = `services/${id}`;
    const group = `${id}-orders`;
    const api = `${group}-1.0`;
    const operationId = `${api}-listOrders`;
    const sourcePath = `source-${api}`;
    const sources = {
      "orders.yaml": `
openapi: 3.0.3
info: { title: Orders, version: '1.0' }
paths:
  /orders:
    get:
      operationId: listOrders
      responses:
        '200':
          description: Orders
          content:
            application/json:
              schema: { type: string }
              examples:
                orders: { externalValue: './example.json' }
`,
      "example.json": '"Orders"',
    };
    try {
      await importProject(catalog, [
        projectDocument(directory, id, "service", tokenized(run, "historical-openapi-root"), {
          integrationSystemType: "EXTERNAL", protocol: "HTTP",
        }),
        projectDocument(directory, group, "specification-group", "Orders", { parentId: id }),
        projectDocument(directory, api, "specification", "1.0", {
          parentId: group, version: "1.0",
          operations: [{ id: operationId, name: "listOrders", method: "GET", path: "/orders" }],
          specificationSources: Object.keys(sources).map((name) => ({
            id: randomUUID(), name, fileName: `${sourcePath}/${name}`, mainSource: true,
          })),
        }),
        ...Object.entries(sources).map(([name, text]): [string, string] => [`${directory}/resources/${sourcePath}/${name}`, text]),
      ], id);

      const archive = await catalog.exportSystems([id]);
      const exported = yaml.load(await entryText(archive, `${directory}/${api}.api.cip.yaml`));
      expect(exported).toMatchObject({ content: {
        operations: [{ id: operationId }],
        specifications: [
          { filePath: `${sourcePath}/orders.yaml`, isRoot: true },
          { filePath: `${sourcePath}/example.json`, isRoot: false },
        ],
      } });
      for (const [file, text] of Object.entries(sources)) {
        expect(await entryText(archive, `${directory}/resources/${sourcePath}/${file}`)).toBe(text);
      }

      await catalog.deleteSystem(id);
      await expectImportedServices(await catalog.importArchive("/v1/import/system", archive), [{ id }]);
      expect(await catalog.operationInfo(operationId)).toMatchObject({
        id: operationId,
        responseSchemas: { "200": { "application/json": { type: "string" } } },
      });
    } finally {
      if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
    }
  });

  for (const [title, distinctRequest] of [
    ["an old VS Code WSDL operation keeps its request on reimport", true],
    ["an old VS Code WSDL keeps its saved schemas when ordinary export rejects its ambiguous binding", false],
  ] as const) {
    test(title, async ({ catalog, run }) => {
      const id = randomUUID();
      const directory = `services/${id}`;
      const groupId = `${id}-hello`;
      const apiId = `${groupId}-1.0.0`;
      const operationId = `${apiId}-sayHello`;
      const sourcePath = `source-${apiId}/hello.wsdl`;
      const name = tokenized(run, distinctRequest ? "legacy-vscode-wsdl" : "legacy-vscode-wsdl-ambiguous");
      const expected = JSON.parse(conformanceFile("wsdl-hello-service", "sayHello.expected.json"));
      const incomingSchemas = {
        requestSchema: distinctRequest ? expected.responseSchemas["200"] : expected.requestSchema,
        responseSchemas: expected.responseSchemas,
      };
      const wsdl = wsdlWithSameNamedOperations(conformanceFile("wsdl-hello-service", "source.input.wsdl"), {
        distinctRequest,
      });
      try {
        await test.step("Import a specification saved by the old VS Code WSDL parser", async () => {
          await importProject(catalog, [
            projectDocument(directory, id, "service", name, {
              integrationSystemType: "EXTERNAL", protocol: "SOAP",
            }),
            projectDocument(directory, groupId, "specification-group", "hello", { parentId: id }),
            projectDocument(directory, apiId, "specification", "1.0.0", {
              parentId: groupId,
              version: "1.0.0",
              operations: [{
                id: operationId, name: "sayHello", method: "POST", path: "",
                specification: { operationId: "sayHello" }, ...incomingSchemas,
              }],
              specificationSources: [{ id: randomUUID(), name: "hello.wsdl", fileName: sourcePath, mainSource: true }],
            }),
            [`${directory}/resources/${sourcePath}`, wsdl],
          ], id);
          expect(await catalog.operationInfo(operationId)).toMatchObject(incomingSchemas);
        });

        if (!distinctRequest) {
          const response = await catalog.raw("get", `/v1/export/system?systemIds=${id}`);
          expect(response.status()).toBe(409);
          expect((await response.json()).errorMessage).toContain("Cannot determine a unique WSDL binding");
          expect(await catalog.operationInfo(operationId)).toMatchObject(incomingSchemas);
          return;
        }

        const archive = await test.step("Export the operation with its binding", async () => {
          const exported = await catalog.exportSystems([id]);
          expect(await entryText(exported, `${directory}/resources/${sourcePath}`)).toBe(wsdl);
          const api = yaml.load(await entryText(exported, `${directory}/${apiId}.api.cip.yaml`));
          expect(api).toMatchObject({
            content: { operations: [{ id: operationId, protocol: "SOAP", binding: "HelloOtherBinding" }] },
          });
          return exported;
        });

        await test.step("Reimport and read the same operation schema", async () => {
          await catalog.deleteSystem(id);
          await expectImportedServices(await catalog.importArchive("/v1/import/system", archive), [{ id }]);
          expect(await catalog.operationInfo(operationId)).toMatchObject({
            id: operationId,
            specification: { operationId: "sayHello", protocol: "SOAP", binding: "HelloOtherBinding" },
            ...incomingSchemas,
          });
        });
      } finally {
        if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
      }
    });
  }

  test("a missing WSDL preserves the stored legacy response", async ({ catalog, run }) => {
    const id = randomUUID();
    const directory = `services/${id}`;
    const groupId = `${id}-hello`;
    const legacyId = `${groupId}-1.0.0`;
    const apiId = `${groupId}-2.0.0`;
    const legacyOperation = `${legacyId}-sayHello`;
    const apiOperation = `${apiId}-sayHello`;
    const responseSchemas = { "200": { "application/xml": { type: "string" } } };

    try {
      await test.step("Import a project whose WSDL sources are missing", async () => {
        await importProject(catalog, [
          projectDocument(directory, id, "service", tokenized(run, "missing-wsdl"), { integrationSystemType: "EXTERNAL", protocol: "SOAP" }),
          projectDocument(directory, groupId, "api-group", "hello", { parentId: id, apis: [apiId] }),
          projectDocument(directory, legacyId, "specification", "1.0.0", {
            parentId: groupId,
            version: "1.0.0",
            operations: [{ id: legacyOperation, name: "sayHello", method: "POST", path: "", responseSchemas }],
            specificationSources: [{
              id: randomUUID(), name: "hello-v1.wsdl", fileName: "source-hello-v1/hello-v1.wsdl", mainSource: true,
            }],
          }),
          projectDocument(directory, apiId, "api", "2.0.0", {
            specificationType: "wsdl",
            version: "2.0.0",
            operations: [{ id: apiOperation, name: "sayHello", type: "wsdl", protocol: "SOAP", binding: "HelloBinding" }],
            specifications: [{ filePath: "source-hello-v2/hello-v2.wsdl", isRoot: true }],
          }),
        ], id);
      });
      await test.step("Read both operations", async () => {
        const legacy = await catalog.raw("get", `/v1/operations/${legacyOperation}/info`);
        const api = await catalog.raw("get", `/v1/operations/${apiOperation}/info`);
        expect.soft(legacy.status()).toBe(200);
        const details = await legacy.json();
        expect.soft(details.requestSchema).toEqual({});
        expect.soft(details.responseSchemas).toEqual(responseSchemas);
        expect(api.status()).toBe(400);
        const error = await api.json();
        expect(error.errorMessage).toContain("source-hello-v2/hello-v2.wsdl");
        expect(error.errorMessage).toContain(apiOperation);
      });
    } finally {
      if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
    }
  });

  test("OpenAPI resolves local request and response references", async ({ catalog, run }) => {
    const { id } = await catalog.createSystem(tokenized(run, "local-bodies"), "EXTERNAL");
    try {
      const [operation] = await test.step("Import the OpenAPI file", async () => {
        const started = await catalog.importSpecificationGroup(id, tokenized(run, "payments"), {
          name: "payments.yaml",
          mimeType: "application/yaml",
          buffer: Buffer.from(conformanceFile("openapi30-local-bodies", "source.input.yaml")),
        });
        return (await catalog.awaitSpecificationImport(started)).operations;
      });
      await test.step("Read the request and the default response schemas", async () => {
        const { requestSchema, responseSchemas } = JSON.parse(conformanceFile("openapi30-local-bodies", "createPayment.expected.json"));
        expect(await catalog.operationInfo(operation.id)).toMatchObject({ requestSchema, responseSchemas });
      });
    } finally {
      await catalog.deleteSystem(id);
    }
  });

  test("an API project resolves local OpenAPI paths and parameters", async ({ catalog, run }) => {
    const id = randomUUID();
    const root = `services/${id}`;
    const groupId = `${id}-orders`;
    const modelId = `${groupId}-1.0`;
    const operationId = `${modelId}-list-orders`;
    const sourcePath = `source-${modelId}/openapi.yaml`;
    const source = `openapi: 3.1.0
info: { title: Orders, version: '1.0' }
paths:
  /orders:
    $ref: '#/components/pathItems/Orders'
    post:
      operationId: createOrder
      responses:
        '204': { description: Created }
components:
  pathItems:
    Orders:
      parameters:
        - $ref: '#/components/parameters/Limit'
        - $ref: '#/components/parameters/Region'
      get:
        operationId: listOrders
        parameters:
          - $ref: '#/components/parameters/Status'
          - { name: limit, in: query, schema: { type: integer, maximum: 10 } }
        responses:
          '200':
            description: Orders found
            content:
              application/json:
                schema: { type: string }
  parameters:
    Status: { name: status, in: query, schema: { type: string } }
    Limit: { name: limit, in: query, schema: { type: integer, maximum: 100 } }
    Region: { name: region, in: query, schema: { type: string } }
`;
    try {
      await test.step("Import the project with an OpenAPI path item reference", () => importProject(catalog, [
        projectDocument(root, id, "external-service", tokenized(run, "local-openapi-path"), { protocol: "HTTP" }, "service"),
        projectDocument(root, groupId, "api-group", "Orders", { parentId: id, apis: [modelId] }),
        projectDocument(root, modelId, "api", "1.0", {
          version: "1.0",
          specificationType: "openapi",
          specifications: [{ filePath: sourcePath, isRoot: true }],
          operations: [
            { id: operationId, name: "listOrders", type: "openapi", path: "/orders", method: "get" },
            { id: `${modelId}-create-order`, name: "createOrder", type: "openapi", path: "/orders", method: "post" },
          ],
        }),
        [`${root}/resources/${sourcePath}`, source],
      ], id));
      await test.step("Read the local operation alongside the referenced one", async () => {
        expect(await catalog.operationInfo(`${modelId}-create-order`)).toMatchObject({
          responseSchemas: { "204": {} },
        });
      });
      await test.step("Read the operation and its resolved parameter and response", async () => {
        const parameters = [
          { name: "status", in: "query", schema: { type: "string" } },
          { name: "limit", in: "query", schema: { type: "integer", maximum: 10 } },
          { name: "region", in: "query", schema: { type: "string" } },
        ];
        expect(await catalog.operationInfo(operationId)).toMatchObject({
          id: operationId,
          specification: { parameters },
          requestSchema: { parameters },
          responseSchemas: { "200": { "application/json": { type: "string" } } },
        });
      });
    } finally {
      if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
    }
  });

  test("nested body schemas resolve from their own directories", async ({ catalog, run }) => {
    const id = randomUUID();
    const groupId = `${id}-group`;
    const modelId = `${id}-orders`;
    const operationId = `${modelId}-createOrder31`;
    const directory = `services/${id}`;
    const fixture = "openapi31-same-named-nested-schemas";
    const files = ["source.input.yaml", "request/payload.yaml", "response/payload.yaml",
      "request/types/code.yaml", "response/types/code.yaml"];
    try {
      await test.step("Import the API project with both source directories", () => importProject(catalog, [
        projectDocument(directory, id, "external-service", tokenized(run, "nested-schemas"), { protocol: "HTTP" }, "service"),
        projectDocument(directory, groupId, "api-group", "Orders", { parentId: id, apis: [modelId] }),
        projectDocument(directory, modelId, "api", "1.0", {
          version: "1.0", specificationType: "openapi", specificationVersion: "3.1.0",
          specifications: files.map((name) => ({ id: randomUUID(), name, filePath: `source-orders/${name}`, isRoot: name === files[0] })),
          operations: [{ id: operationId, name: "createOrder31", type: "openapi", path: "/orders/31", method: "post" }],
        }),
        ...files.map((name): [string, string] => [`${directory}/resources/source-orders/${name}`, conformanceFile(fixture, name)]),
      ], id));
      await test.step("Read the distinct property types from the saved operation", async () => {
        expect(await catalog.operationInfo(operationId)).toMatchObject({
          id: operationId,
          requestSchema: { "application/json": { properties: { quantity31: { type: "integer", minimum: 10 } } } },
          responseSchemas: { "201": { "application/json": { properties: {
            confirmation31: { type: ["string", "null"], maxLength: 30 },
          } } } },
        });
      });
    } finally {
      if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
    }
  });

  test("a service export includes a shared schema once", async ({ catalog, run }) => {
    const id = randomUUID();
    const root = `services/${id}`;
    const groupId = `${id}-orders`;
    const versions = ["1.0", "2.0"];
    const modelId = (version: string) => `${groupId}-${version}`;
    const operationId = (version: string) => `${modelId(version)}-list-orders`;
    const shared = `source-${groupId}/types.yaml`;
    const sharedEntry = `${root}/resources/${shared}`;
    const schema = "Order: { type: object, properties: { orderId: { type: string } } }\n";
    const versionEntries = versions.flatMap((version): [string, string][] => {
      const filePath = `source-${modelId(version)}/orders.yaml`;
      return [
        projectDocument(root, modelId(version), "api", version, {
          version,
          specificationType: "openapi",
          specifications: [{ filePath, isRoot: true }, { filePath: shared }],
          operations: [{ id: operationId(version), name: "listOrders", type: "openapi", path: "/orders", method: "get" }],
        }),
        [`${root}/resources/${filePath}`, `openapi: 3.0.3
info: { title: Orders, version: '${version}' }
paths:
  /orders:
    get:
      operationId: listOrders
      responses:
        '200':
          description: Orders found
          content:
            application/json:
              schema: { $ref: '../source-${groupId}/types.yaml#/Order' }
`],
      ];
    });

    try {
      await test.step("Import two API versions that use a shared schema", () => importProject(catalog, [
        projectDocument(root, id, "external-service", tokenized(run, "shared-api-schema"), { protocol: "HTTP" }, "service"),
        projectDocument(root, groupId, "api-group", "Orders", { parentId: id, apis: versions.map(modelId) }),
        ...versionEntries,
        [sharedEntry, schema],
      ], id));
      const archive = await test.step("Export the service with one copy of the shared schema", async () => {
        const exported = await catalog.exportSystems([id]);
        expect((await entryNames(exported)).filter((entry) => entry === sharedEntry)).toEqual([sharedEntry]);
        expect(await entryText(exported, sharedEntry)).toBe(schema);
        return exported;
      });
      await test.step("Reimport the archive and read both response schemas", async () => {
        await catalog.deleteSystem(id);
        await expectImportedServices(await catalog.importArchive("/v1/import/system", archive), [{ id }]);
        for (const version of versions) {
          expect(await catalog.operationInfo(operationId(version))).toMatchObject({
            responseSchemas: { "200": { "application/json": { properties: { orderId: { type: "string" } } } } },
          });
        }
      });
    } finally {
      if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
    }
  });

  test("same-named WSDL bindings keep distinct XML schemas", async ({ catalog, run }) => {
    const { id } = await catalog.createSystem(tokenized(run, "wsdl-binding-namespaces"), "EXTERNAL");
    const fixture = "wsdl-multifile-bindings";
    async function checkOperations(modelId: string) {
      const operations = await catalog.listOperations(modelId);
      expect(operations.map(({ name }) => name)).toEqual(["sayHello", "sayHello"]);
      const infos = await Promise.all(operations.map(({ id: operationId }) => catalog.operationInfo(operationId)));
      for (const variant of ["hello", "team"]) {
        const expected = JSON.parse(conformanceFile(fixture, `sayHello-${variant}.expected.json`));
        const info = infos.find(({ specification }) => (specification as Record<string, unknown>).bindingNamespace === expected.specification.bindingNamespace);
        expect(info).toMatchObject({
          specification: expected.specification,
          requestSchema: expected.requestSchema,
          responseSchemas: expected.responseSchemas,
        });
        expect(info?.requestSchema).toEqual(expected.requestSchema);
      }
      return Object.fromEntries(infos.map((info) => [info.id, info.specification.bindingNamespace]));
    }
    try {
      const model = await test.step("Import the WSDL and check both XML schemas", async () => {
        const files = ["source.input.wsdl", "hello.wsdl", "team.wsdl", "request.xsd"]
          .map((file) => [file, conformanceFile(fixture, file)] as const);
        const started = await catalog.importSpecificationGroup(id, tokenized(run, "hello"), {
          name: "hello.zip", mimeType: "application/zip", buffer: await zipOf(files),
        });
        const { specifications: [imported] } = await catalog.awaitSpecificationImport(started);
        return { id: imported.id, operations: await checkOperations(imported.id) };
      });
      await test.step("Reimport the catalog export and read both original operations", async () => {
        const archive = await catalog.exportSystems([id]);
        await catalog.deleteSystem(id);
        await expectImportedServices(await catalog.importArchive("/v1/import/system", archive), [{ id }]);
        expect(await checkOperations(model.id)).toEqual(model.operations);
      });
    } finally {
      if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
    }
  });

  test("Protobuf without a package keeps its service name", async ({ catalog, run }) => {
    const { id } = await catalog.createSystem(tokenized(run, "protobuf-without-package"), "EXTERNAL");
    try {
      const { operation, modelId } = await test.step("Import the source and read the RPC", async () => {
        const input = conformanceFile("grpc-no-package", "source.input.proto");
        const started = await catalog.importSpecificationGroup(id, tokenized(run, "payments"), {
          name: "payments.proto", mimeType: "text/plain", buffer: Buffer.from(input),
        });
        const { operations: [operation], specifications: [model] } = await catalog.awaitSpecificationImport(started);
        expect(operation).toMatchObject({ method: "Pay", path: "Payments" });
        expect(await catalog.operationInfo(operation.id)).toMatchObject({
          requestSchema: { "application/json": {
            definitions: { PaymentRequest: { properties: { order: { $ref: "#/definitions/Order" } } } },
          } },
        });
        return { operation, modelId: model.id };
      });
      await test.step("Export the typed operation and reimport it with the same path and ID", async () => {
        const archive = await catalog.exportSystems([id]);
        const api = yaml.load(await entryText(archive, `services/${id}/${modelId}.api.cip.yaml`));
        expect(api).toMatchObject({
          content: { operations: [expect.objectContaining({ id: operation.id, package: "", javaPackage: "", service: "Payments" })] },
        });
        await catalog.deleteSystem(id);
        await expectImportedServices(await catalog.importArchive("/v1/import/system", archive), [{ id }]);
        expect(await catalog.getOperation(operation.id)).toMatchObject({ path: "Payments", modelId });
      });
    } finally {
      if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
    }
  });

  test("distinct unversioned GraphQL sources get separate versions", async ({ catalog, run }) => {
    const { id } = await catalog.createSystem(tokenized(run, "unversioned-graphql"), "EXTERNAL");
    const source = (field: string) => ({
      name: "orders.graphql", mimeType: "application/graphql",
      buffer: Buffer.from(`type Query { ${field}: String }\n`),
    });
    try {
      const first = await catalog.importSpecificationGroup(id, tokenized(run, "orders"), source("order"));
      const previous = await catalog.awaitSpecificationImport(first);
      const second = await catalog.awaitSpecificationImport(
        await catalog.importSpecification(first.specificationGroupId!, source("customer")),
      );

      expect(previous.specifications.map(({ version }) => version)).toEqual(["1.0.0"]);
      expect(second.specifications.map(({ version }) => version).sort()).toEqual(["1.0.0", "2.0.0"]);
      expect(previous.operations.map(({ name }) => name)).toEqual(["order"]);
      expect(second.operations.map(({ name }) => name)).toEqual(["customer"]);
    } finally {
      await catalog.deleteSystem(id);
    }
  });

  test("a GraphQL subscription survives service export", async ({ catalog, run }) => {
    const fixture = "graphql-subscription";
    const { id } = await catalog.createSystem(tokenized(run, fixture), "EXTERNAL");
    const expected = JSON.parse(conformanceFile(fixture, "orderChanged.expected.json"));
    try {
      const subscription = await test.step("Import the SDL and read the subscription", async () => {
        const { operations } = await catalog.awaitSpecificationImport(await catalog.importSpecificationGroup(
          id, tokenized(run, "Events"), {
            name: "events.graphql",
            mimeType: "application/graphql",
            buffer: Buffer.from(conformanceFile(fixture, "source.input.graphql")),
          },
        ));
        expect(operations).toEqual(expect.arrayContaining([
          expect.objectContaining({ name: expected.operationId, method: expected.method, path: expected.path }),
        ]));
        const operation = operations.find(({ name }) => name === expected.operationId)!;
        expect(await catalog.operationInfo(operation.id)).toMatchObject({ specification: expected.specification });
        return operation;
      });
      const exported = await test.step("Export the typed GraphQL operation", async () => {
        const archive = await catalog.exportSystems([id]);
        const api = yaml.load(await entryText(archive, `services/${id}/${subscription.modelId}.api.cip.yaml`));
        expect(api).toMatchObject({
          content: { operations: expect.arrayContaining([
            expect.objectContaining({ id: subscription.id, ...expected.typed }),
          ]) },
        });
        return archive;
      });
      await test.step("Reimport the archive and read the same subscription", async () => {
        await catalog.deleteSystem(id);
        await expectImportedServices(await catalog.importArchive("/v1/import/system", exported), [{ id }]);
        expect(await catalog.getOperation(subscription.id)).toMatchObject({ method: expected.method, path: expected.path });
        expect(await catalog.operationInfo(subscription.id)).toMatchObject({ specification: expected.specification });
      });
    } finally {
      if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
    }
  });

  test("GraphQL operations derive omitted SDL from the source", async ({ catalog, run }) => {
    const id = randomUUID();
    const directory = `services/${id}`;
    const groupId = `${id}-events`;
    const modelId = `${groupId}-1.0.0`;
    const sourcePath = "source-events/events.graphql";
    const fixture = "graphql-subscription";
    const source = conformanceFile(fixture, "source.input.graphql");
    const expected = ["health", "orderChanged"].map((name) => {
      const { method, path } = JSON.parse(conformanceFile(fixture, `${name}.expected.json`));
      return { id: `${modelId}-${name}`, name, method, path };
    });
    const operations = expected.map(({ id, name, method }) => ({
      id, name, type: "graphql", operationType: method,
    }));
    const documents: [string, string][] = [
      projectDocument(directory, id, "external-service", tokenized(run, "graphql-without-sdl"), {
        protocol: "GRAPHQL",
      }, "service"),
      projectDocument(directory, groupId, "api-group", "Events", { parentId: id, apis: [modelId] }),
      projectDocument(directory, modelId, "api", "1.0.0", {
        version: "1.0.0",
        specificationType: "graphql",
        specifications: [{ filePath: sourcePath, isRoot: true }],
        operations,
      }),
      [`${directory}/resources/${sourcePath}`, source],
    ];

    try {
      await test.step("Import the GraphQL API without embedded SDL", () =>
        importProject(catalog, documents, id));
      await test.step("Read the operation paths and metadata", async () => {
        expect(await catalog.listOperations(modelId)).toEqual(expect.arrayContaining(
          expected.map((operation) => expect.objectContaining(operation)),
        ));
        for (const { id, path } of expected) {
          expect(await catalog.operationInfo(id)).toMatchObject({ specification: { operation: path } });
        }
      });
      await test.step("Export and reimport the same operation IDs and paths", async () => {
        const archive = await catalog.exportSystems([id]);
        await catalog.deleteSystem(id);
        await expectImportedServices(await catalog.importArchive("/v1/import/system", archive), [{ id }]);
        expect(await catalog.listOperations(modelId)).toEqual(expect.arrayContaining(
          expected.map((operation) => expect.objectContaining(operation)),
        ));
      });
    } finally {
      if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
    }
  });

  for (const origin of ["catalog", "VS Code"]) {
    test(`a historical GraphQL operation from ${origin} survives export`, async ({ catalog, run }) => {
      const id = randomUUID();
      const directory = `services/${id}`;
      const groupId = `${id}-graphql`;
      const modelId = `${groupId}-1.0.0`;
      const sourcePath = "source-graphql/legacy.graphql";
      const fixture = "graphql-historical";
      const source = conformanceFile(fixture, "source.input.graphql");
      const saved = JSON.parse(conformanceFile(fixture, "operations.saved.json")) as {
        operations: { name: string; method: string; path: string; specification: { operation: string } }[];
      };
      const operations = saved.operations.map((operation) => ({
        ...operation,
        id: `${modelId}-${operation.name}`,
        path: origin === "catalog" ? operation.specification.operation : operation.path,
      }));

      try {
        await test.step("Import the operations recorded by the old parser", async () => {
          await importProject(catalog, [
            projectDocument(directory, id, "service", tokenized(run, "historical-graphql"), {
              integrationSystemType: "EXTERNAL", protocol: "GRAPHQL",
            }),
            projectDocument(directory, groupId, "specification-group", "Audit", { parentId: id }),
            projectDocument(directory, modelId, "specification", "1.0.0", {
              parentId: groupId,
              version: "1.0.0",
              source: "MANUAL",
              operations,
              specificationSources: [{ id: randomUUID(), name: "legacy.graphql", fileName: sourcePath, mainSource: true }],
            }),
            [`${directory}/resources/${sourcePath}`, source],
          ], id);
          for (const operation of operations) {
            const info = await catalog.operationInfo(operation.id);
            expect(info.specification).toEqual(operation.specification);
            expect(info).not.toHaveProperty("requestSchema");
            expect(info).not.toHaveProperty("responseSchemas");
          }
        });
        const exported = await test.step("Export the typed operations with their original IDs", async () => {
          const archive = await catalog.exportSystems([id]);
          const api = yaml.load(await entryText(archive, `${directory}/${modelId}.api.cip.yaml`));
          expect(api).toMatchObject({ content: { operations: expect.arrayContaining(
            operations.map(({ id, method, path }) => expect.objectContaining({ id, operationType: method, sdl: path })),
          ) } });
          return archive;
        });
        await test.step("Reimport the archive and read both operations", async () => {
          await catalog.deleteSystem(id);
          await expectImportedServices(await catalog.importArchive("/v1/import/system", exported), [{ id }]);
          for (const { id, specification } of operations) {
            const info = await catalog.operationInfo(id);
            expect(info.specification).toEqual(specification);
            expect(info).not.toHaveProperty("requestSchema");
            expect(info).not.toHaveProperty("responseSchemas");
          }
        });
      } finally {
        if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
      }
    });
  }

  test("a Protobuf API derives its Java package from source", async ({ catalog, run }) => {
    const id = randomUUID();
    const groupId = `${id}-payments`;
    const apiId = `${groupId}-1.0.0`;
    const operation = {
      id: `${apiId}-PaymentService.Pay`,
      name: "PaymentService.Pay",
      type: "protobuf",
      package: "payments",
      service: "PaymentService",
      rpcMethod: "Pay",
    };
    const service = `services/${id}`;
    const sourcePath = `source-${apiId}/payments.proto`;
    const source = conformanceFile("grpc-qualified-types", "source.input.proto");
    const archive = await zipOf([
      projectDocument(service, id, "external-service", tokenized(run, "protobuf-api"), { protocol: "GRPC" }, "service"),
      projectDocument(service, groupId, "api-group", "Payments", { parentId: id, apis: [apiId] }),
      projectDocument(service, apiId, "api", "1.0.0", {
        version: "1.0.0",
        specificationType: "protobuf",
        operations: [operation],
        specifications: [{ filePath: sourcePath, isRoot: true }],
      }),
      [`${service}/resources/${sourcePath}`, source],
    ]);
    const checkRpc = async () => {
      const details = await catalog.operationInfo(operation.id);
      expect(details.requestSchema).toMatchObject({
        "application/json": {
          $ref: "#/definitions/payments.PayRequest",
          definitions: { "payments.PayRequest": { type: "object" } },
        },
      });
      expect(details.responseSchemas).toMatchObject({
        200: {
          "application/json": {
            $ref: "#/definitions/google.protobuf.Empty",
            definitions: { "google.protobuf.Empty": { type: "object", properties: {} } },
          },
        },
      });
      expect(await catalog.getOperation(operation.id)).toMatchObject({
        id: operation.id, method: "Pay", path: "org.example.PaymentService", modelId: apiId,
      });
    };

    try {
      await test.step("Import the project and read the RPC schemas", async () => {
        await expectImportedServices(await catalog.importArchive("/v1/import/system", archive), [{ id }]);
        await checkRpc();
      });
      const exported = await test.step("Export the API with both packages", async () => {
        const exported = await catalog.exportSystems([id]);
        const api = yaml.load(await entryText(exported, `${service}/${apiId}.api.cip.yaml`));
        expect(api).toMatchObject({
          content: { operations: [{ ...operation, javaPackage: "org.example" }] },
        });
        return exported;
      });
      await test.step("Reimport the API and read the same operation", async () => {
        await catalog.deleteSystem(id);
        await expectImportedServices(await catalog.importArchive("/v1/import/system", exported), [{ id }]);
        await checkRpc();
      });
    } finally {
      if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
    }
  });

  for (const { fixture, dependency, operation, title } of [
    {
      fixture: "openapi31-linked-documents",
      dependency: "shared.yaml",
      operation: "readOrder",
      title: "imports the entry of two linked OpenAPI documents",
    },
    {
      fixture: "openapi31-webhook-document",
      dependency: "events.yaml",
      operation: "listOrders",
      title: "keeps the root when webhooks link another OpenAPI document",
    },
  ]) {
    test(title, async ({ catalog, run }) => {
      const { id } = await catalog.createSystem(tokenized(run, fixture), "EXTERNAL");
      const root = "source.input.yaml";
      const source = conformanceFile(fixture, root);
      const shared = conformanceFile(fixture, dependency);
      try {
        const started = await catalog.importSpecificationGroup(
          id, tokenized(run, "linked-documents"),
          { name: "orders.zip", mimeType: "application/zip", buffer: await zipOf([[dependency, shared], [root, source]]) },
        );
        const { specifications, operations } = await catalog.awaitSpecificationImport(started);
        expect(specifications).toHaveLength(1);
        const [model] = specifications;
        expect(operations).toEqual([expect.objectContaining({ name: operation, path: "/orders" })]);
        const info = await catalog.operationInfo(operations[0].id);
        expect(info.responseSchemas).toMatchObject({ "200": { "application/json": { type: "string" } } });

        const archive = await catalog.exportSystems([id]);
        const document = yaml.load(await entryText(archive, `services/${id}/${model.id}.api.cip.yaml`));
        expect(document).toMatchObject({
          content: { specifications: expect.arrayContaining([
            expect.objectContaining({ name: root, isRoot: true }),
            expect.objectContaining({ name: dependency, isRoot: false }),
          ]) },
        });
        await catalog.deleteSystem(id);
        await expectImportedServices(await catalog.importArchive("/v1/import/system", archive), [{ id }]);
        expect(await catalog.operationInfo(operations[0].id)).toEqual(info);

        const unrelated = await zipOf([["orders-v1.yaml", shared], ["orders-v2.yaml", shared.replace("1.0.0", "2.0.0")]]);
        await expect(catalog.importSpecificationGroup(id, tokenized(run, "unrelated-documents"), {
          name: "unrelated.zip", mimeType: "application/zip", buffer: unrelated,
        })).rejects.toThrow(/POST .* answered 400:.*multiple OpenAPI definitions \(orders-v1\.yaml, orders-v2\.yaml\)/s);
      } finally {
        if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
      }
    });
  }

  test("Protobuf ZIP order preserves the RPC version", async ({ catalog, run }) => {
    const { id } = await catalog.createSystem(tokenized(run, "protobuf-archive"), "EXTERNAL");
    const fixture = "grpc-imported-service";
    const messages = ["common-v1.0.0.proto", conformanceFile(fixture, "common-v1.0.0.proto")] as const;
    const rpc = ["source.input.v2.0.0.proto", conformanceFile(fixture, "source.input.v2.0.0.proto")] as const;

    try {
      for (const [groupName, entries] of [
        ["dependency-first", [messages, rpc]],
        ["rpc-first", [rpc, messages]],
      ] as const) {
        await test.step(`Import ${groupName} ZIP and verify the RPC version and root`, async () => {
          const started = await catalog.importSpecificationGroup(
            id,
            tokenized(run, groupName),
            { name: "payments.zip", mimeType: "application/zip", buffer: await zipOf(entries) },
          );
          const { specifications, operations } = await catalog.awaitSpecificationImport(started);
          expect(specifications.map(({ version }) => version), groupName).toEqual(["2.0.0"]);
          expect(operations.map(({ name }) => name).sort()).toEqual(["Orders.Submit", "Status.Ping"]);
          const submit = operations.find(({ name }) => name === "Orders.Submit")!;
          expect(submit).toMatchObject({ method: "Submit", path: "orders.Orders" });
          expect((await catalog.operationInfo(submit.id)).requestSchema).toMatchObject({
            "application/json": expect.any(Object),
          });
          const archive = await catalog.exportSystems([id]);
          const document = yaml.load(await entryText(archive,
            `services/${id}/${specifications[0].id}.api.cip.yaml`));
          expect(document).toMatchObject({
            content: {
              specifications: expect.arrayContaining([
                expect.objectContaining({ name: messages[0], isRoot: false }),
                expect.objectContaining({ name: rpc[0], isRoot: true }),
              ]),
            },
          });

          const groupId = started.specificationGroupId!;
          const nextRoot = rpc[1].replace(messages[0], "order-types.proto");
          const next = await catalog.importSpecification(groupId, {
            name: "orders-next.zip", mimeType: "application/zip",
            buffer: await zipOf([
              messages,
              ["order-types.proto", `syntax = "proto3";\npackage orders;\nimport public "${messages[0]}";\n`],
              ["source.input.v3.0.0.proto", nextRoot],
            ]),
          });
          await catalog.awaitSpecificationImport(next);
          expect((await catalog.listModels(groupId)).map(({ version }) => version).sort())
            .toEqual(["2.0.0", "3.0.0"]);
        });
      }
    } finally {
      await catalog.deleteSystem(id);
    }
  });

});
