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
const SERVICE_DIRECTORY = workspaceUri("services/svc");

function group(id: string, ownsApi = false) {
  return `id: ${id}\nname: API group\ncontent:\n  parentId: svc\n  apis: [${ownsApi ? "payments-v2" : ""}]\n`;
}
function write(file: string, contents: string) {
  return workspace.fs.writeFile(
    workspaceUri(file),
    new TextEncoder().encode(contents),
  );
}

function pauseRead() {
  let release!: () => void;
  let signalRead!: () => void;
  const blocked = new Promise<void>((resolve) => {
    release = resolve;
  });
  const started = new Promise<void>((resolve) => {
    signalRead = resolve;
  });
  return {
    release,
    started,
    wait: () => {
      signalRead();
      return blocked;
    },
  };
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

  test.each(["svc", "other"])("refreshing %s keeps sibling groups valid", async (changed) => {
    seedWorkspace({
      "services/svc/other.service.cip.yaml": "id: other\nname: Orders\ncontent: {}\n",
      [SECOND_GROUP]: "id: second\nname: Orders\ncontent: {parentId: other, apis: []}\n",
    });

    await diagnostics.refresh(workspaceUri(`services/svc/${changed}.service.cip.yaml`));

    expect(languages.getDiagnostics(workspaceUri(FIRST_GROUP))).toEqual([]);
    expect(languages.getDiagnostics(workspaceUri(SECOND_GROUP))).toEqual([]);
  });

  afterEach(() => {
    diagnostics.dispose();
    jest.restoreAllMocks();
    jest.useRealTimers();
  });

  test.each(["NoPermissions", "Unavailable"])("reports a failed service read (%s) until access returns", async (code) => {
    const service = workspaceUri("services/svc/svc.service.cip.yaml");
    const groupUri = workspaceUri(FIRST_GROUP);
    await write(FIRST_GROUP, group("first").replace("parentId: svc", "parentId: other"));
    await diagnostics.refresh(groupUri);
    const mismatch = languages.getDiagnostics(groupUri);
    expect(mismatch).toHaveLength(1);

    const read = workspace.fs.readFile.bind(workspace.fs);
    const failure = jest.spyOn(workspace.fs, "readFile").mockImplementation(async (uri) => {
      if (uri.toString() === service.toString()) {
        throw Object.assign(new Error("Cannot read service"), { code });
      }
      return read(uri);
    });
    await diagnostics.refresh(groupUri);
    expect(languages.getDiagnostics(service)).toMatchObject([
      { message: expect.stringContaining("Cannot check API ownership") },
    ]);
    expect(languages.getDiagnostics(API_URI)).toHaveLength(1);

    failure.mockRestore();
    await diagnostics.refresh(service);
    expect(languages.getDiagnostics(service)).toEqual([]);
    expect(languages.getDiagnostics(groupUri)).toEqual(mismatch);
  });

  test("reports an orphan, reports both owners, and clears Problems after the saved repair", async () => {
    const orphaned = workspaceTree();
    await diagnostics.refresh(API_URI);
    expect(
      languages.getDiagnostics(API_URI).map(({ message }) => message),
    ).toEqual(["API payments-v2 does not belong to a group."]);
    expect(workspaceTree()).toEqual(orphaned);

    await write(FIRST_GROUP, group("first", true));
    await write(SECOND_GROUP, group("second", true));
    const duplicate = workspaceTree();
    await diagnostics.refresh(workspaceUri(SECOND_GROUP));
    expect(
      languages.getDiagnostics(API_URI).map(({ message }) => message),
    ).toEqual([
      "API payments-v2 is assigned to multiple groups: first, second.",
    ]);
    expect(workspaceTree()).toEqual(duplicate);

    await write(SECOND_GROUP, group("second"));
    await diagnostics.refresh(workspaceUri(SECOND_GROUP));
    expect(languages.getDiagnostics(API_URI)).toEqual([]);
    expect(workspaceTree()[API]).toBe(orphaned[API]);
  });

  test("reports a group reference after its API version file is deleted", async () => {
    await write(FIRST_GROUP, group("first", true));
    await workspace.fs.delete(API_URI);

    const groupUri = workspaceUri(FIRST_GROUP);
    await diagnostics.refresh(API_URI);

    expect(languages.getDiagnostics(groupUri).map(({ message }) => message)).toEqual([
      'API group "first" references missing version "payments-v2". Restore its API document or remove the reference.',
    ]);
  });

  test("clears the Problems entry when a historical version document is repaired", async () => {
    const historical = "services/svc/payments-v1.specification.cip.yaml";
    const historicalUri = workspaceUri(historical);
    await write(historical, "[");
    await diagnostics.refresh(API_URI);
    expect(languages.getDiagnostics(historicalUri).map(({ message }) => message)).toEqual([
      'Cannot read API version document "payments-v1.specification.cip.yaml". Fix the file to check its group ownership.',
    ]);

    await write(historical, "id: payments-v1\nname: Payments 1\ncontent: { parentId: first }\n");
    await diagnostics.refresh(historicalUri);

    expect(languages.getDiagnostics(historicalUri)).toEqual([]);
  });

  test("reports an unreadable group's membership field in Problems", async () => {
    const groupUri = workspaceUri(FIRST_GROUP);
    await write(FIRST_GROUP, "id: first\ncontent: { parentId: svc, apis: payments-v2 }\n");
    const saved = workspaceTree();

    await diagnostics.refresh(groupUri);

    expect(languages.getDiagnostics(groupUri).map(({ message }) => message)).toEqual([
      'Cannot check API ownership in "first.specification-group.cip.yaml". Fix its YAML and make sure content.apis, when present, is a list of API version IDs.',
    ]);
    expect(languages.getDiagnostics(API_URI)).toEqual([]);
    expect(workspaceTree()).toEqual(saved);

    await write(FIRST_GROUP, group("first", true));
    await diagnostics.refresh(groupUri);
    expect(languages.getDiagnostics(groupUri)).toEqual([]);
  });

  test("shows one directory error when a read fails and clears it after a successful scan", async () => {
    await diagnostics.refresh(API_URI);
    const readDirectory = jest.spyOn(workspace.fs, "readDirectory");
    const permissionDenied = new Error("Permission denied");
    readDirectory
      .mockRejectedValueOnce(permissionDenied)
      .mockRejectedValueOnce(permissionDenied);

    await diagnostics.refresh(API_URI);
    await diagnostics.refresh(workspaceUri(FIRST_GROUP));
    const failure = languages
      .getDiagnostics(SERVICE_DIRECTORY)
      .map(({ message }) => message);

    await diagnostics.refresh(API_URI);

    expect({
      failure,
      afterRecovery: languages.getDiagnostics(SERVICE_DIRECTORY),
      apiProblems: languages
        .getDiagnostics(API_URI)
        .map(({ message }) => message),
    }).toEqual({
      failure: [
        "Cannot check API ownership in /workspace/services/svc. Permission denied",
      ],
      afterRecovery: [],
      apiProblems: ["API payments-v2 does not belong to a group."],
    });
  });

  test("clears ownership problems when the service directory is deleted", async () => {
    await diagnostics.refresh(API_URI);
    await workspace.fs.delete(SERVICE_DIRECTORY, { recursive: true });

    await diagnostics.refresh(API_URI);

    expect({
      directory: languages.getDiagnostics(SERVICE_DIRECTORY),
      api: languages.getDiagnostics(API_URI),
    }).toEqual({ directory: [], api: [] });
  });

  test("scans once for a burst of 50 API file events in one service directory", async () => {
    jest.useFakeTimers();
    const apiUris = [API_URI];
    for (let index = 1; index < 50; index++) {
      const file = `services/svc/copy-${index}.api.cip.yaml`;
      seedWorkspace({ [file]: `id: copy-${index}\nname: Copy\ncontent: {}\n` });
      apiUris.push(workspaceUri(file));
    }
    const parse = jest.spyOn(fileApi, "parseFile");

    const [first, ...rest] = apiUris;
    const firstRefresh = diagnostics.refresh(first);
    await jest.advanceTimersByTimeAsync(1);
    const burst = Promise.all(rest.map((uri) => diagnostics.refresh(uri)));
    await jest.runAllTimersAsync();
    await Promise.all([firstRefresh, burst]);

    expect(parse.mock.calls.filter(([uri]) => !uri.path.endsWith(".service.cip.yaml"))).toHaveLength(51);
    expect(
      languages.getDiagnostics(API_URI).map(({ message }) => message),
    ).toEqual(["API payments-v2 does not belong to a group."]);
  });

  test("publishes the latest ownership after two saves during a scan", async () => {
    const parse = fileApi.parseFile;
    const stale = pauseRead();
    const latest = pauseRead();
    const groupReads = [stale, latest];
    const spy = jest
      .spyOn(fileApi, "parseFile")
      .mockImplementation(async (uri) => {
        const document = await parse(uri);
        if (uri.path.endsWith(FIRST_GROUP)) {
          await groupReads.shift()?.wait();
        }
        return document;
      });

    const staleScan = diagnostics.refresh(workspaceUri(FIRST_GROUP));
    await stale.started;
    await write(FIRST_GROUP, group("first", true));
    const corrected = diagnostics.refresh(workspaceUri(FIRST_GROUP));
    await write(API, "id: payments-v2\nname: Payments 2.1\ncontent: {}\n");
    const saved = diagnostics.refresh(API_URI);
    stale.release();
    await latest.started;
    const duringRescan = languages.getDiagnostics(API_URI);
    latest.release();
    await Promise.all([staleScan, corrected, saved]);

    expect({
      duringRescan,
      afterRescan: languages.getDiagnostics(API_URI),
      scans: spy.mock.calls.filter(([uri]) => uri.path.endsWith(FIRST_GROUP))
        .length,
    }).toEqual({ duringRescan: [], afterRescan: [], scans: 2 });
  });
});
