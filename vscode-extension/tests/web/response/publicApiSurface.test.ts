// The extension ships as `@netcracker/qip-vscode-extension` to GitHub Packages, and another
// extension outside this repository consumes it as a library: it implements `FileApi` and installs
// it through `setFileApi`. That consumer is out of CI's reach, so a renamed export or a dropped
// `export *` line breaks it with nothing here going red. These cases pin the names it resolves.

import * as serviceApiModify from "../../../src/web/response/serviceApiModify";
import * as responseBarrel from "../../../src/web/response";
import * as publicEntry from "../../../src/web/index";

import * as responseFileBarrel from "../../../src/web/response/file";
import * as servicesBarrel from "../../../src/web/services";
import * as apiServicesBarrel from "../../../src/web/api-services";
import * as parsersBarrel from "../../../src/web/api-services/parsers";
import * as editorViewTypesBarrel from "../../../src/web/editorViewTypes";
import * as chainDiffEditorBarrel from "../../../src/web/chainDiffEditor";
import * as exportImagesHandlerBarrel from "../../../src/web/exportImagesHandler";
import * as exportImageUtilsBarrel from "../../../src/web/exportImageUtils";

import type { FileApi } from "../../../src/web/response/file/fileApi";
import { fileApi, setFileApi } from "../../../src/web/response/file/fileApiProvider";
import { SpecificationGroupService } from "../../../src/web/api-services/SpecificationGroupService";
import { getApiResponse } from "../../../src/web/response/apiRouter";
import { parse } from "yaml";
import { seedWorkspace, workspaceTree, workspaceUri } from "../../fake-vscode";
import { bindFileApi } from "../../fake-vscode/fileApi";
import { postImportVersion, resetImportWorkspace, serializedFile } from "../../helpers/importHarness";
import { seedServiceDocument } from "../../helpers/seedServiceDocument";

// The consumer implements each of these through `setFileApi`. The list is plain strings rather than
// `keyof FileApi`, so a rename shows up as a diff here instead of as a compile error.
const fileApiMethods = [
  "deleteFile",
  "findAndBuildChainsRecursively",
  "findFile",
  "findFileById",
  "findFileByNavigationPath",
  "findFiles",
  "findServiceFileInDirectory",
  "findServiceFileInProject",
  "getContextService",
  "getDirectoriesToRemove",
  "getFileCreatedWhen",
  "getFileType",
  "getLibrary",
  "getMainChain",
  "getMainService",
  "getMcpService",
  "getRootDirectory",
  "getService",
  "getServiceSpecificationFiles",
  "getSpecApiFiles",
  "getSpecificationFiles",
  "getSpecificationGroupFiles",
  "parseFile",
  "readFile",
  "readFileBytes",
  "readFileContent",
  "removeFile",
  "validateServiceResource",
  "writeFile",
  "writeMainChain",
  "writeMainService",
  "writePropertyFile",
  "writeServiceFile",
] as const;

// The modules `src/web/index.ts` re-exports with `export *`, bar `exportImageTypes`: that one
// declares types alone, so its `Object.keys` is empty and the comparison below would hold whatever
// the entry point does.
const barrels: [string, Record<string, unknown>][] = [
  ["response", responseBarrel],
  ["response/file", responseFileBarrel],
  ["services", servicesBarrel],
  ["api-services", apiServicesBarrel],
  ["api-services/parsers", parsersBarrel],
  ["editorViewTypes", editorViewTypesBarrel],
  ["chainDiffEditor", chainDiffEditorBarrel],
  ["exportImagesHandler", exportImagesHandlerBarrel],
  ["exportImageUtils", exportImageUtilsBarrel],
];

function bindReleasedFileApi(): FileApi {
  const adapter = bindFileApi();
  const legacy = Object.assign(Object.create(adapter), {
    findServiceFileInDirectory: undefined,
    findServiceFileInProject: undefined,
    getServiceSpecificationFiles: undefined,
    validateServiceResource: undefined,
    getSpecificationGroupFiles: async (service: ReturnType<typeof workspaceUri>) =>
      (await adapter.getSpecificationGroupFiles(service)).filter((name) => name.endsWith(".specification-group.cip.yaml")),
    getSpecificationFiles: async (service: ReturnType<typeof workspaceUri>) =>
      (await adapter.getSpecificationFiles(service)).filter((name) => name.endsWith(".specification.cip.yaml")),
  });
  setFileApi(legacy);
  return legacy;
}

