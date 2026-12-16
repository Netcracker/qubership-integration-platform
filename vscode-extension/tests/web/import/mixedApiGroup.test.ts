import * as path from "path";
import type { Uri } from "vscode";
import { parse, stringify } from "yaml";
import { getApiResponse } from "../../../src/web/response/apiRouter";
import {
  getApiSpecifications,
  getOperationInfo,
  getOperations,
} from "../../../src/web/response/serviceApiRead";
import { SpecificationGroupService } from "../../../src/web/api-services/SpecificationGroupService";
import { IntegrationSystemType } from "../../../src/web/api-services/servicesTypes";
import { fileApi, setFileApi } from "../../../src/web/response/file/fileApiProvider";
import { VSCodeFileApi } from "../../../src/web/response/file/fileApiImpl";
import { readServiceFiles } from "../../../src/web/response/file/serviceFiles";
import { deleteSpecificationGroupByUri, deleteSpecificationModel, updateService } from "../../../src/web/response/serviceApiModify";
import {
  workspace,
  setApiFormat,
  seedWorkspace,
  workspaceTree,
  workspaceUri,
} from "../../fake-vscode";
import {
  errorMessagesShown,
  expectedServiceTree,
  goldenTree,
  postImportGroup,
  resetImportWorkspace,
  serializedFile,
} from "../../helpers/importHarness";
import type { FrozenIds } from "../../helpers/freezeSourceIds";

const SERVICE_ID = "fae10000-0000-4000-8000-000000000000";
const SERVICE = `services/${SERVICE_ID}`;
const SERVICE_FILE = `${SERVICE}/${SERVICE_ID}.service.cip.yaml`;
const GROUP_FILE = `${SERVICE}/legacy-payments.specification-group.cip.yaml`;
const API_V1_FILE = `${SERVICE}/legacy-payments-v1.specification.cip.yaml`;
const SOURCE_V1_FILE = `${SERVICE}/resources/source-payments-v1/openapi.yaml`;
const CHAIN = "chains/charge/charge.chain.cip.yaml";
const API_V2_ID = `${SERVICE_ID}-Payments-1.1`;
const API_V2_FILE = `${SERVICE}/${API_V2_ID}.api.cip.yaml`;
const SOURCE_V2_FILE = `${SERVICE}/resources/source-${API_V2_ID}/openapi.yaml`;
const SCHEMA =
  "http://netcracker.com/schemas/product/cloud-integration-platform/conf-model";
const GOLDEN_DIR = path.join(
  __dirname,
  "../../../src/web/test/golden/import/mixed",
);

function source(version: string, description = "Customer record", operation = "get-customer"): string {
  return `openapi: 3.0.3
info:
  title: Payments
  version: '${version}'
paths:
  /customers:
    get:
      operationId: ${operation}
      responses:
        "200":
          description: ${description}
          content:
            application/json:
              schema:
                type: object
                properties:
                  ${version === "1.1" ? "customerCode" : "id"}: {type: string}
`;
}

function importVersion(
  version: string,
  description?: string,
  filename = "openapi.yaml",
  operation?: string,
) {
  return getApiResponse(
    {
      type: "importSpecification",
      payload: {
        systemId: SERVICE_ID,
        specificationGroupId: "payments",
        files: [serializedFile(filename, source(version, description, operation))],
      },
    } as any,
    workspaceUri(SERVICE_FILE),
    {} as any,
  );
}

