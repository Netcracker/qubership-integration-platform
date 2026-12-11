import { IntegrationSystemType } from "../../../../src/web/api-services/servicesTypes";
import { createService } from "../../../../src/web/response/serviceApiModify";
import {
  resetWorkspace,
  seedWorkspace,
  window,
  workspace,
  workspaceTree,
  workspaceUri,
} from "../../../fake-vscode";
import { bindFileApi } from "../../../fake-vscode/fileApi";

describe("service creation in the workspace layout", () => {
  beforeEach(resetWorkspace);

  test.each([
    {
      layout: "project named orders",
      root: "orders",
      services: "orders/services",
    },
    {
      layout: "project named services",
      root: "services",
      services: "services/services",
    },
    {
      layout: "open services directory",
      root: "services",
      services: "services",
    },
  ])(
    "creates a service next to the existing one in a $layout",
    async ({ root, services }) => {
      bindFileApi();
      seedWorkspace({
        [`${services}/existing/existing.service.cip.yaml`]:
          "id: existing\nname: Existing\ncontent: {}\n",
      });

      const service = await createService({} as any, workspaceUri(root), {
        name: "New service",
        type: IntegrationSystemType.EXTERNAL,
      });

      expect(
        workspaceTree()[
          `${services}/${service.id}/${service.id}.service.cip.yaml`
        ],
      ).toContain("name: New service");
    },
  );

  test("creates a service from CIP Explorer inside a project named services", async () => {
    const api = bindFileApi();
    const project = workspaceUri("services");
    seedWorkspace({
      "services/services/existing/existing.service.cip.yaml":
        "id: existing\nname: Existing\ncontent: {}\n",
    });
    const folders = workspace.workspaceFolders!;
    workspace.workspaceFolders = [{ ...folders[0], uri: project as any }];
    window.showInputBox.mockResolvedValueOnce("New service");
    window.showQuickPick.mockResolvedValueOnce({
      label: "External",
      value: "EXTERNAL",
    });

    const service = await api.createEmptyService();

    expect(
      workspaceTree()[
        `services/services/${service?.serviceId}/${service?.fileName}`
      ],
    ).toContain("name: New service");
  });
});
