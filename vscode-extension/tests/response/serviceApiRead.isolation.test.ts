import {
  findChainsReferencingApi,
  getApiSpecifications,
  getOperations,
  getSpecificationModel,
} from "../../src/web/response/serviceApiRead";
import { deleteSpecificationModel } from "../../src/web/response/serviceApiModify";
import { resetWorkspace, seedWorkspace, workspace, workspaceUri } from "../fake-vscode";
import { bindFileApi } from "../fake-vscode/fileApi";

const SERVICE_PATH = "services/orders/orders.service.cip.yaml";

describe("serviceApiRead per-version error isolation", () => {
  beforeEach(() => {
    resetWorkspace();
    bindFileApi();
  });

  it("keeps healthy groups and versions visible when one version has scalar labels", async () => {
    seedWorkspace({
      [SERVICE_PATH]: [
        "id: orders",
        "name: Orders",
        "content:",
        "  integrationSystemType: EXTERNAL",
        "  protocol: HTTP",
      ].join("\n"),
      "services/orders/retail.api-group.cip.yaml": [
        "id: retail",
        "name: Retail",
        "content:",
        "  parentId: orders",
        "  apis: [retail-v1, retail-v2]",
      ].join("\n"),
      "services/orders/wholesale.api-group.cip.yaml": [
        "id: wholesale",
        "name: Wholesale",
        "content:",
        "  parentId: orders",
        "  apis: [wholesale-v1]",
      ].join("\n"),
      "services/orders/retail-v1.api.cip.yaml": [
        "id: retail-v1",
        "name: 1.0.0",
        "content:",
        "  version: 1.0.0",
        "  specificationType: openapi",
        "  labels: [stable]",
        "  operations: []",
      ].join("\n"),
      "services/orders/retail-v2.api.cip.yaml": [
        "id: retail-v2",
        "name: 2.0.0",
        "content:",
        "  version: 2.0.0",
        "  specificationType: openapi",
        "  labels: draft",
        "  operations: []",
      ].join("\n"),
      "services/orders/wholesale-v1.api.cip.yaml": [
        "id: wholesale-v1",
        "name: 1.0.0",
        "content:",
        "  version: 1.0.0",
        "  specificationType: openapi",
        "  operations: []",
      ].join("\n"),
    });

    const serviceUri = workspaceUri(SERVICE_PATH);
    const consoleSpy = jest.spyOn(console, "error").mockImplementation(() => {});
    try {
      const groups = await getApiSpecifications(serviceUri, "orders");
      expect(groups.map(({ id }) => id).sort()).toEqual(["retail", "wholesale"]);
      expect(groups.find(({ id }) => id === "retail")!.specifications.map(({ id }) => id)).toEqual([
        "retail-v1",
      ]);
      expect(groups.find(({ id }) => id === "wholesale")!.specifications.map(({ id }) => id)).toEqual([
        "wholesale-v1",
      ]);

      const retailVersions = await getSpecificationModel(serviceUri, "orders", "retail");
      expect(retailVersions.map(({ id }) => id)).toEqual(["retail-v1"]);
      expect(consoleSpy).toHaveBeenCalled();
    } finally {
      consoleSpy.mockRestore();
    }
  });

  it("keeps healthy versions visible when one typed API has duplicate operation IDs, while direct open still throws", async () => {
    seedWorkspace({
      [SERVICE_PATH]: [
        "id: orders",
        "name: Orders",
        "content:",
        "  integrationSystemType: EXTERNAL",
        "  protocol: HTTP",
      ].join("\n"),
      "services/orders/retail.api-group.cip.yaml": [
        "id: retail",
        "name: Retail",
        "content:",
        "  parentId: orders",
        "  apis: [retail-v1, retail-dup]",
      ].join("\n"),
      "services/orders/retail-v1.api.cip.yaml": [
        "id: retail-v1",
        "name: 1.0.0",
        "content:",
        "  version: 1.0.0",
        "  specificationType: openapi",
        "  operations:",
        "    - id: get-order",
        "      name: getOrder",
        "      type: openapi",
        "      path: /orders",
        "      method: get",
      ].join("\n"),
      "services/orders/retail-dup.api.cip.yaml": [
        "id: retail-dup",
        "name: 2.0.0",
        "content:",
        "  version: 2.0.0",
        "  specificationType: openapi",
        "  operations:",
        "    - id: dup-op",
        "      name: first",
        "      type: openapi",
        "      path: /first",
        "      method: get",
        "    - id: dup-op",
        "      name: second",
        "      type: openapi",
        "      path: /second",
        "      method: get",
      ].join("\n"),
    });

    const serviceUri = workspaceUri(SERVICE_PATH);
    const consoleSpy = jest.spyOn(console, "error").mockImplementation(() => {});
    try {
      const groups = await getApiSpecifications(serviceUri, "orders");
      expect(groups[0].specifications.map(({ id }) => id)).toEqual(["retail-v1"]);

      const retailVersions = await getSpecificationModel(serviceUri, "orders", "retail");
      expect(retailVersions.map(({ id }) => id)).toEqual(["retail-v1"]);

      await expect(getOperations(serviceUri, "retail-dup")).rejects.toThrow(
        'Duplicate operation ID "dup-op"',
      );
    } finally {
      consoleSpy.mockRestore();
    }
  });

  it.each([
    ["typed group with scalar labels", "services/orders/draft.api-group.cip.yaml", "  labels: billing"],
    ["typed group with mapping labels", "services/orders/draft.api-group.cip.yaml", "  labels:\n    env: prod"],
    ["legacy group with scalar labels", "services/orders/draft.specification-group.cip.yaml", "  labels: billing"],
    ["legacy group with mapping labels", "services/orders/draft.specification-group.cip.yaml", "  labels:\n    env: prod"],
  ])("isolates a malformed %s so healthy groups stay visible", async (_label, badGroupPath, badLabels) => {
    seedWorkspace({
      [SERVICE_PATH]: [
        "id: orders",
        "name: Orders",
        "content:",
        "  integrationSystemType: EXTERNAL",
        "  protocol: HTTP",
      ].join("\n"),
      "services/orders/wholesale.api-group.cip.yaml": [
        "id: wholesale",
        "name: Wholesale",
        "content:",
        "  parentId: orders",
        "  apis: [wholesale-v1, wholesale-v2]",
      ].join("\n"),
      [badGroupPath]: [
        "id: draft",
        "name: Draft",
        "content:",
        "  parentId: orders",
        badLabels,
      ].join("\n"),
      "services/orders/wholesale-v1.api.cip.yaml": [
        "id: wholesale-v1",
        "name: 1.0.0",
        "content:",
        "  version: 1.0.0",
        "  specificationType: openapi",
        "  operations: []",
      ].join("\n"),
      "services/orders/wholesale-v2.api.cip.yaml": [
        "id: wholesale-v2",
        "name: 2.0.0",
        "content:",
        "  version: 2.0.0",
        "  specificationType: openapi",
        "  labels: invalid",
        "  operations: []",
      ].join("\n"),
    });

    const serviceUri = workspaceUri(SERVICE_PATH);
    const consoleSpy = jest.spyOn(console, "error").mockImplementation(() => {});
    try {
      const groups = await getApiSpecifications(serviceUri, "orders");
      expect(groups.map(({ id }) => id)).toEqual(["wholesale"]);
      expect(groups[0].specifications.map(({ id }) => id)).toEqual(["wholesale-v1"]);
      expect(consoleSpy).toHaveBeenCalled();
    } finally {
      consoleSpy.mockRestore();
    }
  });
});

