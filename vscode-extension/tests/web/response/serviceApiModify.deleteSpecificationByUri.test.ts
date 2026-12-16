import { fileApi } from "../../../src/web/response/file/fileApiProvider";
import { parse, stringify } from "yaml";
import { deleteSpecificationByUri } from "../../../src/web/response/serviceApiModify";
import { FileCacheService } from "../../../src/web/services/FileCacheService";
import { resetWorkspace, seedWorkspace, window, workspace, workspaceTree, workspaceUri } from "../../fake-vscode";
import { bindFileApi } from "../../fake-vscode/fileApi";

const typedSchema = "http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/api";
const servicePath = "services/payments";
const service = `${servicePath}/payments.service.cip.yaml`;
const legacyVersion = `${servicePath}/payments-v1.specification.cip.yaml`;
const source = `${servicePath}/resources/source-payments/openapi.yaml`;

function document(id: string, content: Record<string, unknown>, schema?: string) {
  return stringify({ id, name: id, content, ...(schema && { $schema: schema }) });
}

describe("deleteSpecificationByUri", () => {
  beforeEach(() => {
    resetWorkspace();
    bindFileApi();
    FileCacheService.getInstance().clearAll();
  });

  afterEach(() => jest.restoreAllMocks());

  test.each([
    ["cip.yaml", "typed first"], ["cip.yaml", "legacy first"], ["cip.yaml", "single root"],
    ["qip.yaml", "typed first"], ["qip.yaml", "legacy first"], ["qip.yaml", "single root"],
  ])("deletes the historical copy beside its %s group with %s", async (suffix, layout) => {
    const group = `${servicePath}/payments.api-group.${suffix}`;
    const typedVersion = `${servicePath}/payments-v1.api.cip.yaml`;
    const typed = {
      [`typed/${service}`]: document("payments", { protocol: "HTTP" }),
      [`typed/${group}`]: document("group", { parentId: "payments", apis: ["payments-v1"] }),
      [`typed/${typedVersion}`]: document("payments-v1", {
        specificationType: "openapi",
        specifications: [{ filePath: "source-payments/openapi.yaml", isRoot: true }],
      }, typedSchema),
      [`typed/${source}`]: "openapi: 3.0.3\n",
    };
    seedWorkspace({
      ...typed,
      [`legacy/${service}`]: document("payments", { protocol: "HTTP" }),
      [`legacy/${servicePath}/payments.specification-group.cip.yaml`]: document("group", { parentId: "payments" }),
      [`legacy/${legacyVersion}`]: document("payments-v1", {
        parentId: "group",
        specificationSources: [{ fileName: "source-payments/openapi.yaml" }],
      }),
      [`legacy/${source}`]: "swagger: '2.0'\n",
    });
    if (layout !== "single root") {
      const folders = layout === "legacy first" ? ["legacy", "typed"] : ["typed", "legacy"];
      workspace.workspaceFolders = folders.map((name, index) => ({ name, index, uri: workspaceUri(name) }));
    }

    const typedBefore = Object.fromEntries(Object.entries(workspaceTree()).filter(([name]) => name.startsWith("typed/")));
    const parseFile = jest.spyOn(fileApi, "parseFile");
    await deleteSpecificationByUri(workspaceUri(`legacy/${legacyVersion}`));

    expect(parseFile.mock.calls.filter(([uri]) => uri.path.endsWith(legacyVersion))).toHaveLength(1);
    const tree = workspaceTree();
    expect(tree[`legacy/${legacyVersion}`]).toBeUndefined();
    expect(tree[`legacy/${source}`]).toBeUndefined();
    expect(parse(tree[`legacy/${servicePath}/payments.specification-group.cip.yaml`])).toMatchObject({ id: "group" });
    expect(Object.fromEntries(Object.entries(tree).filter(([name]) => name.startsWith("typed/")))).toEqual(typedBefore);
    expect(window.showInformationMessage).not.toHaveBeenCalled();
    expect(window.showErrorMessage).not.toHaveBeenCalled();
  });

  test.each([
    ["no parent group", document("payments-v1", {})],
    ["missing parent group", document("payments-v1", { parentId: "missing" })],
    ["unreadable YAML", "["],
    ["unnamed historical document", stringify({ content: { specificationSources: [{ fileName: "source-payments/openapi.yaml" }] } })],
  ])("deletes the selected legacy document with %s", async (_case, contents) => {
    seedWorkspace({ [legacyVersion]: contents, [source]: "openapi: 3.0.3\n" });
    await deleteSpecificationByUri(workspaceUri(legacyVersion));
    expect(workspaceTree()[legacyVersion]).toBeUndefined();
    if (_case === "unnamed historical document") {
      expect(workspaceTree()[source]).toBeUndefined();
    }
  });

  test("returns the provider failure without retrying the delete", async () => {
    seedWorkspace({ [legacyVersion]: document("payments-v1", {}) });
    const remove = jest.spyOn(workspace.fs, "delete").mockRejectedValueOnce(new Error("Cannot delete the version"));

    await expect(deleteSpecificationByUri(workspaceUri(legacyVersion))).rejects.toThrow("Cannot delete the version");

    expect(remove).toHaveBeenCalledTimes(1);
    expect(workspaceTree()[legacyVersion]).toBeDefined();
  });
});
