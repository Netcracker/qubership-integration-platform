import { Uri, WebviewPanel } from "vscode";
import { getApiResponse } from "../../../src/web/response/apiRouter";
import { SHOW_DETAILS } from "../../../src/web/response/notifications";

const mockShowWarningMessage = jest.fn();
const mockShowErrorMessage = jest.fn();
const mockShowInformationMessage = jest.fn();
const mockWorkspaceFolders = [
  { uri: { path: "/workspace", fsPath: "/workspace" } },
];

jest.mock("vscode", () => {
  const uriModule = jest.requireActual("../../__mocks__/vscode");
  return {
    __esModule: true,
    default: {
      window: {
        showWarningMessage: (...args: unknown[]) =>
          mockShowWarningMessage(...args),
        showErrorMessage: (...args: unknown[]) => mockShowErrorMessage(...args),
        showInformationMessage: (...args: unknown[]) =>
          mockShowInformationMessage(...args),
      },
      workspace: {
        get workspaceFolders() {
          return mockWorkspaceFolders;
        },
      },
    },
    Uri: uriModule.Uri,
  };
});

jest.mock("../../../src/web/response/file", () => ({ fileApi: {} }));

const workspaceUri = Uri.file("/workspace");

function createPanel(): { panel: WebviewPanel; postMessage: jest.Mock } {
  const postMessage = jest.fn(async () => true);
  const panel = {
    webview: { postMessage },
    onDidDispose: jest.fn(() => ({ dispose: jest.fn() })),
  } as unknown as WebviewPanel;
  return { panel, postMessage };
}

function notify(payload: unknown, panel?: WebviewPanel): Promise<unknown> {
  return getApiResponse(
    { requestId: "r1", type: "showNotification", payload },
    workspaceUri,
    undefined,
    panel,
  );
}

describe("apiRouter showNotification handlers", () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockShowWarningMessage.mockResolvedValue(undefined);
    mockShowErrorMessage.mockResolvedValue(undefined);
    mockShowInformationMessage.mockResolvedValue(undefined);
  });

  test("an error shows the message and the description as one native text", async () => {
    const { panel } = createPanel();

    await notify(
      {
        level: "error",
        message: "Request failed",
        description: "Failed to load chain",
        showDetails: true,
      },
      panel,
    );

    expect(mockShowErrorMessage).toHaveBeenCalledWith(
      "Request failed: Failed to load chain",
      SHOW_DETAILS,
    );
    expect(mockShowWarningMessage).not.toHaveBeenCalled();
    expect(mockShowInformationMessage).not.toHaveBeenCalled();
  });

  test("a warning and an info keep their own level, without actions", async () => {
    await notify({ level: "warning", message: "Catalog update status is unknown" });
    await notify({ level: "info", message: "Autodiscovery started" });

    expect(mockShowWarningMessage).toHaveBeenCalledWith(
      "Catalog update status is unknown",
    );
    expect(mockShowInformationMessage).toHaveBeenCalledWith(
      "Autodiscovery started",
    );
  });

  test("an unknown level falls back to info", async () => {
    await notify({ level: "success", message: "Saved" });

    expect(mockShowInformationMessage).toHaveBeenCalledWith("Saved");
    expect(mockShowErrorMessage).not.toHaveBeenCalled();
  });

  test("a showDetails notification without a panel carries no action", async () => {
    await notify({
      level: "error",
      message: "Request failed",
      showDetails: true,
    });

    expect(mockShowErrorMessage).toHaveBeenCalledWith("Request failed");
  });

  test("clicking Show Details posts the action to the webview", async () => {
    const { panel, postMessage } = createPanel();
    mockShowErrorMessage.mockResolvedValue(SHOW_DETAILS);

    await notify(
      { level: "error", message: "Request failed", showDetails: true },
      panel,
    );
    await new Promise((resolve) => setImmediate(resolve));

    expect(postMessage).toHaveBeenCalledWith({
      type: "notificationAction",
      payload: { id: "r1", action: "details" },
    });
  });

  test("the answer does not wait for the notification to be dismissed", async () => {
    mockShowInformationMessage.mockReturnValue(
      new Promise<string | undefined>(() => {}),
    );

    const answer = await notify({ level: "info", message: "Saved" });

    expect(answer).toBeUndefined();
    expect(mockShowInformationMessage).toHaveBeenCalledWith("Saved");
  });

  test("a disposed panel is skipped, not thrown on", async () => {
    const { panel, postMessage } = createPanel();
    Object.defineProperty(panel, "webview", {
      get() {
        throw new Error("The webview panel has been disposed");
      },
    });
    mockShowErrorMessage.mockResolvedValue(SHOW_DETAILS);

    await notify(
      { level: "error", message: "Request failed", showDetails: true },
      panel,
    );
    await new Promise((resolve) => setImmediate(resolve));

    expect(postMessage).not.toHaveBeenCalled();
  });

  test("a post to a closed webview is not an unhandled rejection", async () => {
    const { panel, postMessage } = createPanel();
    postMessage.mockRejectedValue(new Error("The webview is disposed"));
    mockShowErrorMessage.mockResolvedValue(SHOW_DETAILS);

    await notify(
      { level: "error", message: "Request failed", showDetails: true },
      panel,
    );
    await new Promise((resolve) => setImmediate(resolve));

    expect(postMessage).toHaveBeenCalled();
  });

  test("a payload without a message shows nothing", async () => {
    await notify({ level: "error" });
    await notify(undefined);
    await notify({ level: "error", message: "" });

    expect(mockShowErrorMessage).not.toHaveBeenCalled();
    expect(mockShowWarningMessage).not.toHaveBeenCalled();
    expect(mockShowInformationMessage).not.toHaveBeenCalled();
  });
});