describe("serviceApiRead cross-folder chain scanning", () => {
  beforeEach(() => {
    resetWorkspace();
    workspace.workspaceFolders = [
      { uri: workspaceUri("project-a") as any, name: "project-a", index: 0 },
      { uri: workspaceUri("project-b") as any, name: "project-b", index: 1 },
    ];
    bindFileApi();
  });

  it.each([
    ["YAML syntax error", "name: Draft\ncontent: [\n"],
    ["scalar elements", "id: draft\nname: Draft\ncontent:\n  elements: invalid\n"],
  ])("isolates a broken chain (%s) in a second folder during reads while keeping deletion strict", async (_label, brokenChain) => {
    const servicePath = "project-a/services/orders/orders.service.cip.yaml";
    seedWorkspace({
      [servicePath]: [
        "id: orders",
        "name: Orders",
        "content:",
        "  integrationSystemType: EXTERNAL",
        "  protocol: HTTP",
      ].join("\n"),
      "project-a/services/orders/retail.api-group.cip.yaml": [
        "id: retail",
        "name: Retail",
        "content:",
        "  parentId: orders",
        "  apis: [retail-v1]",
      ].join("\n"),
      "project-a/services/orders/retail-v1.api.cip.yaml": [
        "id: retail-v1",
        "name: 1.0.0",
        "content:",
        "  version: 1.0.0",
        "  specificationType: openapi",
        "  operations: []",
      ].join("\n"),
      "project-a/chains/healthy/healthy.chain.cip.yaml": [
        "id: chain-ok",
        "name: Healthy Chain",
        "content:",
        "  elements:",
        "    - properties:",
        "        integrationSystemId: orders",
        "        integrationSpecificationGroupId: retail",
        "        integrationSpecificationId: retail-v1",
      ].join("\n"),
      "project-b/chains/draft/draft.chain.cip.yaml": brokenChain,
    });

    const serviceUri = workspaceUri(servicePath);
    const groups = await getApiSpecifications(serviceUri, "orders");
    expect(groups.map(({ id }) => id)).toEqual(["retail"]);
    expect((groups[0].chains ?? []).map(({ id }) => id)).toEqual(["chain-ok"]);
    expect(groups[0].specifications.map(({ id }) => id)).toEqual(["retail-v1"]);
    expect((groups[0].specifications[0].chains ?? []).map(({ id }) => id)).toEqual(["chain-ok"]);

    const versions = await getSpecificationModel(serviceUri, "orders", "retail");
    expect(versions.map(({ id }) => id)).toEqual(["retail-v1"]);
    expect((versions[0].chains ?? []).map(({ id }) => id)).toEqual(["chain-ok"]);

    await expect(findChainsReferencingApi("orders", ["retail"], ["retail-v1"])).rejects.toThrow();
    await expect(deleteSpecificationModel(serviceUri, "retail-v1", true)).rejects.toThrow();
  });

  it("scans 200 second-folder chains once per list request across 40 groups and 40 versions", async () => {
    const servicePath = "project-a/services/orders/orders.service.cip.yaml";
    const files: Record<string, string> = {
      [servicePath]: [
        "id: orders",
        "name: Orders",
        "content:",
        "  integrationSystemType: EXTERNAL",
        "  protocol: HTTP",
      ].join("\n"),
    };

    for (let i = 1; i <= 40; i++) {
      const groupId = `group-${i}`;
      const versionId = `version-${i}`;
      files[`project-a/services/orders/${groupId}.api-group.cip.yaml`] = [
        `id: ${groupId}`,
        `name: Group ${i}`,
        "content:",
        "  parentId: orders",
        `  apis: [${versionId}]`,
      ].join("\n");
      files[`project-a/services/orders/${versionId}.api.cip.yaml`] = [
        `id: ${versionId}`,
        "name: 1.0.0",
        "content:",
        "  version: 1.0.0",
        "  specificationType: openapi",
        "  operations: []",
      ].join("\n");
    }

    for (let i = 1; i <= 200; i++) {
      files[`project-b/chains/c-${i}/c-${i}.chain.cip.yaml`] = [
        `id: other-${i}`,
        `name: Other ${i}`,
        "content:",
        "  elements: []",
      ].join("\n");
    }
    files["project-b/chains/ref/ref.chain.cip.yaml"] = [
      "id: cross-ref",
      "name: Cross Folder Chain",
      "content:",
      "  elements:",
      "    - properties:",
      "        integrationSystemId: orders",
      "        integrationSpecificationGroupId: group-17",
      "        integrationSpecificationId: version-17",
    ].join("\n");

    seedWorkspace(files);

    const readCounts = new Map<string, number>();
    const originalReadFile = workspace.fs.readFile.bind(workspace.fs);
    const readSpy = jest.spyOn(workspace.fs, "readFile").mockImplementation((uri) => {
      if (uri.path.includes("/project-b/")) {
        readCounts.set(uri.path, (readCounts.get(uri.path) ?? 0) + 1);
      }
      return originalReadFile(uri);
    });

    try {
      const groups = await getApiSpecifications(workspaceUri(servicePath), "orders");
      expect(groups).toHaveLength(40);
      expect(groups.reduce((sum, g) => sum + g.specifications.length, 0)).toBe(40);

      const referencedGroup = groups.find(({ id }) => id === "group-17")!;
      expect((referencedGroup.chains ?? []).map(({ id }) => id)).toEqual(["cross-ref"]);
      expect((referencedGroup.specifications[0].chains ?? []).map(({ id }) => id)).toEqual(["cross-ref"]);

      expect(readCounts.size).toBe(201);
      for (const count of readCounts.values()) {
        expect(count).toBe(1);
      }
    } finally {
      readSpy.mockRestore();
    }
  });
});
