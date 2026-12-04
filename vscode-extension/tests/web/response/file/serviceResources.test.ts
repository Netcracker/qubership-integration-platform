import {
  resetWorkspace,
  seedWorkspace,
  workspaceUri,
} from "../../../fake-vscode";
import { bindFileApi } from "../../../fake-vscode/fileApi";

const SERVICE = "services/payments/payments.service.cip.yaml";
const RESOURCE = "services/payments/resources/schemas/order.yaml";

describe("service resource validation", () => {
  beforeEach(() => {
    resetWorkspace();
    seedWorkspace({
      [SERVICE]: "id: payments\n",
      [RESOURCE]: "type: object\n",
    });
  });

  test("accepts a source file in a nested resource directory", async () => {
    const api = bindFileApi();

    await expect(
      api.validateServiceResource(
        workspaceUri(SERVICE),
        workspaceUri(RESOURCE),
        "file",
      ),
    ).resolves.toBeUndefined();
  });

  test("rejects a directory when the service expects a source file", async () => {
    const api = bindFileApi();
    const directory = workspaceUri("services/payments/resources/schemas");

    await expect(
      api.validateServiceResource(workspaceUri(SERVICE), directory, "file"),
    ).rejects.toThrow("unexpected file type");
  });
});
