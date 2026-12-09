import {
  getApiSpecifications,
  getOperations,
  getSpecificationModel,
} from "../../src/web/response/serviceApiRead";
import { resetWorkspace, seedWorkspace, workspaceUri } from "../fake-vscode";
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
});