describe("public API surface for custom actions in apps based on this extension", () => {
  it.each([
    "deleteSpecificationByUri",
    "deleteSpecificationGroupByUri",
  ] as const)("exports %s from the defining module", (name) => {
    expect(typeof serviceApiModify[name]).toBe("function");
  });

  it.each([
    "deleteSpecificationByUri",
    "deleteSpecificationGroupByUri",
  ] as const)("re-exports %s from the response barrel", (name) => {
    expect(
      typeof (responseBarrel as Record<string, unknown>)[name],
    ).toBe("function");
  });

  it.each([
    "deleteSpecificationByUri",
    "deleteSpecificationGroupByUri",
  ] as const)("re-exports %s from the public entry point", (name) => {
    expect(
      typeof (publicEntry as Record<string, unknown>)[name],
    ).toBe("function");
  });
});

describe("the FileApi contract the consumer implements", () => {
  it("exposes the required and optional file methods", () => {
    // `fileApi` is typed `FileApi` and built as an object literal, so its keys are the interface's
    // keys: a method added to or removed from `FileApi` moves this list.
    expect(Object.keys(fileApi).sort()).toEqual([...fileApiMethods]);
  });

  it.each(["cip", "qip"])("detects a mixed service through an older adapter with .%s files", async (suffix) => {
    const ids = resetImportWorkspace("c1f00005");
    try {
      const service = seedServiceDocument({ id: "orders" });
      seedWorkspace({
        "services/orders/old.specification-group.cip.yaml": "id: old\nname: Old\ncontent: { parentId: orders }",
        [`services/orders/new.api-group.${suffix}.yaml`]: "id: new\nname: New\ncontent: { parentId: orders, apis: [v1] }",
        [`services/orders/v1.api.${suffix}.yaml`]: "id: v1\nname: v1\ncontent: { version: '1.0', operations: [] }",
      });
      bindReleasedFileApi();
      const writer = new SpecificationGroupService(service);
      await writer.saveSpecificationGroupFile("orders", {
        id: "orders-next", systemId: "orders", name: "Next", specifications: [], synchronization: false,
      });
      expect(workspaceTree()["services/orders/orders-next.api-group.cip.yaml"]).toBeDefined();
    } finally {
      ids.restore();
      bindFileApi();
    }
  });

  it("finds a service directory's API group through an older adapter", async () => {
    const ids = resetImportWorkspace("c1f00000");
    const id = "c1f00000-0000-4000-8000-000000000000";
    try {
      seedServiceDocument({ id });
      const serviceDir = `services/${id}`;
      seedWorkspace({
        [`${serviceDir}/orders.api-group.cip.yaml`]:
          `id: orders\nname: Orders\ncontent: { parentId: "${id}" }\n`,
      });
      const adapter: Omit<FileApi, "findServiceFileInDirectory" | "getServiceSpecificationFiles" | "validateServiceResource"> =
        Object.assign(Object.create(bindFileApi()), {
          findServiceFileInDirectory: undefined,
    findServiceFileInProject: undefined,
          getServiceSpecificationFiles: undefined,
          getSpecificationGroupFiles: async () => [],
          getSpecificationFiles: async () => [],
          validateServiceResource: undefined,
        });
      setFileApi(adapter);
      const groups = new SpecificationGroupService(workspaceUri(serviceDir));

      await expect(groups.getSpecificationGroupById("orders", id)).resolves.toMatchObject({
        id: "orders",
        name: "Orders",
        systemId: id,
      });
    } finally {
      ids.restore();
      bindFileApi();
    }
  });

  it("saves a group to the constructor folder through an older adapter when the service file is absent", async () => {
    const ids = resetImportWorkspace("c1f00001");
    try {
      bindReleasedFileApi();
      const targetDir = "services/orders";
      const writer = new SpecificationGroupService(workspaceUri(targetDir));
      const group = await writer.createSpecificationGroup(
        { id: "orders" } as Parameters<SpecificationGroupService["createSpecificationGroup"]>[0],
        "Orders",
      );

      await writer.saveSpecificationGroupFile("orders", group);

      const savedPath = `${targetDir}/orders-Orders.api-group.cip.yaml`;
      await expect(writer.getSpecificationGroupById(group.id, "orders")).resolves.toMatchObject({ id: group.id });
      expect(parse(workspaceTree()[savedPath])).toMatchObject({
        id: "orders-Orders",
        name: "Orders",
        content: { parentId: "orders" },
      });
    } finally {
      ids.restore();
      bindFileApi();
    }
  });

  it("keeps the original group ID when writing a single filename", async () => {
    const ids = resetImportWorkspace("c1f00001");
    try {
      const groups = new SpecificationGroupService();
      const draft = { id: "orders-West/East", name: "West/East", systemId: "orders", specifications: [], synchronization: false };
      await groups.saveSpecificationGroupFile("orders", draft);
      const saved = await groups.getSpecificationGroupById(draft.id, "orders");
      expect(saved).toEqual(draft);
      expect(workspaceTree()["orders-West%2FEast.api-group.cip.yaml"]).toBeDefined();
    } finally {
      ids.restore();
    }
  });

  it("saves a group draft in the default workspace without a service file", async () => {
    const ids = resetImportWorkspace("c1f00001");
    try {
      const groups = new SpecificationGroupService();
      const draft = { id: "orders-draft", name: "Draft", systemId: "orders", specifications: [], synchronization: false };

      await groups.saveSpecificationGroupFile("orders", draft);

      await expect(groups.getSpecificationGroupById(draft.id, "orders")).resolves.toEqual(draft);
      expect(workspaceTree()["orders-draft.api-group.cip.yaml"]).toBeDefined();
    } finally {
      ids.restore();
    }
  });

  it("updates a renamed legacy group in the constructor directory through an older adapter", async () => {
    const ids = resetImportWorkspace("c1f00001");
    try {
      const legacyFile = "services/orders/checkout.specification-group.cip.yaml";
      seedWorkspace({
        [legacyFile]: "id: orders-draft\nname: Draft\ncontent: { parentId: orders }\n",
      });
      bindReleasedFileApi();
      const groups = new SpecificationGroupService(workspaceUri("services/orders"));
      const draft = { id: "orders-draft", name: "Checkout", systemId: "orders", specifications: [], synchronization: true };

      await groups.saveSpecificationGroupFile("orders", draft);

      await expect(groups.getSpecificationGroupById(draft.id, "orders")).resolves.toEqual(draft);
      expect(parse(workspaceTree()[legacyFile])).toMatchObject({
        name: "Checkout",
        content: { synchronization: true },
      });
      expect(workspaceTree()["services/orders/orders-draft.api-group.cip.yaml"]).toBeUndefined();
    } finally {
      ids.restore();
      bindFileApi();
    }
  });

  it("saves a group to the constructor folder through an older adapter even when another project has the same service id", async () => {
    const ids = resetImportWorkspace("c1f00002");
    try {
      seedWorkspace({
        "other-project/services/orders/orders.service.cip.yaml":
          "id: orders\nname: Other Orders\ncontent:\n  integrationSystemType: EXTERNAL\n",
      });
      bindReleasedFileApi();
      const targetDir = "workspace/services/orders";
      const writer = new SpecificationGroupService(workspaceUri(targetDir));
      const group = await writer.createSpecificationGroup(
        { id: "orders" } as Parameters<SpecificationGroupService["createSpecificationGroup"]>[0],
        "Orders",
      );

      await writer.saveSpecificationGroupFile("orders", group);

      const savedPath = `${targetDir}/orders-Orders.api-group.cip.yaml`;
      expect(workspaceTree()[savedPath]).toBeDefined();
      expect(workspaceTree()["other-project/services/orders/orders-Orders.api-group.cip.yaml"]).toBeUndefined();
    } finally {
      ids.restore();
      bindFileApi();
    }
  });

  it("updates the group beside the intended service during a typed import", async () => {
    const ids = resetImportWorkspace("c1f00003");
    const id = "orders";
    try {
      const otherDir = "other-project/services/orders";
      const targetDir = "target-project/services/orders";
      const serviceYaml =
        `id: ${id}\nname: Orders\ncontent:\n  integrationSystemType: EXTERNAL\n  protocol: http\n`;
      const groupYaml =
        `id: orders-Orders\nname: Orders\ncontent:\n  parentId: ${id}\n  synchronization: false\n  apis: []\n`;
      seedWorkspace({
        [`${otherDir}/orders.service.cip.yaml`]: serviceYaml,
        [`${otherDir}/orders-Orders.api-group.cip.yaml`]: groupYaml,
        [`${targetDir}/orders.service.cip.yaml`]: serviceYaml,
        [`${targetDir}/orders-Orders.api-group.cip.yaml`]: groupYaml,
      });

      const spec = serializedFile(
        "orders.yaml",
        'openapi: 3.0.3\ninfo:\n  title: Orders\n  version: "1.0.0"\npaths:\n  /orders:\n    get:\n      operationId: listOrders\n      responses:\n        "200":\n          description: OK\n',
        "application/yaml",
      );
      const result = await postImportVersion(workspaceUri(`${targetDir}/orders.service.cip.yaml`), {
        systemId: id,
        specificationGroupId: "orders-Orders",
        files: [spec],
      });

      expect(result.warningMessage).toBeUndefined();
      const targetGroup = parse(workspaceTree()[`${targetDir}/orders-Orders.api-group.cip.yaml`]);
      const otherGroup = parse(workspaceTree()[`${otherDir}/orders-Orders.api-group.cip.yaml`]);
      expect(targetGroup.content.apis).toHaveLength(1);
      expect(otherGroup.content.apis).toEqual([]);
    } finally {
      ids.restore();
      bindFileApi();
    }
  });

  it("creates an API group for a service before its file is saved", async () => {
    const service = { id: "draft" } as Parameters<SpecificationGroupService["createSpecificationGroup"]>[0];
    const groups = new SpecificationGroupService();

    await expect(groups.createSpecificationGroup(service, "Orders", "HTTP")).resolves.toMatchObject({
      id: "draft-Orders",
      systemId: "draft",
    });
    expect(service.protocol).toBe("HTTP");
    await expect(groups.getSpecificationGroupById("draft-Orders", service.id)).resolves.toBeNull();
  });

  it("writes service parameter changes through the installed adapter", async () => {
    const ids = resetImportWorkspace("c1f00000");
    const id = "c1f00000-0000-4000-8000-000000000000";
    try {
      const uri = seedServiceDocument({ id });
      const adapter = bindFileApi();
      const writer = jest.spyOn(adapter, "writeMainService");
      expect(await getApiResponse({
        type: "updateService", requestId: "save-service",
        payload: { id, service: { name: "Renamed service" } },
      }, uri)).toMatchObject({ name: "Renamed service" });
      expect(writer).toHaveBeenCalledWith(uri, expect.objectContaining({ id, name: "Renamed service" }));
    } finally {
      ids.restore();
    }
  });
});

describe("the names the consumer resolves through the public entry point", () => {
  it.each(["setFileApi"] as const)(
    "re-exports %s as a function",
    (name) => {
      expect(typeof (publicEntry as Record<string, unknown>)[name]).toBe(
        "function",
      );
    },
  );

  it("re-exports the fileApi facade as an object", () => {
    expect((publicEntry as Record<string, unknown>).fileApi).toBe(fileApi);
  });

  // Each barrel's own exports are compared against the entry point rather than listed:
  // `src/web/response/**` alone exports 153 declarations, so a list would churn on every helper.
  it.each(barrels)("re-exports every name of the %s barrel", (_name, barrel) => {
    const missing = Object.keys(barrel).filter((key) => !(key in publicEntry));
    expect(missing).toEqual([]);
  });
});