describe("an API added to a legacy specification group", () => {
  let frozen: FrozenIds;

  beforeEach(() => {
    frozen = resetImportWorkspace("fae10b01");
    setApiFormat("api");
    seedWorkspace({
      [SERVICE_FILE]: `---
$schema: ${SCHEMA}/service
id: ${SERVICE_ID}
name: "Payment service"
content:
  description: 'Before editing'
  integrationSystemType: EXTERNAL
  protocol: HTTP
`,
      [GROUP_FILE]: `---
$schema: ${SCHEMA}/specification-group
id: payments
name: "Payments"
content:
  parentId: ${SERVICE_ID}
  synchronization: false
`,
      [API_V1_FILE]: `$schema: ${SCHEMA}/specification
id: payments-v1
name: 'Payments v1'
content:
  parentId: payments
  version: '1.0'
  specificationSources:
    - id: b1d10000-0000-4000-8000-000000000001
      name: openapi.yaml
      fileName: source-payments-v1/openapi.yaml
      mainSource: true
  operations:
    - id: get-customer
      name: get-customer
      method: GET
      path: /customers
      requestSchema: {}
      responseSchemas:
        '200':
          application/json:
            type: object
`,
      [SOURCE_V1_FILE]: source("1.0"),
      [CHAIN]: `id: charge-chain
name: Charge customer
content:
  elements:
    - id: call
      type: service-call
      properties:
        integrationSystemId: ${SERVICE_ID}
        integrationSpecificationGroupId: payments
        integrationSpecificationId: payments-v1
        integrationOperationId: get-customer
`,
    });
  });

  afterEach(() => frozen.restore());

  test("auto adds a legacy version without touching the group or chain", async () => {
    setApiFormat("auto");
    const before = workspaceTree();
    expect(await importVersion("1.1")).toMatchObject({ done: true });
    expect(errorMessagesShown()).toEqual([]);
    const tree = workspaceTree();
    expect(tree[GROUP_FILE]).toBe(before[GROUP_FILE]);
    expect(tree[CHAIN]).toBe(before[CHAIN]);
    expect(tree[API_V1_FILE]).toBe(before[API_V1_FILE]);
    expect(tree[SOURCE_V2_FILE]).toBe(source("1.1"));
    const version = parse(tree[`${SERVICE}/${API_V2_ID}.specification.cip.yaml`]);
    expect(version.content.parentId).toBe("payments");
    const [operation] = version.content.operations;
    expect(operation.id).not.toBe("get-customer");
    expect(JSON.stringify(operation.responseSchemas)).toContain("customerCode");
    expect(await getOperationInfo(workspaceUri(SERVICE_FILE), operation.id)).toMatchObject({
      responseSchemas: operation.responseSchemas,
    });
    expect(await importVersion("1.1")).toMatchObject({ warningMessage: expect.stringContaining("already exists") });
    expect(workspaceTree()).toEqual(tree);
  });

  test.each(["auto", "legacy"])("%s writes a legacy group beside legacy files", async (format) => {
    setApiFormat(format);
    const result = await postImportGroup(workspaceUri(SERVICE_FILE), {
      systemId: SERVICE_ID,
      name: "Refunds",
      files: [serializedFile("refunds.yaml", source("1.2"))],
    });
    expect(result.errorMessage).toBeUndefined();
    expect(errorMessagesShown()).toEqual([]);
    const id = `${SERVICE_ID}-Refunds`;
    const tree = workspaceTree();
    const group = tree[`${SERVICE}/${id}.specification-group.cip.yaml`];
    expect(group).toBeDefined();
    expect(parse(group).content).not.toHaveProperty("apis");
    const version = parse(tree[`${SERVICE}/${id}-1.2.specification.cip.yaml`]);
    expect(version).toMatchObject({
      $schema: `${SCHEMA}/specification`,
      content: {
        parentId: id,
        specificationSources: [{ mainSource: true, fileName: `source-${id}-1.2/refunds.yaml` }],
      },
    });
    expect(workspace.getConfiguration).toHaveBeenCalledWith("cipExtension", expect.objectContaining({ path: workspaceUri(SERVICE_FILE).path }));
  });

  test.each(["Refunds", "Other"])("auto ignores a neighboring API group named %s", async (name) => {
    setApiFormat("auto");
    seedWorkspace({
      [`${SERVICE}/other.service.cip.yaml`]: "id: other\nname: Other\ncontent: { integrationSystemType: EXTERNAL }",
      [`${SERVICE}/other.api-group.cip.yaml`]: `id: other-group\nname: ${name}\ncontent: { parentId: other, apis: [other-api] }`,
      [`${SERVICE}/other.api.cip.yaml`]: "id: other-api\nname: Other\ncontent: { version: '1.0', operations: [] }",
    });
    const result = await postImportGroup(workspaceUri(SERVICE_FILE), {
      systemId: SERVICE_ID,
      name: "Refunds",
      files: [serializedFile("refunds.yaml", source("1.2"))],
    });
    expect(result.errorMessage).toBeUndefined();
    expect(errorMessagesShown()).toEqual([]);
    const prefix = `${SERVICE}/${SERVICE_ID}-Refunds`;
    expect(workspaceTree()[`${prefix}.specification-group.cip.yaml`]).toBeDefined();
    expect(workspaceTree()[`${prefix}-1.2.specification.cip.yaml`]).toBeDefined();
  });

  test("auto ignores neighboring legacy groups when the target service is empty", async () => {
    setApiFormat("auto");
    const file = `${SERVICE}/empty.service.cip.yaml`;
    seedWorkspace({
      [file]: "id: empty\nname: Empty\ncontent: { integrationSystemType: EXTERNAL, protocol: HTTP }",
    });
    const result = await postImportGroup(workspaceUri(file), {
      systemId: "empty",
      name: "New",
      files: [serializedFile("new.yaml", source("1.2"))],
    });
    expect(result.errorMessage).toBeUndefined();
    expect(errorMessagesShown()).toEqual([]);
    expect(workspaceTree()[`${SERVICE}/empty-New.api-group.cip.yaml`]).toBeDefined();
  });

  test("auto follows the target group in a mixed service", async () => {
    expect(await importVersion("1.1")).toMatchObject({ done: true });
    expect(errorMessagesShown()).toEqual([]);
    setApiFormat("auto");
    const mixed = workspaceTree();
    expect(await importVersion("1.2")).toMatchObject({ done: true });
    expect(errorMessagesShown()).toEqual([]);
    const tree = workspaceTree();
    expect(tree[GROUP_FILE]).toBe(mixed[GROUP_FILE]);
    expect(tree[API_V2_FILE]).toBe(mixed[API_V2_FILE]);
    expect(tree[`${SERVICE}/${SERVICE_ID}-Payments-1.2.specification.cip.yaml`]).toBeDefined();
  });

  test("auto creates new groups as APIs in a mixed service", async () => {
    expect(await importVersion("1.1")).toMatchObject({ done: true });
    expect(errorMessagesShown()).toEqual([]);
    setApiFormat("auto");
    const result = await postImportGroup(workspaceUri(SERVICE_FILE), {
      systemId: SERVICE_ID,
      name: "Refunds",
      files: [serializedFile("refunds.yaml", source("1.0"))],
    });
    expect(result.errorMessage).toBeUndefined();
    expect(errorMessagesShown()).toEqual([]);
    const group = parse(workspaceTree()[`${SERVICE}/${SERVICE_ID}-Refunds.api-group.cip.yaml`]);
    expect(group.content.apis).toEqual([`${SERVICE_ID}-Refunds-1.0`]);
  });

  test("deletes the API group beside the selected file when another project has the same IDs", async () => {
    await importVersion("1.1");
    await workspace.fs.delete(workspaceUri(CHAIN));
    const currentGroup = `${SERVICE}/payments.api-group.cip.yaml`;
    const document = parse(workspaceTree()[GROUP_FILE]);
    document.$schema = `${SCHEMA}/api-group`;
    await workspace.fs.delete(workspaceUri(GROUP_FILE));
    seedWorkspace({ [currentGroup]: stringify(document) });
    const first = workspaceTree();
    const second = Object.fromEntries(Object.entries(first)
      .filter(([name, text]) => name.startsWith(SERVICE + "/") && text !== "<Directory>")
      .map(([name, text]) => ["copy/" + name, text]));
    seedWorkspace(second);
    const group = "copy/" + currentGroup;

    await deleteSpecificationGroupByUri(workspaceUri(group));

    const remaining = workspaceTree();
    expect(Object.fromEntries(Object.entries(remaining).filter(([name]) => name.startsWith(SERVICE + "/"))))
      .toEqual(Object.fromEntries(Object.entries(first).filter(([name]) => name.startsWith(SERVICE + "/"))));
    expect(remaining[group]).toBeUndefined();
    expect(remaining["copy/" + API_V2_FILE]).toBeUndefined();
    expect(remaining["copy/" + SOURCE_V2_FILE]).toBeUndefined();
  });

  test.each(["historical group", "typed group", "new version", "before replacement"])(
    "retries Add API Version after a provider failure at the %s",
    async (target) => {
      let group = GROUP_FILE;
      if (target === "typed group") {
        const document = parse(workspaceTree()[group]);
        document.$schema = `${SCHEMA}/api-group`;
        const typed = `${SERVICE}/payments.api-group.cip.yaml`;
        await workspace.fs.delete(workspaceUri(group));
        seedWorkspace({ [typed]: stringify(document) });
        group = typed;
      }
      const destination = workspaceUri(target === "new version" ? API_V2_FILE : group).toString();
      const before = workspaceTree();
      const rename = workspace.fs.rename.bind(workspace.fs);
      const writer = jest.spyOn(workspace.fs, "rename").mockImplementation(async (from, to, options) => {
        if (to.toString() === destination && target === "before replacement") {
          throw new Error("Cannot finish replacing the file");
        }
        await rename(from, to, options);
        if (to.toString() === destination) {
          writer.mockRestore();
          throw new Error("Cannot finish replacing the file");
        }
      });
      try {
        expect((await importVersion("1.1")).errorMessage).toContain("Cannot finish replacing the file");
        expect(workspaceTree()).toEqual(before);
      } finally {
        writer.mockRestore();
      }

      expect((await importVersion("1.1")).errorMessage).toBeUndefined();
      expect(parse(workspaceTree()[group]).content.apis).toEqual([API_V2_ID]);
      expect(workspaceTree()[API_V2_FILE]).toBeDefined();
      expect(workspaceTree()[SOURCE_V2_FILE]).toBeDefined();
    },
  );

  test.each(["legacy", "api"])("retries a failed %s group write without leaving files behind", async (format) => {
    setApiFormat(format);
    const groupId = `${SERVICE_ID}-Refunds`;
    const suffix = format === "legacy" ? "specification-group" : "api-group";
    const groupFile = `${SERVICE}/${groupId}.${suffix}.cip.yaml`;
    const addGroup = () => postImportGroup(workspaceUri(SERVICE_FILE), {
      systemId: SERVICE_ID,
      name: "Refunds",
      files: [serializedFile("refunds.yaml", source("1.2"))],
    });
    const before = workspaceTree();
    const rename = workspace.fs.rename.bind(workspace.fs);
    const fault = jest.spyOn(workspace.fs, "rename").mockImplementation(async (from, to, options) => {
      await rename(from, to, options);
      if (to.toString() === workspaceUri(groupFile).toString()) {
        fault.mockRestore();
        throw new Error("Cannot finish creating the group");
      }
    });
    try {
      expect((await addGroup()).errorMessage).toContain("Cannot finish creating the group");
      expect(workspaceTree()).toEqual(before);
    } finally {
      fault.mockRestore();
    }

    const errors = errorMessagesShown();
    expect((await addGroup()).errorMessage).toBeUndefined();
    expect(errorMessagesShown()).toEqual(errors);
    expect(parse(workspaceTree()[groupFile]).content.apis).toEqual(format === "legacy" ? undefined : [`${groupId}-1.2`]);
  });

  test.each([API_V2_FILE, SOURCE_V2_FILE])("restores a file removed before a delete failure at %s", async (file) => {
    await importVersion("1.1");
    const before = workspaceTree();
    const remove = workspace.fs.delete.bind(workspace.fs);
    const fault = jest.spyOn(workspace.fs, "delete").mockImplementation(async (uri, options) => {
      await remove(uri, options);
      if (uri.toString() === workspaceUri(file).toString()) {
        fault.mockRestore();
        throw new Error("Cannot finish removing the file");
      }
    });
    try {
      await expect(deleteSpecificationModel(workspaceUri(SERVICE_FILE), API_V2_ID, true))
        .rejects.toThrow("Cannot finish removing the file");
      expect(workspaceTree()).toEqual(before);
    } finally {
      fault.mockRestore();
    }

    await deleteSpecificationModel(workspaceUri(SERVICE_FILE), API_V2_ID, true);
    expect(workspaceTree()[API_V2_FILE]).toBeUndefined();
  });

  test.each([GROUP_FILE, `${SERVICE}/payments.api-group.qip.yaml`, `${SERVICE}/payments.api-group.cip.yaml`])(
    "keeps a single group after a failed final read of %s",
    async (group) => {
      if (group !== GROUP_FILE) {
        const current = parse(workspaceTree()[GROUP_FILE]);
        current.$schema = SCHEMA + "/api-group";
        current.content.apis = ["payments-v1"];
        await workspace.fs.delete(workspaceUri(GROUP_FILE));
        seedWorkspace({ [group]: stringify(current) });
      }
      const before = workspaceTree();
      const read = workspace.fs.readFile.bind(workspace.fs);
      let faults = 0;
      const spy = jest.spyOn(workspace.fs, "readFile").mockImplementation(async (uri) => {
        if (!faults && uri.toString() === workspaceUri(group).toString() && workspaceTree()[API_V2_FILE]) {
          faults++;
          throw new Error("Temporarily unable to read the group");
        }
        return read(uri);
      });
      try {
        const result = await importVersion("1.1");
        expect(result.errorMessage).toContain("Temporarily unable to read the group");
        expect(workspaceTree()).toEqual(before);
      } finally {
        spy.mockRestore();
      }
      expect((await importVersion("1.1")).errorMessage).toBeUndefined();
      expect((await readServiceFiles(workspaceUri(SERVICE_FILE))).groups).toHaveLength(1);
    },
  );

  test.each(["separate folders", "projects", "services", "sales/chains"])("resolves callers in their own %s", async (layout) => {
    const prefix = layout === "separate folders" ? "" : `${layout}/`;
    const original = Object.fromEntries(Object.entries(workspaceTree()).filter(([, value]) => value !== "<Directory>"));
    for (const name of Object.keys(original)) {
      await workspace.fs.delete(workspaceUri(name));
    }
    const published = Object.fromEntries(Object.entries(original).map(([name, value]) => [`${prefix}published/${name}`, value]));
    const draft = Object.fromEntries(Object.entries(original).filter(([name]) => name !== CHAIN)
      .map(([name, value]) => [`${prefix}draft/${name}`, value]));
    seedWorkspace({ ...draft, ...published });
    if (layout === "separate folders") {
      workspace.workspaceFolders = ["draft", "published"].map((name, index) => ({ name, index, uri: workspaceUri(name) }));
    }
    const draftService = workspaceUri(`${prefix}draft/${SERVICE_FILE}`);
    const publishedService = workspaceUri(`${prefix}published/${SERVICE_FILE}`);

    const [draftGroup] = await getApiSpecifications(draftService, SERVICE_ID);
    const [publishedGroup] = await getApiSpecifications(publishedService, SERVICE_ID);
    expect(draftGroup.chains).toEqual([]);
    expect(publishedGroup.chains).toEqual([expect.objectContaining({ id: "charge-chain" })]);
    await deleteSpecificationModel(draftService, "payments-v1", true);
    expect(workspaceTree()[`${prefix}draft/${API_V1_FILE}`]).toBeUndefined();
    await expect(deleteSpecificationModel(publishedService, "payments-v1", true)).rejects.toThrow("Charge customer");
    expect(workspaceTree()[`${prefix}published/${API_V1_FILE}`]).toBe(original[API_V1_FILE]);
  });

  test.each(["api-group.cip.yaml", "api-group.qip.yaml"])("restores membership when replacing %s writes and rejects", async (suffix) => {
    await importVersion("1.1");
    const groupFile = `${SERVICE}/payments.${suffix}`;
    await workspace.fs.rename(workspaceUri(GROUP_FILE), workspaceUri(groupFile));
    const before = workspaceTree();
    const rename = workspace.fs.rename.bind(workspace.fs);
    const writer = jest.spyOn(workspace.fs, "rename").mockImplementationOnce(async (from, to, options) => {
      await rename(from, to, options);
      throw new Error("Cannot finish replacing the API group");
    });

    try {
      await expect(deleteSpecificationModel(workspaceUri(SERVICE_FILE), API_V2_ID, true))
        .rejects.toThrow("Cannot finish replacing the API group");
      expect(workspaceTree()).toEqual(before);
    } finally {
      writer.mockRestore();
    }

    await deleteSpecificationModel(workspaceUri(SERVICE_FILE), API_V2_ID, true);
    expect(workspaceTree()[API_V2_FILE]).toBeUndefined();
    expect(parse(workspaceTree()[groupFile]).content.apis).toEqual([]);
  });

  test("restores membership while keeping a group edit made after the rejected write", async () => {
    await importVersion("1.1");
    const rename = workspace.fs.rename.bind(workspace.fs);
    const writer = jest.spyOn(workspace.fs, "rename").mockImplementationOnce(async (from, to, options) => {
      await rename(from, to, options);
      const current = parse(workspaceTree()[GROUP_FILE]);
      current.content.labels = ["Billing"];
      await workspace.fs.writeFile(to, new TextEncoder().encode(stringify(current)));
      throw new Error("Cannot finish replacing the API group");
    });

    try {
      await expect(deleteSpecificationModel(workspaceUri(SERVICE_FILE), API_V2_ID, true))
        .rejects.toThrow("Cannot finish replacing the API group");
      expect(parse(workspaceTree()[GROUP_FILE]).content).toMatchObject({
        labels: ["Billing"],
        apis: [API_V2_ID],
      });
    } finally {
      writer.mockRestore();
    }
  });

  test("imports a version, preserves old IDs, and refuses both versions before writing", async () => {
    const before = workspaceTree();
    expect(await importVersion("1.1")).toMatchObject({
      done: true,
      specificationGroupId: "payments",
    });
    expect(errorMessagesShown()).toEqual([]);
    const after = workspaceTree();
    for (const file of [SERVICE_FILE, API_V1_FILE, SOURCE_V1_FILE, CHAIN]) {
      expect(after[file]).toBe(before[file]);
    }
    expect(after[GROUP_FILE]).toBe(
      before[GROUP_FILE] + `  apis:\n    - ${API_V2_ID}\n`,
    );
    expect(parse(after[API_V2_FILE])).toMatchObject({
      $schema: `${SCHEMA}/api`,
      id: API_V2_ID,
      content: {
        specifications: [
          { filePath: `source-${API_V2_ID}/openapi.yaml`, isRoot: true },
        ],
      },
    });
    expect(after[SOURCE_V2_FILE]).toBe(source("1.1"));

    const [group] = await getApiSpecifications(workspaceUri(CHAIN), SERVICE_ID);
    expect(
      group.specifications.map(({ id, version }) => [id, version]),
    ).toEqual([
      ["payments-v1", "1.0"],
      [API_V2_ID, "1.1"],
    ]);
    expect(
      await getOperations(workspaceUri(CHAIN), "payments-v1"),
    ).toMatchObject([
      {
        id: "get-customer",
        name: "get-customer",
        chains: [{ id: "charge-chain" }],
      },
    ]);
    const [newOperation] = await getOperations(workspaceUri(CHAIN), API_V2_ID);
    expect(newOperation).toMatchObject({
      name: "get-customer",
      method: "GET",
      path: "/customers",
    });
    expect(newOperation.id).not.toBe("get-customer");
    expect(
      await getOperationInfo(workspaceUri(CHAIN), "get-customer"),
    ).toMatchObject({
      id: "get-customer",
      responseSchemas: { "200": { "application/json": { type: "object" } } },
    });
    for (const version of ["1.0", "1.1"]) {
      for (const description of [undefined, "Changed response"]) {
        expect(await importVersion(version, description)).toMatchObject({
          warningMessage: `Version "${version}" already exists in API group "Payments"`,
        });
        expect(workspaceTree()).toEqual(after);
      }
    }

    expect(
      await importVersion("1.0", undefined, "openapi-v9.1.0.yaml"),
    ).toMatchObject({
      warningMessage: 'Version "1.0" already exists in API group "Payments"',
    });
    expect(workspaceTree()).toEqual(after);
    const serviceTree = Object.fromEntries(
      Object.entries(after).filter(
        ([name]) => name === "services" || name.startsWith(SERVICE),
      ),
    );
    expect(serviceTree).toEqual(
      expectedServiceTree(SERVICE, goldenTree(GOLDEN_DIR)),
    );
  });

  test("preserves a version imported while saving group labels", async () => {
    let groupRead!: () => void;
    let resumeEdit!: () => void;
    const read = new Promise<void>((resolve) => { groupRead = resolve; });
    const resume = new Promise<void>((resolve) => { resumeEdit = resolve; });
    const parseFile = fileApi.parseFile.bind(fileApi);
    let pauseEdit = true;
    const parser = jest.spyOn(fileApi, "parseFile").mockImplementation(async (uri) => {
      const document = await parseFile(uri);
      if (pauseEdit && uri.path.endsWith(GROUP_FILE)) {
        pauseEdit = false;
        groupRead();
        await resume;
      }
      return document;
    });

    const edit = getApiResponse({
      type: "updateApiSpecificationGroup",
      payload: { id: "payments", group: { labels: [{ name: "Billing", technical: false }] } },
    } as any, workspaceUri(SERVICE_FILE), {} as any);
    let imported: ReturnType<typeof importVersion> | undefined;
    try {
      await read;
      imported = importVersion("1.1");
    } finally {
      resumeEdit();
      parser.mockRestore();
      await edit;
    }
    expect(await imported).toMatchObject({ done: true });
    expect(errorMessagesShown()).toEqual([]);

    expect(parse(workspaceTree()[GROUP_FILE]).content).toMatchObject({
      apis: [API_V2_ID],
      labels: ["Billing"],
    });
  });

  test.each(["rename", "protocol", "environment"] as const)("keeps the service fields when %s saves last", async (last) => {
    const previous = workspaceTree()[SERVICE_FILE];
    seedWorkspace({ [SERVICE_FILE]: previous.replace("  protocol: HTTP\n", "") });
    let ready!: () => void;
    let resume!: () => void;
    const readyToWrite = new Promise<void>((resolve) => { ready = resolve; });
    const resumeWrite = new Promise<void>((resolve) => { resume = resolve; });
    const writeMainService = fileApi.writeMainService.bind(fileApi);
    let writes = 0;
    const writer = jest.spyOn(fileApi, "writeMainService").mockImplementation(async (uri, update) => {
      if (++writes === (last === "environment" ? 2 : 1)) {
        ready();
        await resumeWrite;
      }
      await writeMainService(uri, update);
    });
    const rename = () => getApiResponse({
      type: "updateService",
      payload: { id: SERVICE_ID, service: { name: "Renamed payments" } },
    } as any, workspaceUri(SERVICE_FILE), {} as any);
    const importApi = () => getApiResponse({
      type: "importSpecificationGroup",
      payload: {
        systemId: SERVICE_ID,
        name: "Orders",
        files: [serializedFile("openapi.yaml", source("1.1") + "servers:\n  - url: https://payments.example.test\n")],
      },
    } as any, workspaceUri(SERVICE_FILE), {} as any);
    const pending = last === "rename" ? rename() : importApi();

    let second: Promise<any> | undefined;
    try {
      await readyToWrite;
      second = last === "rename" ? importApi() : rename();
    } finally {
      resume();
      writer.mockRestore();
      await pending;
      await second;
    }

    expect(errorMessagesShown()).toEqual([]);
    const service = parse(workspaceTree()[SERVICE_FILE]);
    expect(service).toMatchObject({
      name: "Renamed payments",
      content: {
        protocol: "HTTP",
        extendedProtocol: "HTTP",
        environments: [expect.objectContaining({ address: "https://payments.example.test" })],
      },
    });
    expect(service.content.activeEnvironmentId).toBe(service.content.environments[0].id);
    const group = parse(workspaceTree()[`${SERVICE}/${SERVICE_ID}-Orders.api-group.cip.yaml`]);
    expect(group.content.apis).toEqual([`${SERVICE_ID}-Orders-1.1`]);
  });

  test.each([
    { type: "createEnvironment", changes: { environment: { name: "Local" } }, names: ["Test", "Local"], active: "test" },
    { type: "updateEnvironment", changes: { environmentId: "test", environment: { name: "Staging" } }, names: ["Staging"], active: "test" },
    { type: "deleteEnvironment", changes: { environmentId: "test" }, names: [], active: "" },
  ])("preserves a concurrent rename during $type", async ({ type, changes, names, active }) => {
    seedWorkspace({
      [SERVICE_FILE]: workspaceTree()[SERVICE_FILE] +
        "  activeEnvironmentId: test\n  environments: [{ id: test, name: Test, labels: [] }]\n",
    });
    let pause!: () => void;
    let resume!: () => void;
    const paused = new Promise<void>((resolve) => { pause = resolve; });
    const resumeWrite = new Promise<void>((resolve) => { resume = resolve; });
    const write = fileApi.writeMainService.bind(fileApi);
    const writer = jest.spyOn(fileApi, "writeMainService").mockImplementationOnce(async (uri, update) => {
      pause();
      await resumeWrite;
      await write(uri, update);
    });
    const service = workspaceUri(SERVICE_FILE);
    const pending = getApiResponse({ type, requestId: "environment", payload: { serviceId: SERVICE_ID, ...changes } }, service);
    let renamed: Promise<any> | undefined;
    try {
      await paused;
      renamed = getApiResponse({
        type: "updateService",
        requestId: "rename",
        payload: { id: SERVICE_ID, service: { name: "Renamed payments" } },
      }, service);
    } finally {
      resume();
      writer.mockRestore();
      await pending;
      await renamed;
    }

    const saved = parse(workspaceTree()[SERVICE_FILE]);
    expect(saved.name).toBe("Renamed payments");
    expect(saved.content.activeEnvironmentId).toBe(active);
    expect(saved.content.environments.map(({ name }: { name: string }) => name)).toEqual(names);
  });

  test("reads groups and API versions from one service directory listing", async () => {
    await importVersion("1.1");
    seedWorkspace({
      [`${SERVICE}/other.api-group.cip.yaml`]: `$schema: ${SCHEMA}/api-group\nid: other\nname: Other\ncontent: {}\n`,
    });
    const readDirectory = jest.spyOn(workspace.fs, "readDirectory");
    try {
      const files = await readServiceFiles(workspaceUri(SERVICE_FILE));
      expect(files.groups.map(({ document }) => document.id)).toEqual(["payments", "other"]);
      expect(files.apis.map(({ document }) => document.id)).toEqual(["payments-v1", API_V2_ID]);
      expect(readDirectory).toHaveBeenCalledTimes(1);
    } finally {
      readDirectory.mockRestore();
    }
  });

  test("keeps the first source when two imports target the same version", async () => {
    const [first, second] = await Promise.all([
      importVersion("1.1", "First response"),
      importVersion("1.1", "Second response"),
    ]);

    expect(first.warningMessage).toBeUndefined();
    expect(second.warningMessage).toBe('Version "1.1" already exists in API group "Payments"');
    expect(errorMessagesShown()).toEqual([]);
    expect(workspaceTree()[SOURCE_V2_FILE]).toBe(source("1.1", "First response"));
    expect(parse(workspaceTree()[GROUP_FILE]).content.apis).toEqual([API_V2_ID]);
  });

  test("gives operations in different versions distinct IDs", async () => {
    expect(await importVersion("1.1", "First response", "openapi.yaml", "orders-get")).toMatchObject({ done: true });
    const [first] = await getOperations(workspaceUri(CHAIN), API_V2_ID);
    const original = await getOperationInfo(workspaceUri(CHAIN), first.id);
    expect(await importVersion("1.1-orders", "Second response", "openapi.yaml", "get")).toMatchObject({ done: true });
    const [second] = await getOperations(workspaceUri(CHAIN), `${API_V2_ID}-orders`);
    expect(errorMessagesShown()).toEqual([]);
    expect(second.id).not.toBe(first.id);
    expect(await getOperationInfo(workspaceUri(CHAIN), first.id)).toEqual(original);
    expect(await getOperationInfo(workspaceUri(CHAIN), second.id)).toMatchObject({
      specification: { responses: { "200": { description: "Second response" } } },
    });
  });

  test.each([
    { form: "without a trailing comma", comma: "" },
    { form: "with a trailing comma", comma: "," },
  ])("keeps a flow mapping comment on its original field $form", async ({ comma }) => {
    const header = workspaceTree()[GROUP_FILE].split("content:")[0];
    const lastField = "  synchronization: false";
    const comment = " # preserve this comment\n";
    seedWorkspace({ [GROUP_FILE]: header + `content: {\n  parentId: ${SERVICE_ID},\n` + lastField + comma + comment + "}\n" });

    expect(await importVersion("1.1")).toMatchObject({ done: true, specificationGroupId: "payments" });
    expect(errorMessagesShown()).toEqual([]);
    expect(workspaceTree()[GROUP_FILE]).toBe(
      header + `content: {\n  parentId: ${SERVICE_ID},\n` + lastField + "," + comment +
      `  apis: [ ${API_V2_ID} ]${comma}\n}\n`,
    );
  });

  test.each([
    ["version: ''", "1.2"],
    ["version: '  '", "1.2"],
    ["", "1.2"],
    ["version: 0", "0"],
  ])("rejects a duplicate when the saved field is [%s]", async (field, version) => {
    const saved = workspaceTree()[API_V1_FILE]
      .replace("Payments v1", "1.2")
      .replace("version: '1.0'", field);
    seedWorkspace({ [API_V1_FILE]: saved });
    const before = workspaceTree();
    expect((await importVersion(version)).warningMessage).toBe(
      `Version "${version}" already exists in API group "Payments"`,
    );
    expect(workspaceTree()).toEqual(before);
  });

  test.each(["new", "existing"])("reads each saved version once when importing into a group (%s)", async (kind) => {
    expect(await importVersion("1.1")).toMatchObject({ done: true });
    const read = jest.spyOn(workspace.fs, "readFile");
    try {
      const result = kind === "new"
        ? await postImportGroup(workspaceUri(SERVICE_FILE), {
            systemId: SERVICE_ID,
            name: "Orders",
            files: [serializedFile("orders.yaml", source("1.2"))],
          })
        : await importVersion("1.2");
      expect(result).toMatchObject({ done: true });
      for (const file of [API_V1_FILE, API_V2_FILE]) {
        const path = workspaceUri(file).path;
        expect(read.mock.calls.map(([uri]) => uri.path).filter((value) => value === path)).toEqual([path]);
      }
    } finally {
      read.mockRestore();
    }
  });

  test("retains the spelling of an unquoted historical API version", async () => {
    const original = workspaceTree()[API_V1_FILE];
    seedWorkspace({ [API_V1_FILE]: original.replace("version: '1.0'", "version: 1.10") });
    const before = workspaceTree();
    const [group] = await getApiSpecifications(workspaceUri(CHAIN), SERVICE_ID);
    expect(group.specifications[0].version).toBe("1.10");
    expect(await importVersion("1.10")).toMatchObject({
      warningMessage: 'Version "1.10" already exists in API group "Payments"',
    });
    expect(workspaceTree()).toEqual(before);
  });

  test("reads the numeric API version from the same file snapshot as its name", async () => {
    const original = workspaceTree()[API_V1_FILE].replace("version: '1.0'", "version: 1.10");
    const edited = original
      .replace("Payments v1", "Payments v2")
      .replace("version: 1.10", "version: 2.20");
    seedWorkspace({ [API_V1_FILE]: original });
    const apiUri = workspaceUri(API_V1_FILE).toString();
    const readFile = workspace.fs.readFile.bind(workspace.fs);
    const reader = jest.spyOn(workspace.fs, "readFile").mockImplementation(async (uri) => {
      const bytes = await readFile(uri);
      if (uri.toString() === apiUri) {
        seedWorkspace({ [API_V1_FILE]: edited });
      }
      return bytes;
    });

    try {
      const [group] = await getApiSpecifications(workspaceUri(SERVICE_FILE), SERVICE_ID);
      expect(group.specifications).toMatchObject([{ name: "Payments v1", version: "1.10" }]);
    } finally {
      reader.mockRestore();
    }
  });

  test("retains numeric API version spelling when a JSON document repeats a name key", async () => {
    const api = JSON.stringify(parse(workspaceTree()[API_V1_FILE])).replace(
      '"version":"1.0"',
      '"version":1.10',
    );
    seedWorkspace({ [API_V1_FILE]: `{"name":"Earlier name",${api.slice(1)}` });

    const [group] = await getApiSpecifications(workspaceUri(SERVICE_FILE), SERVICE_ID);
    expect(group.specifications).toMatchObject([{ name: "Payments v1", version: "1.10" }]);
  });

  test("imports groups whose names and versions generate the same filename", async () => {
    expect(await importVersion("public-1.0")).toMatchObject({
      done: true,
      specificationGroupId: "payments",
    });
    const before = workspaceTree();
    const firstId = `${SERVICE_ID}-Payments-public-1.0`;
    const firstFile = `${SERVICE}/${firstId}.api.cip.yaml`;
    const firstSource = `${SERVICE}/resources/source-${firstId}/openapi.yaml`;

    const result = await postImportGroup(workspaceUri(SERVICE_FILE), {
      name: "Payments-public",
      systemId: SERVICE_ID,
      files: [serializedFile("openapi.yaml", source("1.0", "Another response"))],
    });
    expect(result).toMatchObject({ done: true });
    expect(result.warningMessage).toBeUndefined();
    expect(errorMessagesShown()).toEqual([]);
    const after = workspaceTree();
    expect(after[firstFile]).toBe(before[firstFile]);
    expect(after[firstSource]).toBe(before[firstSource]);
    expect(after[GROUP_FILE]).toBe(before[GROUP_FILE]);

    const groups = await getApiSpecifications(workspaceUri(CHAIN), SERVICE_ID);
    const first = groups.find(({ id }) => id === "payments");
    const second = groups.find(({ id }) => id === result.specificationGroupId);
    expect(first?.specifications.map(({ version }) => version)).toEqual(["1.0", "public-1.0"]);
    expect(second?.specifications.map(({ version }) => version)).toEqual(["1.0"]);
    expect(second?.specifications[0].id).not.toBe(firstId);
  });

  test("preserves a group stored under the filename of a new group", async () => {
    expect(await importVersion("1.1")).toMatchObject({ done: true });
    expect(errorMessagesShown()).toEqual([]);
    const conflictingId = `${SERVICE_ID}-Public`;
    const conflictingPath = `${SERVICE}/${conflictingId}.api-group.cip.yaml`;
    seedWorkspace({ [conflictingPath]: workspaceTree()[GROUP_FILE] });
    await workspace.fs.delete(workspaceUri(GROUP_FILE));
    const before = workspaceTree();

    const result = await postImportGroup(workspaceUri(SERVICE_FILE), {
      name: "Public",
      systemId: SERVICE_ID,
      files: [serializedFile("openapi.yaml", source("1.0"))],
    });

    expect(result).toMatchObject({ done: true, specificationGroupId: `${conflictingId}-2` });
    expect(errorMessagesShown()).toEqual([]);
    expect(workspaceTree()[conflictingPath]).toBe(before[conflictingPath]);
    const groups = await getApiSpecifications(workspaceUri(CHAIN), SERVICE_ID);
    expect(groups.find(({ id }) => id === "payments")?.specifications.map(({ id }) => id))
      .toEqual(["payments-v1", API_V2_ID]);
    expect(groups.find(({ id }) => id === result.specificationGroupId)?.specifications.map(({ version }) => version))
      .toEqual(["1.0"]);
  });

  test.each([
    {
      form: "block sequence",
      labels: '    labels:\n      - internal # keep\n      - temporary # remove\n      - stable\n',
      expected: '    labels:\n      - internal # keep\n      - stable\n',
      retained: ["internal", "stable"],
    },
    {
      form: "single-line flow sequence",
      labels: '    labels: [ "internal",   temporary,    stable ] # keep\n',
      expected: '    labels: [ "internal",    stable ] # keep\n',
      retained: ["internal", "stable"],
    },
    {
      form: "multiline flow sequence",
      labels: '    labels: ["internal", # keep\n      temporary, # remove\n      stable, # keep\n    ]\n',
      expected: '    labels: ["internal", # keep\n      stable, # keep\n    ]\n',
      retained: ["internal", "stable"],
    },
    {
      form: "last item in a multiline flow sequence",
      labels: '    labels: ["internal", # keep\n      temporary # remove\n    ]\n',
      expected: '    labels: ["internal" # keep\n    ]\n',
      retained: ["internal"],
    },
    {
      form: "only item in an indentless block sequence",
      labels: "    labels: # keep\n    - temporary # remove\n",
      expected: "    labels: # keep\n      []\n",
      retained: [],
    },
  ])("removes service labels from $form without changing neighboring fields", async ({ labels, expected, retained }) => {
    const header = `$schema: ${SCHEMA}/service\nid: ${SERVICE_ID}\nname: Payments\ncontent:\n`;
    const protocol = "    protocol:    HTTP # keep spacing\n";
    seedWorkspace({ [SERVICE_FILE]: header + labels + protocol });

    await updateService(workspaceUri(SERVICE_FILE), SERVICE_ID, {
      labels: retained.map((name) => ({ name, technical: false })),
    });

    expect(workspaceTree()[SERVICE_FILE]).toBe(header + expected + protocol);
  });

  test.each([
    { form: "single-line flow sequence", links: `  apis: [ ${API_V2_ID} ]\n`, expected: `  apis: [ ${API_V2_ID}, ${SERVICE_ID}-Payments-1.2 ]\n` },
    { form: "block sequence", links: `  apis:\n    - ${API_V2_ID} # first API\n`, expected: `  apis:\n    - ${API_V2_ID} # first API\n    - ${SERVICE_ID}-Payments-1.2\n` },
    ...[
      { form: "multiline flow sequence without a trailing comma", comma: "" },
      { form: "multiline flow sequence with a trailing comma", comma: "," },
    ].map(({ form, comma }) => ({
      form,
      links: `  apis: [\n    '${API_V2_ID}'${comma} # first API\n  ]\n`,
      expected: `  apis: [\n    '${API_V2_ID}', # first API\n    ${SERVICE_ID}-Payments-1.2${comma}\n  ]\n`,
    })),
  ])("appends a version to $form without reformatting the group", async ({ links, expected }) => {
    expect(await importVersion("1.1")).toMatchObject({ done: true, specificationGroupId: "payments" });
    expect(errorMessagesShown()).toEqual([]);
    const group = workspaceTree()[GROUP_FILE].split("  apis:")[0] +
      '  labels: [ "internal",    shared ]\n  url:    https://example.test\n';
    seedWorkspace({ [GROUP_FILE]: group + links });

    expect(await importVersion("1.2")).toMatchObject({ done: true, specificationGroupId: "payments" });
    expect(errorMessagesShown()).toEqual([]);
    expect(workspaceTree()[GROUP_FILE]).toBe(group + expected);
  });

  test.each(["deleteSpecificationModel", "deleteSpecificationGroup"])("keeps a shared source after %s", async (type) => {
    await importVersion("1.1");
    const before = workspaceTree();
    const oldApi = parse(before[API_V1_FILE]);
    const newApi = parse(before[API_V2_FILE]);
    const filePath = "source-payments-v1/customer.yaml";
    const sharedResource = `${SERVICE}/resources/${filePath}`;
    const sharedSchema = "type: object\nproperties:\n  id: {type: string}\n";
    oldApi.content.specificationSources.push({ fileName: filePath, name: "customer.yaml", mainSource: false });
    newApi.content.specifications.push({ filePath, isRoot: false });
    const withSchema = (text: string, ref: string) => text.replace(
      /type: object\n +properties:\n +(id|customerCode): \{type: string\}/,
      `$ref: '${ref}'`,
    );
    const group = parse(before[GROUP_FILE]);
    const deleteGroup = type === "deleteSpecificationGroup";
    seedWorkspace({
      [API_V1_FILE]: stringify(oldApi),
      [API_V2_FILE]: stringify(newApi),
      [SOURCE_V1_FILE]: withSchema(before[SOURCE_V1_FILE], "./customer.yaml"),
      [SOURCE_V2_FILE]: withSchema(before[SOURCE_V2_FILE], `../${filePath}`),
      [sharedResource]: sharedSchema,
      ...(deleteGroup && {
        [GROUP_FILE]: stringify({ ...group, content: { ...group.content, apis: [] } }),
        [`${SERVICE}/current-payments.api-group.cip.yaml`]: stringify({
          ...group, id: "current-payments", name: "Current payments", $schema: `${SCHEMA}/api-group`,
        }),
      }),
    });

    await workspace.fs.delete(workspaceUri(CHAIN));
    await getApiResponse(
      { type, payload: deleteGroup ? group.id : oldApi.id, requestId: "delete-old-api" },
      workspaceUri(SERVICE_FILE),
      {} as any,
    );

    expect(workspaceTree()[API_V1_FILE]).toBeUndefined();
    expect(workspaceTree()[SOURCE_V1_FILE]).toBeUndefined();
    expect(workspaceTree()[sharedResource]).toBe(sharedSchema);
    expect(await getOperationInfo(workspaceUri(CHAIN), newApi.content.operations[0].id))
      .toMatchObject({ responseSchemas: { "200": { "application/json": { type: "object" } } } });
  });

  test("finds newer API files through an older file adapter", async () => {
    class LegacyFileApi extends VSCodeFileApi {
      override getServiceSpecificationFiles = undefined as never;
      override async parseFile(uri: Uri) {
        return await super.parseFile(uri);
      }
      override async getSpecificationGroupFiles() {
        return [path.basename(GROUP_FILE)];
      }
      override async getSpecificationFiles() {
        return [path.basename(API_V1_FILE)];
      }
    }
    setFileApi(new LegacyFileApi({} as never));
    const original = workspaceTree()[API_V1_FILE];
    seedWorkspace({ [API_V1_FILE]: original.replace("version: '1.0'", "version: 1.10") });

    const imported = await importVersion("1.1");
    expect(imported.warningMessage).toBeUndefined();
    const [group] = await getApiSpecifications(workspaceUri(SERVICE_FILE), SERVICE_ID);
    const groupService = new SpecificationGroupService(workspaceUri(SERVICE_FILE));
    await expect(groupService.getSpecificationGroupById(group.id, SERVICE_ID)).resolves.toMatchObject({
      id: group.id,
      systemId: SERVICE_ID,
    });
    expect(group.specifications.map(({ version }) => version)).toEqual(["1.10", "1.1"]);
    const [operation] = await getOperations(workspaceUri(SERVICE_FILE), API_V2_ID);
    await expect(getOperationInfo(workspaceUri(SERVICE_FILE), operation.id)).resolves.toMatchObject({
      specification: { responses: { "200": { description: "Customer record" } } },
    });
    const before = workspaceTree();
    const duplicate = await importVersion("1.1", "Other content");
    expect(duplicate.warningMessage).toContain('Version "1.1" already exists');
    expect(workspaceTree()).toEqual(before);
  });

  test("keeps the anchor when appending a version to an aliased group", async () => {
    const first = await importVersion("1.1");
    expect(first.warningMessage).toBeUndefined();
    const group = workspaceTree()[GROUP_FILE];
    const aliased = group.replace("---\n", `---\nversions: &versions [${API_V2_ID}]\n`)
      .replace(/  apis:\n    - [^\n]+/, "  apis: *versions");
    expect(parse(aliased).content.apis).toEqual([API_V2_ID]);
    seedWorkspace({ [GROUP_FILE]: aliased });

    const result = await importVersion("1.2");
    expect(result.warningMessage).toBeUndefined();
    const updated = parse(workspaceTree()[GROUP_FILE]);
    expect(updated.versions).toEqual([API_V2_ID]);
    expect(updated.content.apis).toEqual([API_V2_ID, `${SERVICE_ID}-Payments-1.2`]);
  });

  test.each([
    { format: "legacy", path: SERVICE_FILE, suffix: "specification-group" },
    { format: "auto", path: SERVICE, suffix: "specification-group" },
    { format: "api", path: SERVICE, suffix: "api-group" },
  ])("the public group save respects $format for a new group", async ({ format, path, suffix }) => {
    if (format === "legacy") {
      expect(await importVersion("1.1")).toMatchObject({ done: true });
      expect(errorMessagesShown()).toEqual([]);
    }
    setApiFormat(format);
    const groups = new SpecificationGroupService(workspaceUri(path));
    const group = await groups.getSpecificationGroupById("payments", SERVICE_ID);
    expect(group).toMatchObject({ name: "Payments", systemId: SERVICE_ID });

    const newGroup = { ...group!, id: "refunds", name: "Refunds" };
    await groups.saveSpecificationGroupFile(SERVICE_ID, newGroup);
    const saved = workspaceTree()[`${SERVICE}/refunds.${suffix}.cip.yaml`];
    expect(saved).toBeDefined();
    expect(parse(saved)).toMatchObject({ $schema: `${SCHEMA}/${suffix}`, content: { parentId: SERVICE_ID } });

    expect(await groups.getSpecificationGroupById("refunds", SERVICE_ID)).toMatchObject({
      id: "refunds", name: "Refunds", systemId: SERVICE_ID,
    });
  });

  test.each(["auto", "legacy", "api"])("public %s save refuses a filename owned by another group", async (format) => {
    setApiFormat(format);
    const suffix = format === "api" ? "api-group" : "specification-group";
    const path = `${SERVICE}/refunds.${suffix}.cip.yaml`;
    const original = stringify({ id: "another", name: "Original", content: { parentId: SERVICE_ID } });
    seedWorkspace({ [path]: original });
    const groups = new SpecificationGroupService(workspaceUri(SERVICE_FILE));
    const draft = { id: "refunds", name: "Refunds", systemId: SERVICE_ID, specifications: [], synchronization: false };
    await expect(groups.saveSpecificationGroupFile(SERVICE_ID, draft)).rejects.toThrow(/already exists/i);
    expect(workspaceTree()[path]).toBe(original);
  });

  test.each(["auto", "legacy", "api"])("public %s save restores links to existing API files", async (format) => {
    const service = workspaceUri(SERVICE_FILE);
    expect(await importVersion("1.1")).toMatchObject({ done: true });
    expect(errorMessagesShown()).toEqual([]);
    const [group] = await getApiSpecifications(service, SERVICE_ID);
    expect(group.specifications.map(({ id }) => id)).toEqual(["payments-v1", API_V2_ID]);
    await workspace.fs.delete(workspaceUri(GROUP_FILE));
    seedWorkspace({
      [`${SERVICE}/older.specification-group.cip.yaml`]: stringify({
        id: "older", name: "Older", content: { parentId: SERVICE_ID },
      }),
    });
    setApiFormat(format);
    await new SpecificationGroupService(service).saveSpecificationGroupFile(SERVICE_ID, group);
    if (format !== "api") {
      const file = workspaceTree()[`${SERVICE}/payments.specification-group.cip.yaml`];
      expect(parse(file).content.apis).toEqual([API_V2_ID]);
    }
    const restored = (await getApiSpecifications(service, SERVICE_ID)).find(({ id }) => id === group.id);
    expect(restored?.specifications.map(({ id }) => id)).toEqual(["payments-v1", API_V2_ID]);
  });

  test("restoring a legacy-only group keeps ownership on its versions", async () => {
    const service = workspaceUri(SERVICE_FILE);
    const [group] = await getApiSpecifications(service, SERVICE_ID);
    await workspace.fs.delete(workspaceUri(GROUP_FILE));
    setApiFormat("legacy");
    await new SpecificationGroupService(workspaceUri(SERVICE)).saveSpecificationGroupFile(SERVICE_ID, group);
    const saved = parse(workspaceTree()[`${SERVICE}/payments.specification-group.cip.yaml`]);
    expect(saved.content).not.toHaveProperty("apis");
    expect((await getApiSpecifications(service, SERVICE_ID))[0].specifications).toMatchObject([{ id: "payments-v1" }]);
  });

  test("the public group save updates metadata and keeps existing API memberships", async () => {
    expect(await importVersion("1.1")).toMatchObject({ done: true });
    expect(errorMessagesShown()).toEqual([]);
    setApiFormat("legacy");
    const groups = new SpecificationGroupService(workspaceUri(SERVICE));
    const group = (await groups.getSpecificationGroupById("payments", SERVICE_ID))!;

    await groups.saveSpecificationGroupFile(SERVICE_ID, {
      ...group, name: "Checkout", synchronization: true, labels: [{ name: "orders", technical: false }],
    });

    const saved = parse(workspaceTree()[GROUP_FILE]);
    expect(saved).toMatchObject({
      name: "Checkout",
      content: { synchronization: true, labels: ["orders"], apis: [API_V2_ID] },
    });

    await groups.saveSpecificationGroupFile(SERVICE_ID, { ...group, labels: [] });
    expect(parse(workspaceTree()[GROUP_FILE]).content).toMatchObject({ labels: [], apis: [API_V2_ID] });
  });

  test("adds a group label through an alias and leaves the version links intact", async () => {
    const original = workspaceTree()[GROUP_FILE] +
      '  apis: &versions [payments-v2] # keep\n  labels: *versions\n';
    seedWorkspace({ [GROUP_FILE]: original });

    await getApiResponse({
      type: "updateApiSpecificationGroup",
      requestId: "labels",
      payload: {
        id: "payments",
        group: { labels: [
          { name: "payments-v2", technical: false },
          { name: "active", technical: false },
        ] },
      },
    }, workspaceUri(SERVICE_FILE));

    const saved = workspaceTree()[GROUP_FILE];
    expect(parse(saved).content).toMatchObject({
      apis: ["payments-v2"],
      labels: ["payments-v2", "active"],
    });
    expect(saved).toContain("  apis: &versions [payments-v2] # keep\n");
  });

  test("edits a description through aliased service content", async () => {
    const original = `id: ${SERVICE_ID}
name: Payments
defaults: &defaults { description: 'Original', protocol: HTTP }
content: *defaults
`;
    seedWorkspace({ [SERVICE_FILE]: original });

    await updateService(workspaceUri(SERVICE_FILE), SERVICE_ID, { description: "New description" });

    const saved = workspaceTree()[SERVICE_FILE];
    expect(parse(saved)).toMatchObject({
      content: { description: "New description", protocol: "HTTP" },
      defaults: { description: "Original", protocol: "HTTP" },
    });
    expect(saved).toContain("defaults: &defaults { description: 'Original', protocol: HTTP }");
  });

  test.each([
    { kind: "legacy specification", file: API_V1_FILE, version: "1.0" },
    { kind: "typed API", file: API_V2_FILE, version: "1.1" },
  ])("blocks a duplicate import while the existing $kind cannot be read", async ({ file, version }) => {
    expect((await importVersion("1.1")).warningMessage).toBeUndefined();
    const before = workspaceTree();
    const read = workspace.fs.readFile.bind(workspace.fs);
    const unavailable = jest.spyOn(workspace.fs, "readFile").mockImplementation(async (uri) => {
      if (uri.path.endsWith(file)) {
        throw new Error("Cannot read file");
      }
      return read(uri);
    });

    try {
      expect((await importVersion(version)).warningMessage).toBe(
        `Cannot import this API version. Cannot read API version file "${workspaceUri(file).path}". Cannot read file`,
      );
      expect(workspaceTree()).toEqual(before);
    } finally {
      unavailable.mockRestore();
    }

    expect((await importVersion(version)).warningMessage).toBe(
      `Version "${version}" already exists in API group "Payments"`,
    );
    expect(workspaceTree()).toEqual(before);
  });

  test("distinguishes invalid YAML from filesystem read errors when blocking import", async () => {
    expect((await importVersion("1.1")).warningMessage).toBeUndefined();
    const otherGroupFile = `${SERVICE}/other.api-group.cip.yaml`;
    const originalApi = workspaceTree()[API_V2_FILE];

    // Malformed API group YAML
    seedWorkspace({ [otherGroupFile]: "id: other\ncontent: [unclosed" });
    expect((await importVersion("1.2")).warningMessage).toBe(
      `Cannot import this API version. The API group file "${workspaceUri(otherGroupFile).path}" is invalid YAML. Fix the file and retry.`,
    );

    // Permission error on API group file
    seedWorkspace({
      [otherGroupFile]: `id: other\nname: Other\ncontent:\n  parentId: ${SERVICE_ID}\n  apis: []\n`,
    });
    const read = workspace.fs.readFile.bind(workspace.fs);
    const denied = jest.spyOn(workspace.fs, "readFile").mockImplementation(async (uri) => {
      if (uri.path.endsWith(otherGroupFile)) {
        throw new Error("EACCES: permission denied");
      }
      return read(uri);
    });
    try {
      expect((await importVersion("1.2")).warningMessage).toBe(
        `Cannot import this API version. Cannot read API group file "${workspaceUri(otherGroupFile).path}". EACCES: permission denied`,
      );
    } finally {
      denied.mockRestore();
    }

    // Malformed API version YAML
    seedWorkspace({ [API_V2_FILE]: "id: payments-v2\ncontent: [unclosed" });
    expect((await importVersion("1.2")).warningMessage).toBe(
      `Cannot import this API version. The API version file "${workspaceUri(API_V2_FILE).path}" is invalid YAML. Fix the file and retry.`,
    );

    seedWorkspace({ [API_V2_FILE]: originalApi });
  });

  test.each([
    { kind: "API version", file: API_V2_FILE },
    { kind: "group document", file: GROUP_FILE },
  ])("keeps the group and its APIs when the $kind cannot be deleted", async ({ file }) => {
    expect((await importVersion("1.1")).warningMessage).toBeUndefined();
    await workspace.fs.delete(workspaceUri(CHAIN));
    const before = workspaceTree();
    const remove = fileApi.deleteFile.bind(fileApi);
    const denied = jest.spyOn(fileApi, "deleteFile").mockImplementation(async (uri) => {
      if (uri.path.endsWith(file)) {
        throw new Error("File is read-only");
      }
      await remove(uri);
    });

    try {
      await expect(getApiResponse({
        type: "deleteSpecificationGroup",
        requestId: "delete-group",
        payload: "payments",
      }, workspaceUri(SERVICE_FILE))).rejects.toThrow("File is read-only");
      expect(workspaceTree()).toEqual(before);
    } finally {
      denied.mockRestore();
    }
  });

  test("keeps the group and its APIs when an API version cannot be read", async () => {
    expect((await importVersion("1.1")).warningMessage).toBeUndefined();
    const before = workspaceTree();
    const read = workspace.fs.readFile.bind(workspace.fs);
    const denied = jest.spyOn(workspace.fs, "readFile").mockImplementation(async (uri) => {
      if (uri.path.endsWith(API_V2_FILE)) {
        throw new Error("File is unreadable");
      }
      return read(uri);
    });

    try {
      await expect(getApiResponse({
        type: "deleteSpecificationGroup",
        requestId: "delete-group",
        payload: "payments",
      }, workspaceUri(SERVICE_FILE))).rejects.toThrow(
        `Cannot read API version file ${workspaceUri(API_V2_FILE).path}`,
      );
      expect(workspaceTree()).toEqual(before);
    } finally {
      denied.mockRestore();
    }
  });

  test("preserves the service's UTF-8 byte order mark when editing a description", async () => {
    const original = workspaceTree()[SERVICE_FILE];
    seedWorkspace({ [SERVICE_FILE]: "\uFEFF" + original });

    await updateService(workspaceUri(SERVICE_FILE), SERVICE_ID, { description: "New description" });

    expect(await workspace.fs.readFile(workspaceUri(SERVICE_FILE))).toEqual(
      new TextEncoder().encode("\uFEFF" + original.replace("Before editing", "New description")),
    );
  });

  test("preserves the group's UTF-8 byte order mark when adding a version", async () => {
    const original = workspaceTree()[GROUP_FILE];
    seedWorkspace({ [GROUP_FILE]: "\uFEFF" + original });

    expect((await importVersion("1.1")).warningMessage).toBeUndefined();

    expect(await workspace.fs.readFile(workspaceUri(GROUP_FILE))).toEqual(
      new TextEncoder().encode("\uFEFF" + original + `  apis:\n    - ${API_V2_ID}\n`),
    );
  });

  test("removes new API files when saving the group fails", async () => {
    const before = workspaceTree();
    const rename = workspace.fs.rename.bind(workspace.fs);
    const fail = jest.spyOn(workspace.fs, "rename").mockImplementation(async (from, to, options) => {
      if (to.path.endsWith(GROUP_FILE)) {
        throw new Error("Group file is read-only");
      }
      return rename(from, to, options);
    });
    try {
      const result = await importVersion("1.1");
      expect(result.warningMessage).toContain("Group file is read-only");
      expect(workspaceTree()[GROUP_FILE]).toBe(before[GROUP_FILE]);
      expect(workspaceTree()[API_V2_FILE]).toBeUndefined();
      expect(workspaceTree()[SOURCE_V2_FILE]).toBeUndefined();
    } finally {
      fail.mockRestore();
    }
    expect((await importVersion("1.1")).warningMessage).toBeUndefined();
    expect(workspaceTree()[API_V2_FILE]).toBeDefined();
  });

  test.each([API_V2_FILE, SOURCE_V2_FILE])("keeps the API version when deleting %s fails", async (protectedFile) => {
    await importVersion("1.1");
    const before = workspaceTree();
    const remove = fileApi.deleteFile.bind(fileApi);
    const fail = jest.spyOn(fileApi, "deleteFile").mockImplementation(async (uri) => {
      if (uri.path.endsWith(protectedFile)) {
        throw new Error("File is read-only");
      }
      return remove(uri);
    });
    try {
      await expect(deleteSpecificationModel(workspaceUri(SERVICE_FILE), API_V2_ID, true))
        .rejects.toThrow("File is read-only");
      expect(workspaceTree()).toEqual(before);
    } finally {
      fail.mockRestore();
    }
  });

  test.each(["requestSchema", "responseSchemas"] as const)(
    "keeps an explicitly empty %s while deriving the other schema",
    async (stored) => {
      const document = parse(workspaceTree()[API_V1_FILE]);
      const operation = document.content.operations[0];
      delete operation.requestSchema;
      delete operation.responseSchemas;
      operation[stored] = {};
      const schema = source("1.0").replace(
        "      responses:",
        "      requestBody:\n        content:\n          application/json:\n            schema: {type: integer}\n      responses:",
      );
      seedWorkspace({ [API_V1_FILE]: stringify(document), [SOURCE_V1_FILE]: schema });

      const info = await getOperationInfo(workspaceUri(CHAIN), "get-customer");
      expect(info[stored]).toEqual({});
      if (stored === "requestSchema") {
        expect(info.responseSchemas).toMatchObject({ "200": { "application/json": { type: "object" } } });
      } else {
        expect(info.requestSchema).toMatchObject({ "application/json": { type: "integer" } });
      }
    },
  );

  test("keeps legacy schemas if the source is gone and reports a missing new source", async () => {
    await importVersion("1.1");
    const chain = workspaceUri(CHAIN);
    const [operation] = await getOperations(chain, API_V2_ID);
    expect((await getOperationInfo(chain, operation.id)).requestSchema).toEqual(
      {},
    );
    await workspace.fs.delete(workspaceUri(SOURCE_V1_FILE));
    await workspace.fs.delete(workspaceUri(SOURCE_V2_FILE));

    expect(await getOperationInfo(chain, "get-customer")).toMatchObject({
      requestSchema: {},
      responseSchemas: { "200": { "application/json": { type: "object" } } },
    });
    await expect(getOperationInfo(chain, operation.id)).rejects.toThrow(
      `Cannot read source "source-${API_V2_ID}/openapi.yaml" for operation ${operation.id}`,
    );
  });

  test("changes just the description in an existing service", async () => {
    const before = workspaceTree();
    await updateService(workspaceUri(SERVICE_FILE), SERVICE_ID, {
      description: "After editing",
      type: IntegrationSystemType.EXTERNAL,
      labels: [],
      activeEnvironmentId: "",
      extendedProtocol: "",
      specification: "",
    });
    expect(workspaceTree()).toEqual({
      ...before,
      [SERVICE_FILE]: before[SERVICE_FILE].replace(
        "Before editing",
        "After editing",
      ),
    });
  });

  test.each([
    { lines: "LF", newline: "\n" },
    { lines: "CRLF", newline: "\r\n" },
  ])("edits a YAML block scalar with $lines line endings and preserves nearby fields", async ({ newline }) => {
    const original = [
      "id: " + SERVICE_ID,
      "name: Payment service",
      "content:",
      "  integrationSystemType: EXTERNAL",
      "  description: | # keep this comment",
      "    First paragraph.",
      "",
      "    Second paragraph.",
      '  labels: [ "internal",    shared ]',
      "  protocol:    HTTP",
      "",
    ].join(newline);
    seedWorkspace({ [SERVICE_FILE]: original });

    await updateService(workspaceUri(SERVICE_FILE), SERVICE_ID, {
      description: "First paragraph.\n\nUpdated paragraph.\n",
    });

    expect(workspaceTree()[SERVICE_FILE]).toBe(original.replace("Second paragraph.", "Updated paragraph."));
  });

  test.each([
    { lines: "LF", newline: "\n" },
    { lines: "CRLF", newline: "\r\n" },
  ])("fills an empty YAML description with $lines line endings and preserves nearby fields", async ({ newline }) => {
    const original = [
      `id: ${SERVICE_ID}`,
      "name:   'Catalog'",
      "content:",
      "    integrationSystemType: EXTERNAL",
      "    description: # keep this comment",
      "    protocol:    HTTP",
      "",
    ].join(newline);
    seedWorkspace({ [SERVICE_FILE]: original });

    await updateService(workspaceUri(SERVICE_FILE), SERVICE_ID, { description: "New description" });

    expect(workspaceTree()[SERVICE_FILE]).toBe(
      original.replace("description: #", "description: New description #"),
    );
  });

  test("clears a YAML block description with a comment", async () => {
    const original = [
      `id: ${SERVICE_ID}`,
      "name: Payment service",
      "content:",
      "    description: | # keep this comment",
      "        Old description.",
      '    labels: [ "internal",    shared ]',
      "    protocol:    HTTP",
      "",
    ].join("\r\n");
    seedWorkspace({ [SERVICE_FILE]: original });

    const updated = await updateService(workspaceUri(SERVICE_FILE), SERVICE_ID, { description: "" });

    expect(updated.description).toBe("");
    expect(workspaceTree()[SERVICE_FILE]).toBe(
      original.replace("description: | # keep this comment\r\n        Old description.", 'description: "" # keep this comment'),
    );
  });

  test("keeps the environment description when editing its YAML anchor", async () => {
    const original = [
      `id: ${SERVICE_ID}`,
      "name:   Payment service # keep spacing",
      "content:",
      "    description: &description Original description",
      "    environments:",
      "      - id: local",
      "        name: Local",
      "        description: *description # keep this description",
      "",
    ].join("\n");
    seedWorkspace({ [SERVICE_FILE]: original });

    await updateService(workspaceUri(SERVICE_FILE), SERVICE_ID, { description: "New service description" });

    expect(workspaceTree()[SERVICE_FILE]).toBe(original
      .replace("&description Original description", "&description New service description")
      .replace("*description", "Original description"));
  });

  test.each(["Before", "'Before'"])("turns %s into a multiline description without reformatting the service", async (before) => {
    const original = [
      `id: ${SERVICE_ID}`,
      "name: Payment service",
      "content:",
      `    description: ${before}`,
      '    labels: [ "internal",    shared ]',
      "    protocol:    HTTP",
      "",
    ].join("\n");
    seedWorkspace({ [SERVICE_FILE]: original });

    const description = "Paragraph one.\n\nParagraph two.";
    const updated = await updateService(workspaceUri(SERVICE_FILE), SERVICE_ID, { description });

    expect(updated.description).toBe(description);
    expect(workspaceTree()[SERVICE_FILE]).toBe(original.replace(before, JSON.stringify(description)));
  });

  test.each([
    {
      form: "block mapping",
      fields: '  labels: [ "internal",    shared ]\n  protocol:    HTTP # keep the spacing\n',
      description: "New description\nSecond line",
      expected: '  labels: [ "internal",    shared ]\n  protocol:    HTTP # keep the spacing\n'
        + '  description: |-\n    New description\n    Second line\n',
    },
    {
      form: "flow mapping",
      fields: ' { labels: [ "internal",    shared ], protocol:    HTTP } # keep this comment\n',
      description: "New description",
      expected: ' { labels: [ "internal",    shared ], protocol:    HTTP, description: New description } # keep this comment\n',
    },
  ])("adds a description to a $form without changing surrounding YAML", async ({ fields, description, expected }) => {
    const header = `$schema: ${SCHEMA}/service\nid: ${SERVICE_ID}\nname: Payment service\ncontent:`;
    const separator = fields.startsWith("  ") ? "\n" : "";
    seedWorkspace({ [SERVICE_FILE]: header + separator + fields });

    await updateService(workspaceUri(SERVICE_FILE), SERVICE_ID, { description });

    expect(workspaceTree()[SERVICE_FILE]).toBe(header + separator + expected);
  });
});
