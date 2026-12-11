import { parseDocument, isScalar } from "yaml";
import { writeYamlChanges } from "../../../../src/web/response/file/writeYamlChanges";
import { resetWorkspace, seedWorkspace, workspaceTree, workspaceUri } from "../../../fake-vscode";
import { bindFileApi } from "../../../fake-vscode/fileApi";

describe("writeYamlChanges numeric version spelling preservation", () => {
  beforeEach(() => {
    resetWorkspace();
    bindFileApi();
  });

  it("preserves unquoted numeric content.version 01.10 when removing a label from an aliased sequence", async () => {
    const path = "services/billing/billing-v1.api.cip.yaml";
    seedWorkspace({
      [path]: [
        "id: billing-v1",
        "name: &billing Billing",
        "content:",
        "  version: 01.10",
        "  labels: [*billing, archived]",
        "",
      ].join("\n"),
    });

    await writeYamlChanges(workspaceUri(path), (doc) => {
      doc.content.labels = ["Billing"];
    });

    const saved = workspaceTree()[path];
    const parsed = parseDocument(saved);
    const versionNode = parsed.getIn(["content", "version"], true);
    expect(isScalar(versionNode) && versionNode.source).toBe("01.10");
    expect(parsed.toJS().content.labels).toEqual(["Billing"]);
  });

  it("preserves unquoted numeric content.version 01.10 when replacing labels with a shorter non-subsequence list", async () => {
    const path = "services/billing/billing-v1.api.cip.yaml";
    seedWorkspace({
      [path]: [
        "id: billing-v1",
        "name: Billing",
        "content:",
        "  version: 01.10",
        "  labels: [first, second]",
        "",
      ].join("\n"),
    });

    await writeYamlChanges(workspaceUri(path), (doc) => {
      doc.content.labels = ["replaced"];
    });

    const saved = workspaceTree()[path];
    const parsed = parseDocument(saved);
    const versionNode = parsed.getIn(["content", "version"], true);
    expect(isScalar(versionNode) && versionNode.source).toBe("01.10");
    expect(parsed.toJS().content.labels).toEqual(["replaced"]);
  });

  it("preserves quoted version 01.10 as a control", async () => {
    const path = "services/billing/billing-v1.api.cip.yaml";
    seedWorkspace({
      [path]: [
        "id: billing-v1",
        "name: &billing Billing",
        "content:",
        '  version: "01.10"',
        "  labels: [*billing, archived]",
        "",
      ].join("\n"),
    });

    await writeYamlChanges(workspaceUri(path), (doc) => {
      doc.content.labels = ["Billing"];
    });

    const saved = workspaceTree()[path];
    expect(parseDocument(saved).toJS().content.version).toBe("01.10");
  });
});
