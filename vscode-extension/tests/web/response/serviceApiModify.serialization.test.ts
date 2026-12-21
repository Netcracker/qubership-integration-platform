import { workspace } from "vscode";
import {
  deleteService,
  deleteSpecificationGroup,
  updateApiSpecificationGroup,
  updateService,
} from "../../../src/web/response/serviceApiModify";
import { resetWorkspace, seedWorkspace, workspaceTree, workspaceUri } from "../../fake-vscode";
import { bindFileApi } from "../../fake-vscode/fileApi";

const SERVICE_PATH = "services/orders/orders.service.cip.yaml";
const GROUP_PATH = "services/orders/orders.api-group.cip.yaml";
const API_PATH = "services/orders/orders-v1.api.cip.yaml";
const SOURCE_PATH = "services/orders/resources/source-1/openapi.yaml";

function seedTypedService() {
  seedWorkspace({
    [SERVICE_PATH]: [
      "id: orders",
      "name: Orders",
      "content:",
      "  integrationSystemType: EXTERNAL",
      "  protocol: HTTP",
      "  labels: []",
    ].join("\n"),
    [GROUP_PATH]: [
      "id: orders",
      "name: Orders Group",
      "content:",
      "  parentId: orders",
      "  apis: [orders-v1]",
      "  labels: []",
    ].join("\n"),
    [API_PATH]: [
      "id: orders-v1",
      "name: 1.0.0",
      "content:",
      "  version: 1.0.0",
      "  specificationType: openapi",
      "  specifications:",
      "    - name: openapi.yaml",
      "      filePath: source-1/openapi.yaml",
      "      isRoot: true",
      "  operations: []",
    ].join("\n"),
    [SOURCE_PATH]: "openapi: 3.0.3\ninfo:\n  title: Orders\n  version: 1.0.0\npaths: {}\n",
  });
}

describe("serviceApiModify serialization against deletion", () => {
  beforeEach(() => {
    resetWorkspace();
    bindFileApi();
    seedTypedService();
  });

  it("does not resurrect a deleted group when a group rename write is paused", async () => {
    const serviceUri = workspaceUri(SERVICE_PATH);
    const originalWrite = workspace.fs.writeFile.bind(workspace.fs);
    let releaseWrite!: () => void;
    const writePaused = new Promise<void>((resolve) => {
      jest.spyOn(workspace.fs, "writeFile").mockImplementation(async (uri, content) => {
        if (uri.path.endsWith(GROUP_PATH)) {
          resolve();
          await new Promise<void>((resume) => {
            releaseWrite = resume;
          });
        }
        return originalWrite(uri, content);
      });
    });

    try {
      const editPromise = updateApiSpecificationGroup(serviceUri, "orders", {
        name: "Renamed Orders Group",
      });
      await writePaused;

      const deletePromise = deleteSpecificationGroup(serviceUri, "orders", true);
      releaseWrite();

      await editPromise;
      await deletePromise;

      const tree = workspaceTree();
      expect(tree[GROUP_PATH]).toBeUndefined();
      expect(tree[API_PATH]).toBeUndefined();
      expect(tree[SOURCE_PATH]).toBeUndefined();
    } finally {
      jest.restoreAllMocks();
    }
  });

  it("rejects a group update queued after group deletion without recreating the group", async () => {
    const serviceUri = workspaceUri(SERVICE_PATH);
    const consoleSpy = jest.spyOn(console, "error").mockImplementation(() => {});
    try {
      const deletePromise = deleteSpecificationGroup(serviceUri, "orders", true);
      const editPromise = updateApiSpecificationGroup(serviceUri, "orders", {
        name: "Renamed Orders Group",
      });

      await deletePromise;
      await expect(editPromise).rejects.toThrow("API group with id orders not found");

      const tree = workspaceTree();
      expect(tree[GROUP_PATH]).toBeUndefined();
      expect(tree[API_PATH]).toBeUndefined();
      expect(tree[SOURCE_PATH]).toBeUndefined();
    } finally {
      consoleSpy.mockRestore();
    }
  });

  it("does not resurrect a deleted service when a service metadata write is paused", async () => {
    const serviceUri = workspaceUri(SERVICE_PATH);
    const originalWrite = workspace.fs.writeFile.bind(workspace.fs);
    let releaseWrite!: () => void;
    const writePaused = new Promise<void>((resolve) => {
      jest.spyOn(workspace.fs, "writeFile").mockImplementation(async (uri, content) => {
        if (uri.path.endsWith(SERVICE_PATH)) {
          resolve();
          await new Promise<void>((resume) => {
            releaseWrite = resume;
          });
        }
        return originalWrite(uri, content);
      });
    });

    try {
      const editPromise = updateService(serviceUri, "orders", { name: "Renamed Orders" });
      await writePaused;

      const deletePromise = deleteService(serviceUri);
      releaseWrite();

      await editPromise;
      await deletePromise;

      const tree = workspaceTree();
      expect(tree[SERVICE_PATH]).toBeUndefined();
      expect(tree[GROUP_PATH]).toBeUndefined();
      expect(tree[API_PATH]).toBeUndefined();
    } finally {
      jest.restoreAllMocks();
    }
  });

  it("rejects a service metadata update queued after service deletion without recreating the service", async () => {
    const serviceUri = workspaceUri(SERVICE_PATH);
    const deletePromise = deleteService(serviceUri);
    const editPromise = updateService(serviceUri, "orders", { name: "Renamed Orders" });

    await deletePromise;
    await expect(editPromise).rejects.toThrow();

    expect(workspaceTree()[SERVICE_PATH]).toBeUndefined();
  });
});
