import { getApiResponse } from "../../../src/web/response/apiRouter";
import { FileCacheService } from "../../../src/web/services/FileCacheService";
import { resetWorkspace, seedWorkspace, workspaceUri } from "../../fake-vscode";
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
});
