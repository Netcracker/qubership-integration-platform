import { getApiResponse } from "../../../src/web/response/apiRouter";
import { getApiSpecifications, getSpecificationModel } from "../../../src/web/response/serviceApiRead";
import { FileCacheService } from "../../../src/web/services/FileCacheService";
import {
  resetWorkspace,
  seedWorkspace,
  workspace,
  workspaceUri,
} from "../../fake-vscode";
import { bindFileApi } from "../../fake-vscode/fileApi";

const SERVICE = "services/svc/svc.service.cip.yaml";
const CHAIN = "chains/caller/caller.chain.cip.yaml";

describe("operation lookup", () => {
  beforeEach(() => {
    resetWorkspace();
    FileCacheService.getInstance().clearAll();
    bindFileApi();
    seedWorkspace({
      [SERVICE]: "id: svc\nname: Service\ncontent: {}\n",
      [CHAIN]: "id: caller\nname: Caller\ncontent: {}\n",
    });
  });

  test.each(["projects", "separate roots", "second root only"])("reads the selected project's API and source in %s", async (layout) => {
    const caller = workspaceUri(`live/${CHAIN}`);
    for (const project of ["copy", "live"]) {
      if (project === "copy" && layout === "second root only") {
        seedWorkspace({ copy: {} });
        continue;
      }
      seedWorkspace({
        [`${project}/${SERVICE}`]: "id: svc\nname: Service\ncontent: {}",
        [`${project}/${CHAIN}`]: "id: caller\nname: Caller\ncontent: {}",
        [`${project}/services/svc/orders.specification.cip.yaml`]: `id: orders
content:
  specificationSources: [{fileName: schema.graphql, mainSource: true}]
  operations: [{id: pay, path: /${project}, method: GET, specification: {operationId: ${project}}}]`,
        [`${project}/services/svc/resources/schema.graphql`]: `type Query { ${project}: String }`,
      });
    }
    if (layout !== "projects") {
      workspace.workspaceFolders = ["copy", "live"].map((name, index) => ({ index, name, uri: workspaceUri(name) }));
    }
    await expect(getApiResponse({ type: "getOperations", requestId: "list", payload: "orders" }, caller))
      .resolves.toMatchObject([{ path: "/live" }]);
    await expect(getApiResponse({ type: "getOperationInfo", requestId: "read", payload: "pay" }, caller))
      .resolves.toMatchObject({ specification: { operationId: "live" } });
    await expect(getApiResponse({ type: "getSpecificationModelSource", requestId: "source", payload: "orders" }, caller))
      .resolves.toBe("type Query { live: String }");
  });

  test.each(["missing", "malformed"])("does not replace a %s local version with a copy", async (failure) => {
    seedWorkspace({
      [`copy/${SERVICE}`]: "id: svc\nname: Copy\ncontent: {}",
      "copy/services/svc/payments.specification.cip.yaml": "id: payments\ncontent: { operations: [{id: pay, path: /copy}] }",
      ...(failure === "malformed" ? { "services/svc/payments.specification.cip.yaml": "id: [" } : {}),
    });
    const current = workspaceUri(SERVICE);
    await expect(getApiResponse({ type: "getOperationInfo", requestId: "read", payload: "pay" }, current))
      .rejects.toThrow();
    const operations = getApiResponse({ type: "getOperations", requestId: "list", payload: "payments" }, current);
    if (failure === "missing") {
      await expect(operations).resolves.toEqual([]);
    } else {
      await expect(operations).rejects.toThrow("payments.specification.cip.yaml");
    }
  });

  test("reads only API versions up to the matching operation", async () => {
    const invalid = "services/svc/draft.specification.cip.yaml";
    const match = "services/svc/payments.specification.cip.yaml";
    seedWorkspace({
      "services/svc/payments.specification-group.cip.yaml": "id: group\ncontent: {}\n",
      [invalid]: "id: [",
      [match]: "id: payments\ncontent:\n  operations: [{id: pay, name: Pay}]\n",
      "services/svc/refunds.api.cip.yaml": "id: refunds\ncontent: {}\n",
    });
    const reads = jest.spyOn(workspace.fs, "readFile");
    const diagnostics = jest.spyOn(console, "error").mockImplementation(() => {});

    try {
      await expect(
        getApiResponse(
          { type: "getOperationInfo", requestId: "lookup", payload: "pay" },
          workspaceUri(SERVICE),
        ),
      ).resolves.toMatchObject({ id: "pay" });
      expect(reads.mock.calls.map(([uri]) => uri.toString())).toEqual(
        [invalid, match].map((path) => workspaceUri(path).toString()),
      );
    } finally {
      reads.mockRestore();
      diagnostics.mockRestore();
    }
  });

  test("prefers the current service when another service has the same operation ID", async () => {
    const currentService = "services/current/current.service.cip.yaml";
    seedWorkspace({
      "services/svc/payments.specification.cip.yaml": `id: outside
content:
  operations:
    - { id: pay, specification: { operationId: outside } }
`,
      [currentService]: "id: current\nname: Current service\ncontent: {}\n",
      "services/current/payments.specification.cip.yaml": `id: current
content:
  operations:
    - { id: pay-preview, specification: { operationId: preview } }
    - { id: pay, specification: { operationId: current } }
`,
    });

    await expect(
      getApiResponse(
        { type: "getOperationInfo", requestId: "lookup", payload: "pay" },
        workspaceUri(currentService),
      ),
    ).resolves.toMatchObject({ id: "pay", specification: { operationId: "current" } });
  });

  test.each(["api", "specification"])(
    "finds operations when another %s contains invalid YAML",
    async (kind) => {
      seedWorkspace({
        [`services/svc/draft.${kind}.cip.yaml`]: "id: [",
        [`services/svc/payments.${kind}.cip.yaml`]:
          "id: payments\ncontent:\n  operations: [{id: pay, name: Pay}]\n",
      });
      const diagnostics = jest
        .spyOn(console, "error")
        .mockImplementation(() => {});

      try {
        await expect(
          getApiResponse(
            { type: "getOperations", requestId: "list", payload: "payments" },
            workspaceUri(CHAIN),
          ),
        ).resolves.toMatchObject([{ id: "pay", name: "Pay" }]);
      } finally {
        diagnostics.mockRestore();
      }
    },
  );

  test("opens legacy GraphQL versions with duplicate IDs and keeps the first shared match", async () => {
    seedWorkspace({
      "services/svc/status.specification.cip.yaml": `id: status
content:
  operations:
    - { id: status-shared, name: status, method: QUERY, specification: { operation: queryStatus } }
    - { id: status-shared, name: status, method: MUTATION, specification: { operation: mutateStatus } }
    - { id: status-available, name: available, method: QUERY, specification: { operation: available } }
`,
    });

    await expect(getApiResponse(
      { type: "getOperations", requestId: "list", payload: "status" }, workspaceUri(SERVICE),
    )).resolves.toMatchObject([{ id: "status-shared" }, { id: "status-shared" }, { id: "status-available" }]);
    await expect(getApiResponse(
      { type: "getOperationInfo", requestId: "read", payload: "status-shared" }, workspaceUri(SERVICE),
    )).resolves.toMatchObject({ specification: { operation: "queryStatus" } });
  });

  test.each(["pay", "payment-service-pay"])("opens a sibling legacy operation using %s", async (id) => {
    seedWorkspace({
      "chains/caller/payments.specification.cip.yaml": `id: payment-api
content:
  operations:
    - { id: pay, method: GET, specification: { operationId: pay } }
`,
    });
    await expect(getApiResponse(
      { type: "getOperationInfo", requestId: "read", payload: id }, workspaceUri(CHAIN),
    )).resolves.toMatchObject({ id: "pay", specification: { operationId: "pay" } });
  });

  test("stops a model lookup after the first matching version and skips groups", async () => {
    const version = "services/svc/1-current.api.cip.yaml";
    seedWorkspace({
      [version]: "id: payments\ncontent: { operations: [{id: pay, name: Pay}] }\n",
      "services/svc/2-refunds.api.cip.yaml": "id: refunds\ncontent: {}\n",
      "services/svc/payments.api-group.cip.yaml": "id: group\ncontent: { apis: [payments] }\n",
    });
    const reads = jest.spyOn(workspace.fs, "readFile");
    try {
      await expect(getApiResponse(
        { type: "getOperations", requestId: "list", payload: "payments" }, workspaceUri(SERVICE),
      )).resolves.toMatchObject([{ id: "pay" }]);
      const apiReads = reads.mock.calls.map(([uri]) => uri.path)
        .filter((name) => name.endsWith(".api.cip.yaml") || name.endsWith(".api-group.cip.yaml"));
      expect(apiReads).toEqual([workspaceUri(version).path]);
    } finally {
      reads.mockRestore();
    }
  });

  test.each([
    {
      methods: "GET and GET",
      method: "GET",
      action: "getOperations",
      payload: "payments",
      file: CHAIN,
    },
    {
      methods: "GET and POST",
      method: "POST",
      action: "getOperations",
      payload: "payments",
      file: CHAIN,
    },
    {
      methods: "GET and GET",
      method: "GET",
      action: "getOperationInfo",
      payload: "pay",
      file: SERVICE,
    },
    {
      methods: "GET and POST",
      method: "POST",
      action: "getOperationInfo",
      payload: "pay",
      file: SERVICE,
    },
  ])(
    "$action rejects a reused operation ID for $methods",
    async ({ method, action, payload, file }) => {
      seedWorkspace({
        "services/svc/payments.api.cip.yaml": `id: payments
content:
  operations:
    - { id: pay, name: Retrieve payment, method: GET }
    - { id: pay, name: Submit payment, method: ${method} }
`,
      });

      await expect(
        getApiResponse(
          { type: action, requestId: "lookup", payload },
          workspaceUri(file),
        ),
      ).rejects.toThrow('Duplicate operation ID "pay" in API "payments"');
    },
  );

  test("resolves historical service and API prefixes against their owning service regardless of directory order", async () => {
    seedWorkspace({
      "services/a-svc/a-svc.service.cip.yaml": "id: svc-a\nname: Service A\ncontent: {}\n",
      "services/a-svc/a-v1.specification.cip.yaml": `id: svc-a-v1
content:
  operations:
    - id: getOrder
      requestSchema: { type: integer }
`,
      "services/b-svc/b-svc.service.cip.yaml": "id: svc-b\nname: Service B\ncontent: {}\n",
      "services/b-svc/b-v1.specification.cip.yaml": `id: svc-b-partner-v1
content:
  operations:
    - id: getOrder
      requestSchema: { type: string }
`,
    });

    await expect(
      getApiResponse(
        { type: "getOperationInfo", requestId: "by-service", payload: "svc-b-getOrder" },
        workspaceUri(CHAIN),
      ),
    ).resolves.toMatchObject({ id: "getOrder", requestSchema: { type: "string" } });

    await expect(
      getApiResponse(
        { type: "getOperationInfo", requestId: "by-api", payload: "svc-b-partner-v1-getOrder" },
        workspaceUri(CHAIN),
      ),
    ).resolves.toMatchObject({ id: "getOrder", requestSchema: { type: "string" } });

    await expect(
      getApiResponse(
        { type: "getOperationInfo", requestId: "by-service-a", payload: "svc-a-getOrder" },
        workspaceUri(CHAIN),
      ),
    ).resolves.toMatchObject({ id: "getOrder", requestSchema: { type: "integer" } });
  });

  test("lists healthy groups and versions when stat fails with NoPermissions on one version", async () => {
    seedWorkspace({
      "services/svc/g1.api-group.cip.yaml": "id: g1\nname: Group 1\ncontent: { parentId: svc, apis: [v1] }\n",
      "services/svc/v1.api.cip.yaml": "id: v1\nname: V1\ncontent: { operations: [] }\n",
      "services/svc/g2.api-group.cip.yaml": "id: g2\nname: Group 2\ncontent: { parentId: svc, apis: [v2, v3] }\n",
      "services/svc/v2.api.cip.yaml": "id: v2\nname: V2\ncontent: { operations: [] }\n",
      "services/svc/v3.api.cip.yaml": "id: v3\nname: V3\ncontent: { operations: [] }\n",
    });
    const blockedUri = workspaceUri("services/svc/v2.api.cip.yaml");
    const originalStat = workspace.fs.stat.bind(workspace.fs);
    const statSpy = jest.spyOn(workspace.fs, "stat").mockImplementation((uri) => {
      if (uri.path === blockedUri.path) {
        return Promise.reject(Object.assign(new Error("No permissions"), { code: "NoPermissions" }));
      }
      return originalStat(uri);
    });
    try {
      const groups = await getApiSpecifications(workspaceUri(SERVICE), "svc");
      expect(groups.map((g) => g.id).sort()).toEqual(["g1", "g2"]);
      const g2Specs = await getSpecificationModel(workspaceUri(SERVICE), "svc", "g2");
      expect(g2Specs.map((s) => s.id).sort()).toEqual(["v2", "v3"]);
      expect(g2Specs.find((s) => s.id === "v2")?.createdWhen).toBeUndefined();
      expect(g2Specs.find((s) => s.id === "v3")?.createdWhen).toBeDefined();
    } finally {
      statSpy.mockRestore();
    }
  });

  test.each([
    ["root-level sibling", "unavailable", "unavailable/readme.md"],
    ["nested sibling", "other/unavailable", "other/unavailable/readme.md"],
  ])(
    "returns a readable operation when an unrelated %s directory fails with NoPermissions",
    async (_label, blockedDir, blockedFile) => {
      seedWorkspace({
        "services/orders/orders.service.cip.yaml": "id: orders-svc\nname: Orders\ncontent: {}\n",
        "services/orders/orders.specification.cip.yaml": `id: orders-v1
content:
  operations:
    - { id: read-order, method: GET, specification: { summary: Read an order } }
`,
        [blockedFile]: "Unrelated files",
      });
      const blockedUri = workspaceUri(blockedDir);
      const originalReadDirectory = workspace.fs.readDirectory.bind(workspace.fs);
      const readDirSpy = jest.spyOn(workspace.fs, "readDirectory").mockImplementation((uri) => {
        if (uri.path === blockedUri.path) {
          return Promise.reject(Object.assign(new Error(`Unable to read ${uri.path}`), { code: "NoPermissions" }));
        }
        return originalReadDirectory(uri);
      });
      const warnSpy = jest.spyOn(console, "warn").mockImplementation(() => {});
      try {
        await expect(
          getApiResponse(
            { type: "getOperationInfo", requestId: "lookup", payload: "orders-svc-read-order" },
            workspaceUri(CHAIN),
          ),
        ).resolves.toMatchObject({ specification: { summary: "Read an order" } });
      } finally {
        readDirSpy.mockRestore();
        warnSpy.mockRestore();
      }
    },
  );

  test.each([
    ["FileNotFound", "FileNotFound"],
    ["Unavailable", "Unavailable"],
  ])(
    "opens a historical UUID-prefixed operation when an unrelated sibling service fails with %s after discovery (F345)",
    async (_label, errorCode) => {
      const targetServiceId = "11111111-1111-4111-8111-111111111111";
      seedWorkspace({
        "services/a-target/target.service.cip.yaml": `id: ${targetServiceId}\nname: Target\ncontent: {}\n`,
        "services/a-target/target.specification.cip.yaml": `id: target-v1
content:
  operations:
    - id: read-order
      method: GET
      specification: { summary: Historical order }
`,
        "services/z-sibling/sibling.service.cip.yaml": "id: sibling-svc\nname: Sibling\ncontent: {}\n",
      });

      const siblingDir = workspaceUri("services/z-sibling");
      const originalReadDirectory = workspace.fs.readDirectory.bind(workspace.fs);
      let siblingReads = 0;
      const readDirSpy = jest.spyOn(workspace.fs, "readDirectory").mockImplementation((uri) => {
        if (uri.path === siblingDir.path) {
          siblingReads++;
          // First read happens during findFiles; second happens during findOperation.
          if (siblingReads >= 2) {
            return Promise.reject(
              Object.assign(new Error(`Cannot read ${uri.path}`), { code: errorCode }),
            );
          }
        }
        return originalReadDirectory(uri);
      });
      const warnSpy = jest.spyOn(console, "warn").mockImplementation(() => {});
      try {
        await expect(
          getApiResponse(
            {
              type: "getOperationInfo",
              requestId: "lookup-historical",
              payload: `${targetServiceId}-read-order`,
            },
            workspaceUri(CHAIN),
          ),
        ).resolves.toMatchObject({
          id: "read-order",
          specification: { summary: "Historical order" },
        });
      } finally {
        readDirSpy.mockRestore();
        warnSpy.mockRestore();
      }
    },
  );
});
