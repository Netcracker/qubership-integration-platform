import {
  languages,
  seedWorkspace,
  workspace,
  workspaceUri,
  workspaceTree,
  resetWorkspace,
} from "../../fake-vscode";
import { bindFileApi } from "../../fake-vscode/fileApi";
import { ApiOwnershipDiagnostics } from "../../../src/web/response/file/apiOwnershipDiagnostics";
import { fileApi } from "../../../src/web/response/file/fileApiProvider";

const FIRST_GROUP = "services/svc/first.specification-group.cip.yaml";
const SECOND_GROUP = "services/svc/second.api-group.cip.yaml";
const API = "services/svc/opaque.api.cip.yaml";
const API_URI = workspaceUri(API);

function group(id: string, ownsApi = false) {
  return `id: ${id}\nname: API group\ncontent:\n  parentId: svc\n  apis: [${ownsApi ? "payments-v2" : ""}]\n`;
}
function write(file: string, contents: string) {
  return workspace.fs.writeFile(
    workspaceUri(file),
    new TextEncoder().encode(contents),
  );
}

describe("API ownership in Problems", () => {
  let diagnostics: ApiOwnershipDiagnostics;

  beforeEach(() => {
    resetWorkspace();
    bindFileApi();
    diagnostics = new ApiOwnershipDiagnostics();
    seedWorkspace({
      "services/svc/svc.service.cip.yaml":
        "id: svc\nname: Payments\ncontent: {}\n",
      [FIRST_GROUP]: group("first"),
      [API]: "id: payments-v2\nname: Payments 2\ncontent: {}\n",
    });
  });

  afterEach(() => {
    diagnostics.dispose();
    jest.restoreAllMocks();
  });

  test("reports an orphan, reports both owners, and clears Problems after the saved repair", async () => {
    const orphaned = workspaceTree();
    await diagnostics.refresh(API_URI);
    expect(languages.getDiagnostics(API_URI).map(({ message }) => message)).toEqual([
      "API payments-v2 does not belong to a group.",
    ]);
    expect(workspaceTree()).toEqual(orphaned);

    await write(FIRST_GROUP, group("first", true));
    await write(SECOND_GROUP, group("second", true));
    const duplicate = workspaceTree();
    await diagnostics.refresh(workspaceUri(SECOND_GROUP));
    expect(languages.getDiagnostics(API_URI).map(({ message }) => message)).toEqual([
      "API payments-v2 is assigned to multiple groups: first, second.",
    ]);
    expect(workspaceTree()).toEqual(duplicate);

    await write(SECOND_GROUP, group("second"));
    await diagnostics.refresh(workspaceUri(SECOND_GROUP));
    expect(languages.getDiagnostics(API_URI)).toEqual([]);
    expect(workspaceTree()[API]).toBe(orphaned[API]);
  });

  test("withholds an orphan report while a group file is unreadable", async () => {
    await write(FIRST_GROUP, "id: [broken");
    const saved = workspaceTree();
    await diagnostics.refresh(workspaceUri(FIRST_GROUP));
    expect(languages.getDiagnostics(API_URI)).toEqual([]);
    expect(workspaceTree()).toEqual(saved);
  });

  test("a delayed scan cannot bring back a problem after two files are saved", async () => {
    const parse = fileApi.parseFile;
    let release!: () => void;
    let started!: () => void;
    const blocked = new Promise<void>((resolve) => {
      release = resolve;
    });
    const groupRead = new Promise<void>((resolve) => {
      started = resolve;
    });
    const spy = jest
      .spyOn(fileApi, "parseFile")
      .mockImplementation(async (uri) => {
        const document = await parse(uri);
        if (uri.path.endsWith(FIRST_GROUP)) {
          spy.mockRestore();
          started();
          await blocked;
        }
        return document;
      });

    const staleScan = diagnostics.refresh(workspaceUri(FIRST_GROUP));
    await groupRead;
    await write(FIRST_GROUP, group("first", true));
    const corrected = diagnostics.refresh(workspaceUri(FIRST_GROUP));
    await write(API, "id: payments-v2\nname: Payments 2.1\ncontent: {}\n");
    await diagnostics.refresh(API_URI);
    release();
    await Promise.all([staleScan, corrected]);
    expect(languages.getDiagnostics(API_URI)).toEqual([]);
  });
});
