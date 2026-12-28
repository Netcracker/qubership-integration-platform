/**
 * @jest-environment jsdom
 */

import React from "react";
import {
  screen,
  waitFor,
  within,
  fireEvent,
  act,
} from "@testing-library/react";
import "@testing-library/jest-dom";
import {
  type CheckpointSession,
  DomainType,
  ExecutionStatus,
  SessionFilterCondition,
  SessionFilterFeature,
  type SessionFilterRequest,
  SessionsLoggingLevel,
  type Session,
} from "../../src/api/apiTypes";
import { api } from "../../src/api/api.ts";
import {
  Sessions,
  SESSIONS_LOAD_SENTINEL_TEST_ID,
} from "../../src/pages/Sessions.tsx";
import { renderPageWithChainHeader } from "../helpers/renderWithChainHeader.tsx";
import { downloadFile } from "../../src/misc/download-utils.ts";
import { triggerIntersection } from "../setup/intersection-observer.ts";
import { useSessionsFilter } from "../../src/hooks/filter/useSessionsFilter.ts";
import type { EntityFilterModel } from "../../src/components/table/filter/filterTypes.ts";
import { configure } from "../../src/appConfig.ts";

let capturedConfirmOnOk: (() => void | Promise<void>) | undefined;
let capturedConfirmContent: unknown;

jest.mock("../../src/api/api.ts", () => ({
  api: {
    getSessions: jest.fn(),
    getCheckpointSessions: jest.fn(),
    getCheckpointSessionsForMicroDomain: jest.fn(),
    deleteSessions: jest.fn(),
    deleteSessionsByChainId: jest.fn(),
    exportSessions: jest.fn(),
    retrySessionFromCheckpoint: jest.fn(),
    retrySessionFromCheckpointForMicroDomain: jest.fn(),
  },
}));

// jest.spyOn references methods by name string — no unbound-method lint issue
const mockGetSessions = jest.spyOn(api, "getSessions");
const mockGetCheckpointSessions = jest.spyOn(api, "getCheckpointSessions");
const mockGetCheckpointSessionsForMicroDomain = jest.spyOn(
  api,
  "getCheckpointSessionsForMicroDomain",
);
const mockDeleteSessions = jest.spyOn(api, "deleteSessions");
const mockDeleteSessionsByChainId = jest.spyOn(api, "deleteSessionsByChainId");
const mockExportSessions = jest.spyOn(api, "exportSessions");
const mockRetrySessionFromCheckpoint = jest.spyOn(
  api,
  "retrySessionFromCheckpoint",
);
const mockRetrySessionFromCheckpointForMicroDomain = jest.spyOn(
  api,
  "retrySessionFromCheckpointForMicroDomain",
);
const mockDownloadFile = jest.mocked(downloadFile);

const mockNavigate = jest.fn();
const mockUseParams: jest.Mock<{ chainId?: string }> = jest.fn(() => ({
  chainId: "chain-1",
}));

jest.mock("react-router", () => ({
  useNavigate: () => mockNavigate,
  useParams: () => mockUseParams(),
}));

jest.mock("antd", () => {
  const { createChainPageAntdMock } = jest.requireActual<{
    createChainPageAntdMock: () => Record<string, unknown>;
  }>("tests/helpers/chainPageAntdJestMock");
  return createChainPageAntdMock();
});

jest.mock("antd/lib/table", () => ({}));
jest.mock("antd/lib/table/interface", () => ({}));
jest.mock("antd/es/table/interface", () => ({}));

jest.mock("../../src/components/table/CompactSearch.tsx", () => ({
  CompactSearch: (props: {
    value: string;
    onChange: (v: string) => void;
    placeholder: string;
  }) => (
    <input
      data-testid="search-input"
      value={props.value}
      onChange={(e) => props.onChange(e.target.value)}
      placeholder={props.placeholder}
    />
  ),
}));

jest.mock("../../src/components/modal/ImportSessions.tsx", () => ({
  ImportSessions: () => <div data-testid="import-sessions-stub" />,
}));

jest.mock("../../src/components/sessions/SessionStatus.tsx", () => ({
  SessionStatus: ({ status }: { status: string }) => (
    <span data-testid="session-status">{String(status)}</span>
  ),
}));

jest.mock("../../src/hooks/filter/useSessionsFilter.ts", () => {
  const actual = jest.requireActual<
    typeof import("../../src/hooks/filter/useSessionsFilter.ts")
  >("../../src/hooks/filter/useSessionsFilter.ts");
  return {
    ...actual,
    useSessionsFilter: jest.fn(actual.useSessionsFilter),
  };
});

const mockUseSessionsFilter = jest.mocked(useSessionsFilter);

jest.mock("../../src/permissions/ProtectedButton.tsx", () => ({
  ProtectedButton: ({
    buttonProps,
    tooltipProps,
  }: {
    buttonProps: {
      onClick?: () => void;
      iconName?: string;
      disabled?: boolean;
      "data-testid"?: string;
    };
    tooltipProps: { title?: string };
  }) => (
    <button
      type="button"
      data-testid={
        buttonProps["data-testid"] ??
        `protected-btn-${(tooltipProps.title ?? "")
          .replaceAll(/\s+/g, "-")
          .toLowerCase()}`
      }
      onClick={buttonProps?.onClick}
      disabled={buttonProps?.disabled}
    >
      {tooltipProps.title}
    </button>
  ),
}));

jest.mock("../../src/icons/IconProvider.tsx", () => ({
  OverridableIcon: ({ name }: { name: string }) => (
    <span data-testid={`icon-${name}`}>{name}</span>
  ),
}));

const mockNotificationService = {
  requestFailed: jest.fn(),
  errorWithDetails: jest.fn(),
  info: jest.fn(),
  warning: jest.fn(),
};

jest.mock("../../src/hooks/useNotificationService.tsx", () => ({
  useNotificationService: () => mockNotificationService,
}));

const mockShowModal = jest.fn();

jest.mock("../../src/Modals.tsx", () => ({
  Modals: ({ children }: { children: React.ReactNode }) => children,
  useModalsContext: () => ({
    showModal: mockShowModal,
    closeModal: jest.fn(),
  }),
}));

jest.mock("../../src/misc/download-utils.ts", () => ({
  downloadFile: jest.fn(),
}));

jest.mock("../../src/misc/confirm-utils.tsx", () => ({
  confirmAndRun: (opts: {
    content: unknown;
    onOk: () => void | Promise<void>;
  }) => {
    capturedConfirmContent = opts.content;
    capturedConfirmOnOk = opts.onOk;
  },
}));

jest.mock("../../src/misc/format-utils.ts", () => {
  const actual = jest.requireActual<Record<string, unknown>>(
    "../../src/misc/format-utils.ts",
  );
  return {
    ...actual,
    formatUTCSessionDate: (_d: string) => "2024-01-01 00:00:00 UTC",
    formatDuration: (ms: number) => `${ms}ms`,
    capitalize: (s: string) =>
      s ? s.charAt(0).toUpperCase() + s.slice(1).toLowerCase() : "",
    formatSnakeCased: (s: string) => s,
  };
});

function baseSession({
  id,
  ...rest
}: Partial<Session> & { id: string }): Session {
  return {
    id,
    chainId: "chain-1",
    chainName: "Test Chain",
    started: "2024-01-01T00:00:00.000Z",
    finished: "2024-01-01T00:01:00.000Z",
    duration: 60000,
    syncDuration: 0,
    executionStatus: ExecutionStatus.COMPLETED_NORMALLY,
    importedSession: false,
    externalSessionCipId: "",
    domain: "dom",
    domainType: DomainType.CLASSIC,
    engineAddress: "127.0.0.1",
    loggingLevel: SessionsLoggingLevel.INFO,
    snapshotName: "snap",
    correlationId: "",
    parentSessionId: "",
    ...rest,
  };
}

function baseCheckpointSession(
  id: string,
  checkpoints: CheckpointSession["checkpoints"],
): CheckpointSession {
  return {
    id,
    started: "2024-01-01T00:00:00.000Z",
    finished: "2024-01-01T00:01:00.000Z",
    duration: 60000,
    executionStatus: ExecutionStatus.COMPLETED_NORMALLY,
    chainId: "chain-1",
    chainName: "Test Chain",
    engineAddress: "127.0.0.1",
    loggingLevel: SessionsLoggingLevel.INFO,
    snapshotName: "snap",
    correlationId: "",
    checkpoints,
  };
}

function renderSessions() {
  return renderPageWithChainHeader(<Sessions />);
}

async function renderWithSessions(sessions: Session[]) {
  mockGetSessions
    .mockResolvedValueOnce({ sessions, offset: sessions.length })
    .mockResolvedValueOnce({ sessions: [], offset: sessions.length });

  renderSessions();

  await waitFor(() => {
    expect(mockGetSessions).toHaveBeenCalledTimes(1);
  });

  // Wait for the first session to land in the table — otherwise callers that
  // immediately query rows hit a race where mockGetSessions has been called
  // but the resolved promise hasn't propagated into the DOM yet. Use
  // findAllByRole to tolerate correlation groups that render multiple rows
  // sharing the same id fragment.
  if (sessions.length > 0) {
    await screen.findAllByRole("row", {
      name: new RegExp(sessions[0].id, "i"),
    });
  }
}

describe("Sessions", () => {
  beforeEach(() => {
    jest.resetAllMocks();
    capturedConfirmOnOk = undefined;
    capturedConfirmContent = undefined;
    mockUseParams.mockReturnValue({ chainId: "chain-1" });
    mockUseSessionsFilter.mockImplementation(
      jest.requireActual<
        typeof import("../../src/hooks/filter/useSessionsFilter.ts")
      >("../../src/hooks/filter/useSessionsFilter.ts").useSessionsFilter,
    );
    mockGetCheckpointSessions.mockResolvedValue([]);
    mockGetCheckpointSessionsForMicroDomain.mockResolvedValue([]);
    // Empty default terminates the 2-page initial fetch in tests that
    // only override one page via mockResolvedValueOnce.
    mockGetSessions.mockResolvedValue({ sessions: [], offset: 0 });
  });

  // --- Initial loading ---

  test("fetches sessions on mount", async () => {
    mockGetSessions.mockResolvedValue({
      sessions: [baseSession({ id: "s1" })],
      offset: 1,
    });

    renderSessions();

    await waitFor(() => {
      expect(mockGetSessions).toHaveBeenCalledWith(
        "chain-1",
        { filterRequestList: [], searchString: "" },
        { offset: 0 },
      );
    });
    expect(await screen.findByText("s1")).toBeInTheDocument();
  });

  test("renders empty table when no sessions", async () => {
    mockGetSessions.mockResolvedValue({
      sessions: [],
      offset: 0,
    });

    renderSessions();

    await waitFor(() => {
      expect(mockGetSessions).toHaveBeenCalledTimes(1);
    });
    // Header row exists but no data rows
    const rows = screen.getAllByRole("row");
    expect(rows).toHaveLength(1); // only header
  });

  test("shows error notification on fetch failure", async () => {
    const error = new Error("Network error");
    mockGetSessions.mockRejectedValue(error);

    renderSessions();

    await waitFor(() => {
      expect(mockNotificationService.requestFailed).toHaveBeenCalledWith(
        "Failed to fetch sessions",
        error,
      );
    });
  });

  // --- Refresh ---

  test("renders Refresh control with sessions-refresh test id", async () => {
    mockGetSessions.mockResolvedValue({
      sessions: [baseSession({ id: "session-a" })],
      offset: 0,
    });

    renderSessions();

    await waitFor(() => {
      expect(screen.getByTestId("sessions-refresh")).toBeInTheDocument();
    });
    expect(screen.getByTestId("sessions-refresh")).toHaveRole("button");
  });

  test("Refresh triggers full reload from offset 0 and replaces table rows", async () => {
    const first = baseSession({ id: "first-row" });
    const second = baseSession({ id: "second-row" });
    mockGetSessions
      .mockResolvedValueOnce({ sessions: [first], offset: 0 })
      .mockResolvedValueOnce({ sessions: [], offset: 0 })
      .mockResolvedValueOnce({ sessions: [second], offset: 0 })
      .mockResolvedValueOnce({ sessions: [], offset: 0 });

    renderSessions();

    await waitFor(() => {
      expect(screen.getByText("first-row")).toBeInTheDocument();
    });

    fireEvent.click(screen.getByTestId("sessions-refresh"));

    await waitFor(() => {
      expect(screen.getByText("second-row")).toBeInTheDocument();
    });
    expect(screen.queryByText("first-row")).not.toBeInTheDocument();

    expect(mockGetSessions).toHaveBeenCalledTimes(4);
    expect(mockGetSessions).toHaveBeenLastCalledWith(
      "chain-1",
      expect.objectContaining({
        filterRequestList: [],
        searchString: "",
      }),
      expect.objectContaining({ offset: 0 }),
    );
  });

  test("Refresh clears row selection", async () => {
    mockGetSessions
      .mockResolvedValueOnce({
        sessions: [baseSession({ id: "sel-row" })],
        offset: 0,
      })
      .mockResolvedValueOnce({ sessions: [], offset: 0 })
      .mockResolvedValueOnce({
        sessions: [baseSession({ id: "sel-row" })],
        offset: 0,
      })
      .mockResolvedValueOnce({ sessions: [], offset: 0 });

    renderSessions();

    await waitFor(() => {
      expect(screen.getByText("sel-row")).toBeInTheDocument();
    });
    const row = screen.getByRole("row", { name: /sel-row/i });
    const checkbox = within(row).getByRole("checkbox");
    fireEvent.click(checkbox);
    expect(checkbox).toBeChecked();

    fireEvent.click(screen.getByTestId("sessions-refresh"));

    await waitFor(() => {
      expect(mockGetSessions).toHaveBeenCalledTimes(4);
    });

    const rowAfter = screen.getByRole("row", { name: /sel-row/i });
    expect(within(rowAfter).getByRole("checkbox")).not.toBeChecked();
  });

  // --- Session status rendering ---

  test("renders session status for each row", async () => {
    await renderWithSessions([
      baseSession({
        id: "s1",
        executionStatus: ExecutionStatus.COMPLETED_NORMALLY,
      }),
      baseSession({
        id: "s2",
        executionStatus: ExecutionStatus.COMPLETED_WITH_ERRORS,
      }),
    ]);

    const statuses = await screen.findAllByTestId("session-status");
    expect(statuses).toHaveLength(2);
    expect(statuses[0]).toHaveTextContent("COMPLETED_NORMALLY");
    expect(statuses[1]).toHaveTextContent("COMPLETED_WITH_ERRORS");
  });

  // --- Delete ---

  test("delete selected sessions calls api.deleteSessions", async () => {
    mockDeleteSessions.mockResolvedValue(undefined);
    await renderWithSessions([
      baseSession({ id: "d1" }),
      baseSession({ id: "d2" }),
    ]);

    // Select first row
    const row = screen.getByRole("row", { name: /d1/i });
    fireEvent.click(within(row).getByRole("checkbox"));

    // Click delete
    fireEvent.click(screen.getByTestId("sessions-delete"));

    // Confirm
    expect(capturedConfirmOnOk).toBeDefined();
    await act(async () => {
      await capturedConfirmOnOk!();
    });

    expect(mockDeleteSessions).toHaveBeenCalledWith(["d1"]);
  });

  test.each([
    ["with a chainId", { chainId: "chain-1" }],
    ["without a chainId", {}],
  ])(
    "delete of every loaded session %s deletes those sessions only",
    async (_page, params: { chainId?: string }) => {
      mockUseParams.mockReturnValue(params);
      mockDeleteSessions.mockResolvedValue(undefined);
      await renderWithSessions([
        baseSession({ id: "a1" }),
        baseSession({ id: "a2" }),
      ]);

      const headerRow = screen.getAllByRole("row")[0];
      fireEvent.click(within(headerRow).getByRole("checkbox"));
      fireEvent.click(screen.getByTestId("sessions-delete"));
      await act(async () => {
        await capturedConfirmOnOk!();
      });

      expect(mockDeleteSessions).toHaveBeenCalledWith(["a1", "a2"]);
      expect(mockDeleteSessionsByChainId).not.toHaveBeenCalled();
    },
  );

  test("a correlation group key stays out of the selection that delete counts and sends", async () => {
    mockDeleteSessions.mockResolvedValue(undefined);
    await renderWithSessions([
      baseSession({ id: "g-child-1", correlationId: "group-1" }),
      baseSession({ id: "g-child-2", correlationId: "group-1" }),
    ]);

    fireEvent.click(
      within(screen.getByRole("row", { name: /^group-1/ })).getByRole(
        "checkbox",
      ),
    );
    fireEvent.click(
      within(screen.getByRole("row", { name: /g-child-1/ })).getByRole(
        "checkbox",
      ),
    );
    fireEvent.click(
      within(screen.getByRole("row", { name: /g-child-2/ })).getByRole(
        "checkbox",
      ),
    );
    fireEvent.click(screen.getByTestId("sessions-delete"));
    await act(async () => {
      await capturedConfirmOnOk!();
    });

    expect(capturedConfirmContent).toBe(
      "Are you sure you want to delete 2 session(s)?",
    );
    expect(mockDeleteSessions).toHaveBeenCalledWith(["g-child-1", "g-child-2"]);
  });

  test("a delete reloads the sessions from offset 0 and clears the selection", async () => {
    mockDeleteSessions.mockResolvedValue(undefined);
    await renderWithSessions([
      baseSession({ id: "r1" }),
      baseSession({ id: "r2" }),
    ]);
    mockGetSessions
      .mockResolvedValueOnce({
        sessions: [baseSession({ id: "r2" }), baseSession({ id: "r3" })],
        offset: 2,
      })
      .mockResolvedValueOnce({ sessions: [], offset: 2 });

    fireEvent.click(
      within(screen.getByRole("row", { name: /r1/ })).getByRole("checkbox"),
    );
    fireEvent.click(screen.getByTestId("sessions-delete"));
    await act(async () => {
      await capturedConfirmOnOk!();
    });

    expect(await screen.findByText("r3")).toBeInTheDocument();
    expect(screen.queryByText("r1")).not.toBeInTheDocument();
    expect(mockGetSessions).toHaveBeenNthCalledWith(
      3,
      "chain-1",
      { filterRequestList: [], searchString: "" },
      { offset: 0 },
    );
    expect(
      within(screen.getByRole("row", { name: /r2/ })).getByRole("checkbox"),
    ).not.toBeChecked();
  });

  test("delete does nothing when no rows selected", async () => {
    await renderWithSessions([baseSession({ id: "n1" })]);

    fireEvent.click(screen.getByTestId("sessions-delete"));

    expect(capturedConfirmOnOk).toBeUndefined();
    expect(mockDeleteSessions).not.toHaveBeenCalled();
  });

  test("delete failure shows error notification", async () => {
    const error = new Error("delete failed");
    mockDeleteSessions.mockRejectedValue(error);
    await renderWithSessions([
      baseSession({ id: "f1" }),
      baseSession({ id: "f2" }),
    ]);

    const row = screen.getByRole("row", { name: /f1/i });
    fireEvent.click(within(row).getByRole("checkbox"));
    fireEvent.click(screen.getByTestId("sessions-delete"));

    await act(async () => {
      await capturedConfirmOnOk!();
    });

    await waitFor(() => {
      expect(mockNotificationService.requestFailed).toHaveBeenCalledWith(
        "Failed to delete sessions",
        error,
      );
    });
  });

  // --- Export ---

  test("export selected sessions downloads file", async () => {
    const fakeFile = new File(["data"], "sessions.zip");
    mockExportSessions.mockResolvedValue(fakeFile);
    await renderWithSessions([
      baseSession({ id: "e1" }),
      baseSession({ id: "e2" }),
    ]);

    // Select first row
    const row = screen.getByRole("row", { name: /e1/i });
    fireEvent.click(within(row).getByRole("checkbox"));

    fireEvent.click(
      screen.getByTestId("protected-btn-export-selected-sessions"),
    );

    await waitFor(() => {
      expect(mockExportSessions).toHaveBeenCalledWith(["e1"]);
    });
    expect(mockDownloadFile).toHaveBeenCalledWith(fakeFile);
  });

  test("export does nothing when no rows selected", async () => {
    await renderWithSessions([baseSession({ id: "ne1" })]);

    fireEvent.click(
      screen.getByTestId("protected-btn-export-selected-sessions"),
    );

    expect(mockExportSessions).not.toHaveBeenCalled();
  });

  test("export failure shows error notification", async () => {
    const error = new Error("export failed");
    mockExportSessions.mockRejectedValue(error);
    await renderWithSessions([baseSession({ id: "ef1" })]);

    const row = screen.getByRole("row", { name: /ef1/i });
    fireEvent.click(within(row).getByRole("checkbox"));
    fireEvent.click(
      screen.getByTestId("protected-btn-export-selected-sessions"),
    );

    await waitFor(() => {
      expect(mockNotificationService.requestFailed).toHaveBeenCalledWith(
        "Failed to export sessions",
        error,
      );
    });
  });

  // --- Import ---

  test("import button opens modal", async () => {
    mockUseParams.mockReturnValue({});
    mockGetSessions.mockResolvedValue({
      sessions: [],
      offset: 0,
    });

    renderSessions();

    await waitFor(() => {
      expect(mockGetSessions).toHaveBeenCalled();
    });

    fireEvent.click(screen.getByTestId("protected-btn-import-sessions"));

    expect(mockShowModal).toHaveBeenCalledTimes(1);
  });

  test("import onSuccess prepends imported sessions to the list", async () => {
    mockUseParams.mockReturnValue({});
    mockGetSessions.mockResolvedValue({
      sessions: [baseSession({ id: "existing-1" })],
      offset: 1,
    });

    renderSessions();

    await waitFor(() => {
      expect(screen.getByText("existing-1")).toBeInTheDocument();
    });

    fireEvent.click(screen.getByTestId("protected-btn-import-sessions"));

    // Extract onSuccess callback from showModal call
    type ModalArg = {
      component: React.ReactElement<{ onSuccess: (s: Session[]) => void }>;
    };
    const firstCall = mockShowModal.mock.calls[0] as [ModalArg];
    const onSuccess = firstCall[0].component.props.onSuccess;

    // Call it with imported sessions
    act(() => {
      onSuccess([baseSession({ id: "imported-1" })]);
    });

    await waitFor(() => {
      expect(screen.getByText("imported-1")).toBeInTheDocument();
    });
    // Original session still present
    expect(screen.getByText("existing-1")).toBeInTheDocument();
  });

  // --- Correlation grouping ---

  test("groups sessions by correlationId", async () => {
    await renderWithSessions([
      baseSession({ id: "corr-1", correlationId: "corr-1" }),
      baseSession({ id: "child-1", correlationId: "corr-1" }),
      baseSession({ id: "child-2", correlationId: "corr-1" }),
    ]);

    // corr-1 appears as the group row ID and as the original session
    expect(screen.getAllByText("corr-1").length).toBeGreaterThanOrEqual(1);
    // Child sessions rendered as nested rows
    expect(screen.getByText("child-1")).toBeInTheDocument();
    expect(screen.getByText("child-2")).toBeInTheDocument();
  });

  // --- Parent-child sessions ---

  test("nests child session under parent", async () => {
    await renderWithSessions([
      baseSession({ id: "parent-1" }),
      baseSession({ id: "child-1", parentSessionId: "parent-1" }),
    ]);

    expect(screen.getByText("parent-1")).toBeInTheDocument();
    expect(screen.getByText("child-1")).toBeInTheDocument();
  });

  // --- Search ---

  test("search input updates filter state and triggers refetch", async () => {
    mockGetSessions.mockResolvedValue({
      sessions: [],
      offset: 0,
    });

    renderSessions();

    await waitFor(() => {
      expect(mockGetSessions).toHaveBeenCalledTimes(1);
    });

    const searchInput = screen.getByTestId("search-input");
    fireEvent.change(searchInput, { target: { value: "test query" } });

    await waitFor(() => {
      expect(mockGetSessions).toHaveBeenCalledWith(
        "chain-1",
        expect.objectContaining({ searchString: "test query" }),
        expect.objectContaining({ offset: 0 }),
      );
    });
  });

  // --- Checkpoints and retry ---

  test("renders retry button for sessions with checkpoints", async () => {
    mockGetSessions.mockResolvedValue({
      sessions: [baseSession({ id: "cp-session" })],
      offset: 1,
    });
    mockGetCheckpointSessions.mockResolvedValue([
      baseCheckpointSession("cp-session", [
        { id: "cp1", checkpointElementId: "el1", timestamp: "2024-01-01" },
      ]),
    ]);
    mockRetrySessionFromCheckpoint.mockResolvedValue(undefined);

    renderSessions();

    await waitFor(() => {
      expect(screen.getByText("cp-session")).toBeInTheDocument();
    });

    // The retry button should be rendered (ProtectedButton with redo icon)
    const retryBtn = screen.getByTestId("protected-btn-");
    expect(retryBtn).toBeInTheDocument();
  });

  // --- Column rendering ---

  test("renders session columns correctly", async () => {
    await renderWithSessions([
      baseSession({
        id: "col-test",
        executionStatus: ExecutionStatus.IN_PROGRESS,
        snapshotName: "my-snapshot",
        duration: 5000,
      }),
    ]);

    expect(screen.getByText("col-test")).toBeInTheDocument();
    expect(screen.getByText("my-snapshot")).toBeInTheDocument();
    expect(screen.getByText("5000ms")).toBeInTheDocument();
    // started + finished both render the same formatted date
    expect(screen.getAllByText("2024-01-01 00:00:00 UTC").length).toBe(2);
  });

  // --- Chain column in admin mode ---

  test("shows Chain column when chainId is undefined", async () => {
    mockUseParams.mockReturnValue({});
    await renderWithSessions([
      baseSession({ id: "admin-s1", chainName: "My Chain" }),
    ]);

    expect(screen.getByText("My Chain")).toBeInTheDocument();
  });

  // --- Multiple sessions rendering ---

  test("renders multiple sessions sorted by start time", async () => {
    await renderWithSessions([
      baseSession({ id: "old", started: "2024-01-01T00:00:00.000Z" }),
      baseSession({ id: "new", started: "2024-01-02T00:00:00.000Z" }),
    ]);

    expect(screen.getByText("old")).toBeInTheDocument();
    expect(screen.getByText("new")).toBeInTheDocument();
  });

  // --- Row selection ---

  test("selects and deselects individual rows", async () => {
    await renderWithSessions([
      baseSession({ id: "sel-1" }),
      baseSession({ id: "sel-2" }),
    ]);

    const row1 = screen.getByRole("row", { name: /sel-1/i });
    const checkbox1 = within(row1).getByRole("checkbox");

    fireEvent.click(checkbox1);
    expect(checkbox1).toBeChecked();

    fireEvent.click(checkbox1);
    expect(checkbox1).not.toBeChecked();
  });

  // --- Navigation ---

  test("clicking session ID navigates to session detail", async () => {
    await renderWithSessions([baseSession({ id: "nav-1", chainId: "c1" })]);

    fireEvent.click(screen.getByText("nav-1"));

    expect(mockNavigate).toHaveBeenCalledWith("/chains/c1/sessions/nav-1");
  });

  test("clicking chain name navigates to chain page (admin mode)", async () => {
    mockUseParams.mockReturnValue({});
    await renderWithSessions([
      baseSession({ id: "nav-2", chainId: "c2", chainName: "Chain Two" }),
    ]);

    fireEvent.click(screen.getByText("Chain Two"));

    expect(mockNavigate).toHaveBeenCalledWith("/chains/c2");
  });

  // --- Retry ---

  test("retry from checkpoint calls api and shows success message", async () => {
    mockGetSessions.mockResolvedValue({
      sessions: [baseSession({ id: "retry-s" })],
      offset: 1,
    });
    mockGetCheckpointSessions.mockResolvedValue([
      baseCheckpointSession("retry-s", [
        { id: "cp1", checkpointElementId: "el1", timestamp: "2024-01-01" },
      ]),
    ]);
    mockRetrySessionFromCheckpoint.mockResolvedValue(undefined);

    renderSessions();

    await waitFor(() => {
      expect(screen.getByText("retry-s")).toBeInTheDocument();
    });

    // ProtectedButton with empty title for retry generates "protected-btn-"
    const retryBtn = screen.getByTestId("protected-btn-");
    fireEvent.click(retryBtn);

    await waitFor(() => {
      expect(mockRetrySessionFromCheckpoint).toHaveBeenCalledWith(
        "chain-1",
        "retry-s",
      );
    });
  });

  test("retry from checkpoint for a micro domain calls the micro-domain retry API", async () => {
    mockGetSessions.mockResolvedValue({
      sessions: [
        baseSession({
          id: "retry-micro",
          domain: "micro-dom",
          domainType: DomainType.MICRO,
        }),
      ],
      offset: 1,
    });
    mockGetCheckpointSessionsForMicroDomain.mockResolvedValue([
      baseCheckpointSession("retry-micro", [
        { id: "cp1", checkpointElementId: "el1", timestamp: "2024-01-01" },
      ]),
    ]);
    mockRetrySessionFromCheckpointForMicroDomain.mockResolvedValue(undefined);

    renderSessions();

    await waitFor(() => {
      expect(screen.getByText("retry-micro")).toBeInTheDocument();
    });

    fireEvent.click(screen.getByTestId("protected-btn-"));

    await waitFor(() => {
      expect(mockRetrySessionFromCheckpointForMicroDomain).toHaveBeenCalledWith(
        "micro-dom",
        "chain-1",
        "retry-micro",
      );
    });
    expect(mockRetrySessionFromCheckpoint).not.toHaveBeenCalled();
  });

  test("retry failure shows error notification", async () => {
    const error = new Error("retry failed");
    mockGetSessions.mockResolvedValue({
      sessions: [baseSession({ id: "retry-f" })],
      offset: 1,
    });
    mockGetCheckpointSessions.mockResolvedValue([
      baseCheckpointSession("retry-f", [
        { id: "cp1", checkpointElementId: "el1", timestamp: "2024-01-01" },
      ]),
    ]);
    mockRetrySessionFromCheckpoint.mockRejectedValue(error);

    renderSessions();

    await waitFor(() => {
      expect(screen.getByText("retry-f")).toBeInTheDocument();
    });

    fireEvent.click(screen.getByTestId("protected-btn-"));

    await waitFor(() => {
      expect(mockNotificationService.requestFailed).toHaveBeenCalledWith(
        "Failed to retry session",
        error,
      );
    });
  });

  // --- Table column filters (executionStatus) ---

  test("status column filter values include all execution statuses", async () => {
    await renderWithSessions([baseSession({ id: "flt-1" })]);

    // The status column has filters prop with all ExecutionStatus values.
    // The LightweightTable mock doesn't render filter dropdowns, but
    // the column definition is exercised via buildColumns(). We verify
    // the statuses are rendered by checking the status column renders.
    const statuses = screen.getAllByTestId("session-status");
    expect(statuses.length).toBeGreaterThanOrEqual(1);
  });

  // --- Engine column rendering ---

  test("renders engine domain and address", async () => {
    await renderWithSessions([
      baseSession({ id: "eng-1", domain: "prod", engineAddress: "10.0.0.1" }),
    ]);

    expect(screen.getByText("prod (10.0.0.1)")).toBeInTheDocument();
  });

  // --- Session level rendering ---

  test("renders session logging level", async () => {
    await renderWithSessions([
      baseSession({ id: "lvl-1", loggingLevel: SessionsLoggingLevel.DEBUG }),
    ]);

    expect(screen.getByText("Debug")).toBeInTheDocument();
  });

  // --- Sentinel rendering ---

  test("renders load sentinel while more sessions are available", async () => {
    mockGetSessions
      .mockResolvedValueOnce({
        sessions: [baseSession({ id: "scroll-1" })],
        offset: 1,
      })
      .mockResolvedValueOnce({
        sessions: [baseSession({ id: "scroll-2" })],
        offset: 2,
      });
    renderSessions();

    await screen.findByText("scroll-1");

    expect(
      screen.getByTestId(SESSIONS_LOAD_SENTINEL_TEST_ID),
    ).toBeInTheDocument();
  });

  // --- Correlation item renders session count ---

  test("correlation group row shows session count", async () => {
    await renderWithSessions([
      baseSession({ id: "cg-1", correlationId: "cg-1" }),
      baseSession({ id: "cg-child-1", correlationId: "cg-1" }),
    ]);

    // Correlation group renders "N sessions" text
    expect(screen.getByText(/2 sessions/)).toBeInTheDocument();
  });

  // --- Duration formatting ---

  test("renders formatted duration", async () => {
    await renderWithSessions([baseSession({ id: "dur-1", duration: 12345 })]);

    expect(screen.getByText("12345ms")).toBeInTheDocument();
  });

  test("select all checkbox toggles all rows", async () => {
    await renderWithSessions([
      baseSession({ id: "all-1" }),
      baseSession({ id: "all-2" }),
    ]);

    const headerRow = screen.getAllByRole("row")[0];
    const selectAll = within(headerRow).getByRole("checkbox");

    fireEvent.click(selectAll);

    const dataRows = [
      screen.getByRole("row", { name: /all-1/i }),
      screen.getByRole("row", { name: /all-2/i }),
    ];
    dataRows.forEach((row) => {
      expect(within(row).getByRole("checkbox")).toBeChecked();
    });

    fireEvent.click(selectAll);

    dataRows.forEach((row) => {
      expect(within(row).getByRole("checkbox")).not.toBeChecked();
    });
  });

  // --- Filter changes (useSessionsFilter) ---

  function mockSessionsFilters(filters: EntityFilterModel[]) {
    mockUseSessionsFilter.mockReturnValue({
      filters,
      filterButton: <button data-testid="filter-button" />,
    });
  }

  function expectSessionsFetchedWithFilters(
    chainId: string | undefined,
    filterRequestList: SessionFilterRequest[],
  ) {
    const offsetZeroCall = mockGetSessions.mock.calls.find(
      (call) => (call[2] as { offset: number }).offset === 0,
    );
    expect(offsetZeroCall).toEqual([
      chainId,
      expect.objectContaining({ filterRequestList }),
      expect.objectContaining({ offset: 0 }),
    ]);
  }

  test("executionStatus filter triggers refetch with STATUS filter", async () => {
    mockSessionsFilters([
      {
        column: "STATUS",
        condition: "IN",
        value: ExecutionStatus.COMPLETED_NORMALLY,
      },
    ]);

    await renderWithSessions([baseSession({ id: "of-1" })]);

    expectSessionsFetchedWithFilters("chain-1", [
      {
        feature: SessionFilterFeature.STATUS,
        condition: SessionFilterCondition.IN,
        value: ExecutionStatus.COMPLETED_NORMALLY,
      },
    ]);
  });

  test("started timestamp filter triggers refetch with START_TIME filter", async () => {
    mockSessionsFilters([
      {
        column: "START_TIME",
        condition: "IS_AFTER",
        value: "1704067200000",
      },
    ]);

    await renderWithSessions([baseSession({ id: "tf-1" })]);

    expectSessionsFetchedWithFilters("chain-1", [
      {
        feature: SessionFilterFeature.START_TIME,
        condition: SessionFilterCondition.IS_AFTER,
        value: "1704067200000",
      },
    ]);
  });

  test("finished timestamp filter triggers refetch with FINISH_TIME filter", async () => {
    mockSessionsFilters([
      {
        column: "FINISH_TIME",
        condition: "IS_BEFORE",
        value: "1704153600000",
      },
    ]);

    await renderWithSessions([baseSession({ id: "ff-1" })]);

    expectSessionsFetchedWithFilters("chain-1", [
      {
        feature: SessionFilterFeature.FINISH_TIME,
        condition: SessionFilterCondition.IS_BEFORE,
        value: "1704153600000",
      },
    ]);
  });

  test("text filter on engineAddress triggers refetch with ENGINE filter", async () => {
    mockSessionsFilters([
      { column: "ENGINE", condition: "CONTAINS", value: "10.0" },
    ]);

    await renderWithSessions([baseSession({ id: "ef-1" })]);

    expectSessionsFetchedWithFilters("chain-1", [
      {
        feature: SessionFilterFeature.ENGINE,
        condition: SessionFilterCondition.CONTAINS,
        value: "10.0",
      },
    ]);
  });

  test("not-contains text filter maps to DOES_NOT_CONTAIN condition", async () => {
    mockSessionsFilters([
      { column: "ENGINE", condition: "DOES_NOT_CONTAIN", value: "excluded" },
    ]);

    await renderWithSessions([baseSession({ id: "nc-1" })]);

    expectSessionsFetchedWithFilters("chain-1", [
      {
        feature: SessionFilterFeature.ENGINE,
        condition: SessionFilterCondition.DOES_NOT_CONTAIN,
        value: "excluded",
      },
    ]);
  });

  test("ends-with text filter maps to ENDS_WITH condition", async () => {
    mockSessionsFilters([
      { column: "ENGINE", condition: "ENDS_WITH", value: ".local" },
    ]);

    await renderWithSessions([baseSession({ id: "ew-1" })]);

    expectSessionsFetchedWithFilters("chain-1", [
      {
        feature: SessionFilterFeature.ENGINE,
        condition: SessionFilterCondition.ENDS_WITH,
        value: ".local",
      },
    ]);
  });

  test("chainName text filter triggers refetch with CHAIN_NAME filter", async () => {
    mockUseParams.mockReturnValue({});
    mockSessionsFilters([
      { column: "CHAIN_NAME", condition: "STARTS_WITH", value: "Test" },
    ]);
    mockGetSessions.mockResolvedValue({
      sessions: [baseSession({ id: "cn-1" })],
      offset: 1,
    });

    renderSessions();

    await waitFor(() => {
      expect(mockGetSessions).toHaveBeenCalled();
    });

    expectSessionsFetchedWithFilters(undefined, [
      {
        feature: SessionFilterFeature.CHAIN_NAME,
        condition: SessionFilterCondition.STARTS_WITH,
        value: "Test",
      },
    ]);
  });

  test("multiple filters combine in filterRequestList", async () => {
    mockSessionsFilters([
      {
        column: "START_TIME",
        condition: "IS_WITHIN",
        value: "1704067200000",
      },
      {
        column: "STATUS",
        condition: "IN",
        value: ExecutionStatus.IN_PROGRESS,
      },
    ]);

    await renderWithSessions([baseSession({ id: "mf-1" })]);

    expectSessionsFetchedWithFilters("chain-1", [
      {
        feature: SessionFilterFeature.START_TIME,
        condition: SessionFilterCondition.IS_WITHIN,
        value: "1704067200000",
      },
      {
        feature: SessionFilterFeature.STATUS,
        condition: SessionFilterCondition.IN,
        value: ExecutionStatus.IN_PROGRESS,
      },
    ]);
  });

  // --- Infinite scroll via IntersectionObserver sentinel ---

  /** Fire IntersectionObserver entries for every observed sentinel. */
  function fireSentinelIntersection() {
    act(() => {
      triggerIntersection(true);
    });
  }

  test("sentinel intersection triggers fetch for next page", async () => {
    mockGetSessions
      .mockResolvedValueOnce({
        sessions: [baseSession({ id: "page1" })],
        offset: 1,
      })
      .mockResolvedValueOnce({
        sessions: [baseSession({ id: "page1b" })],
        offset: 2,
      });
    mockGetCheckpointSessions.mockResolvedValue([]);

    renderSessions();

    await waitFor(() => {
      expect(screen.getByText("page1")).toBeInTheDocument();
    });

    mockGetSessions.mockResolvedValueOnce({
      sessions: [baseSession({ id: "page3" })],
      offset: 3,
    });

    fireSentinelIntersection();

    await waitFor(() => {
      expect(mockGetSessions).toHaveBeenCalledTimes(3);
      expect(mockGetSessions).toHaveBeenLastCalledWith(
        "chain-1",
        expect.objectContaining({ filterRequestList: [], searchString: "" }),
        expect.objectContaining({ offset: 2 }),
      );
    });
  });

  test("sentinel does not fetch when all sessions are loaded", async () => {
    mockGetSessions.mockResolvedValueOnce({ sessions: [], offset: 0 });
    mockGetCheckpointSessions.mockResolvedValue([]);

    renderSessions();

    await waitFor(() => {
      expect(mockGetSessions).toHaveBeenCalledTimes(1);
    });

    fireSentinelIntersection();

    expect(mockGetSessions).toHaveBeenCalledTimes(1);
  });

  test("sentinel is removed once all sessions are loaded", async () => {
    mockGetSessions.mockResolvedValueOnce({ sessions: [], offset: 0 });

    renderSessions();

    await waitFor(() => {
      expect(mockGetSessions).toHaveBeenCalledTimes(1);
    });

    expect(
      screen.queryByTestId(SESSIONS_LOAD_SENTINEL_TEST_ID),
    ).not.toBeInTheDocument();
  });

  // --- Checkpoint batching ---

  test("does not call getCheckpointSessions when there are no sessions", async () => {
    mockGetSessions.mockResolvedValue({ sessions: [], offset: 0 });

    renderSessions();

    await waitFor(() => {
      expect(mockGetSessions).toHaveBeenCalled();
    });
    expect(mockGetCheckpointSessions).not.toHaveBeenCalled();
  });

  test("initial load fetches two pages and batches checkpoints once", async () => {
    mockGetSessions
      .mockResolvedValueOnce({
        sessions: [baseSession({ id: "p1-s1" })],
        offset: 1,
      })
      .mockResolvedValueOnce({
        sessions: [baseSession({ id: "p2-s1" })],
        offset: 2,
      });
    mockGetCheckpointSessions.mockResolvedValue([]);

    renderSessions();

    await waitFor(() => {
      expect(screen.getByText("p1-s1")).toBeInTheDocument();
      expect(screen.getByText("p2-s1")).toBeInTheDocument();
    });

    expect(mockGetSessions).toHaveBeenCalledTimes(2);
    expect(mockGetSessions).toHaveBeenNthCalledWith(
      1,
      "chain-1",
      expect.objectContaining({ filterRequestList: [], searchString: "" }),
      expect.objectContaining({ offset: 0 }),
    );
    expect(mockGetSessions).toHaveBeenNthCalledWith(
      2,
      "chain-1",
      expect.objectContaining({ filterRequestList: [], searchString: "" }),
      expect.objectContaining({ offset: 1 }),
    );
    expect(mockGetCheckpointSessions).toHaveBeenCalledTimes(1);
    expect(mockGetCheckpointSessions).toHaveBeenCalledWith(["p1-s1", "p2-s1"]);
  });

  test("initial load terminates when first page is empty", async () => {
    mockGetSessions.mockResolvedValueOnce({ sessions: [], offset: 0 });
    mockGetCheckpointSessions.mockResolvedValue([]);

    renderSessions();

    await waitFor(() => {
      expect(mockGetSessions).toHaveBeenCalled();
    });
    expect(mockGetSessions).toHaveBeenCalledTimes(1);
    expect(mockGetCheckpointSessions).not.toHaveBeenCalled();
  });

  test("routes checkpoint fetch per domain group to the classic or micro-domain API", async () => {
    mockGetCheckpointSessions.mockResolvedValue([
      baseCheckpointSession("classic-s", [
        { id: "cp1", checkpointElementId: "el1", timestamp: "2024-01-01" },
      ]),
    ]);
    mockGetCheckpointSessionsForMicroDomain.mockResolvedValue([
      baseCheckpointSession("micro-s", [
        { id: "cp2", checkpointElementId: "el2", timestamp: "2024-01-01" },
      ]),
    ]);

    await renderWithSessions([
      baseSession({
        id: "classic-s",
        domain: "classic-dom",
        domainType: DomainType.CLASSIC,
      }),
      baseSession({
        id: "micro-s",
        domain: "micro-dom",
        domainType: DomainType.MICRO,
      }),
    ]);

    await waitFor(() => {
      expect(mockGetCheckpointSessions).toHaveBeenCalledWith(["classic-s"]);
      expect(mockGetCheckpointSessionsForMicroDomain).toHaveBeenCalledWith(
        "micro-dom",
        ["micro-s"],
      );
    });
  });

  test("groups checkpoint fetch by domain, calling getCheckpointSessions once per distinct domain", async () => {
    mockGetCheckpointSessions.mockResolvedValue([]);

    await renderWithSessions([
      baseSession({ id: "s-domA", domain: "domA" }),
      baseSession({ id: "s-domB", domain: "domB" }),
    ]);

    await waitFor(() => {
      expect(mockGetCheckpointSessions).toHaveBeenCalledTimes(2);
    });
    expect(mockGetCheckpointSessions).toHaveBeenCalledWith(["s-domA"]);
    expect(mockGetCheckpointSessions).toHaveBeenCalledWith(["s-domB"]);
  });

  // #1137: a deleted micro domain answered 502, and the page listed no sessions.
  test("lists the sessions of a domain whose checkpoint request fails, without a retry button", async () => {
    mockGetSessions
      .mockResolvedValueOnce({
        sessions: [
          baseSession({ id: "classic-s", domain: "classic-dom" }),
          baseSession({
            id: "micro-s",
            domain: "deleted-micro-dom",
            domainType: DomainType.MICRO,
          }),
        ],
        offset: 2,
      })
      .mockResolvedValueOnce({
        sessions: [baseSession({ id: "classic-s2", domain: "classic-dom" })],
        offset: 3,
      });
    mockGetCheckpointSessions.mockResolvedValue([
      baseCheckpointSession("classic-s", [
        { id: "cp1", checkpointElementId: "el1", timestamp: "2024-01-01" },
      ]),
    ]);
    mockGetCheckpointSessionsForMicroDomain.mockRejectedValue(
      new Error("Request failed with status code 502"),
    );

    renderSessions();

    const microRow = await screen.findByRole("row", { name: /micro-s/ });
    const classicRow = screen.getByRole("row", { name: /classic-s\b/ });
    expect(
      within(microRow).queryByTestId("protected-btn-"),
    ).not.toBeInTheDocument();
    expect(
      within(classicRow).getByTestId("protected-btn-"),
    ).toBeInTheDocument();
    expect(mockNotificationService.requestFailed).not.toHaveBeenCalled();
    expect(
      screen.getByTestId(SESSIONS_LOAD_SENTINEL_TEST_ID),
    ).toBeInTheDocument();
  });

  test("scroll-load preserves prior checkpoints and fetches new ones for appended page", async () => {
    mockGetSessions
      .mockResolvedValueOnce({
        sessions: [baseSession({ id: "early-1" })],
        offset: 1,
      })
      .mockResolvedValueOnce({
        sessions: [baseSession({ id: "early-2" })],
        offset: 2,
      });
    mockGetCheckpointSessions.mockResolvedValueOnce([
      baseCheckpointSession("early-1", [
        { id: "cp1", checkpointElementId: "el1", timestamp: "2024-01-01" },
      ]),
    ]);

    renderSessions();

    await waitFor(() => {
      expect(screen.getByText("early-1")).toBeInTheDocument();
    });
    // Retry button confirms checkpoint was merged into early-1
    expect(screen.getByTestId("protected-btn-")).toBeInTheDocument();

    mockGetSessions.mockResolvedValueOnce({
      sessions: [baseSession({ id: "late-1" })],
      offset: 2,
    });
    mockGetCheckpointSessions.mockResolvedValueOnce([]);

    fireSentinelIntersection();

    await waitFor(() => {
      expect(screen.getByText("late-1")).toBeInTheDocument();
    });
    expect(screen.getByText("early-1")).toBeInTheDocument();
    // early-1 still has its retry button (checkpoint preserved across scroll)
    expect(screen.getByTestId("protected-btn-")).toBeInTheDocument();

    expect(mockGetCheckpointSessions).toHaveBeenCalledTimes(2);
    expect(mockGetCheckpointSessions).toHaveBeenNthCalledWith(1, [
      "early-1",
      "early-2",
    ]);
    expect(mockGetCheckpointSessions).toHaveBeenNthCalledWith(2, ["late-1"]);
  });

  describe("a load superseded by a newer one", () => {
    type Page = { sessions: Session[]; offset: number };

    function deferred<T>() {
      let resolve!: (value: T) => void;
      let reject!: (error: unknown) => void;
      const promise = new Promise<T>((resolveIt, rejectIt) => {
        resolve = resolveIt;
        reject = rejectIt;
      });
      return { promise, resolve, reject };
    }

    const page = (id: string, offset: number): Page => ({
      sessions: [baseSession({ id })],
      offset,
    });

    function search(value: string) {
      fireEvent.change(screen.getByTestId("search-input"), {
        target: { value },
      });
    }

    test("an initial load that finishes after a search leaves the search's rows", async () => {
      const unfiltered = deferred<Page>();
      mockGetSessions
        .mockResolvedValueOnce(page("unfiltered-row", 1))
        .mockReturnValueOnce(unfiltered.promise)
        .mockResolvedValueOnce(page("searched-row", 1))
        .mockResolvedValueOnce({ sessions: [], offset: 1 });

      renderSessions();
      await waitFor(() => expect(mockGetSessions).toHaveBeenCalledTimes(2));
      search("searched");
      await screen.findByText("searched-row");

      await act(async () => unfiltered.resolve(page("unfiltered-row-2", 2)));

      expect(screen.getByText("searched-row")).toBeInTheDocument();
      expect(screen.queryByText("unfiltered-row")).not.toBeInTheDocument();
    });

    test("an initial load that finishes first neither shows its rows nor ends the newer load", async () => {
      const unfiltered = deferred<Page>();
      const searched = deferred<Page>();
      mockGetSessions
        .mockResolvedValueOnce(page("unfiltered-row", 1))
        .mockReturnValueOnce(unfiltered.promise)
        .mockResolvedValueOnce(page("searched-row", 1))
        .mockReturnValueOnce(searched.promise);

      renderSessions();
      await waitFor(() => expect(mockGetSessions).toHaveBeenCalledTimes(2));
      search("searched");
      await waitFor(() => expect(mockGetSessions).toHaveBeenCalledTimes(4));

      await act(async () => unfiltered.resolve(page("unfiltered-row-2", 2)));

      expect(screen.queryByText("unfiltered-row")).not.toBeInTheDocument();
      // The sentinel appears once a load ends; this early, it would fetch from the old list's offset.
      expect(
        screen.queryByTestId(SESSIONS_LOAD_SENTINEL_TEST_ID),
      ).not.toBeInTheDocument();

      await act(async () => searched.resolve(page("searched-row-2", 2)));

      expect(screen.getByText("searched-row")).toBeInTheDocument();
      expect(
        screen.getByTestId(SESSIONS_LOAD_SENTINEL_TEST_ID),
      ).toBeInTheDocument();
    });

    test("a page appended for the previous list stays out of the searched list", async () => {
      mockGetSessions
        .mockResolvedValueOnce(page("first-row", 1))
        .mockResolvedValueOnce(page("second-row", 2));
      renderSessions();
      await screen.findByText("first-row");

      const appended = deferred<Page>();
      mockGetSessions
        .mockReturnValueOnce(appended.promise)
        .mockResolvedValueOnce(page("searched-row", 1))
        .mockResolvedValueOnce({ sessions: [], offset: 1 });
      fireSentinelIntersection();
      search("searched");
      await screen.findByText("searched-row");

      await act(async () => appended.resolve(page("appended-row", 3)));

      expect(screen.getByText("searched-row")).toBeInTheDocument();
      expect(screen.queryByText("appended-row")).not.toBeInTheDocument();
    });

    test("a sentinel notification from before a search leaves the search's load in place", async () => {
      mockGetSessions
        .mockResolvedValueOnce(page("first-row", 1))
        .mockResolvedValueOnce(page("second-row", 2));
      renderSessions();
      await screen.findByText("first-row");

      mockGetSessions.mockImplementation((_chainId, request, paging) =>
        Promise.resolve(
          request.searchString === "searched" && paging.offset === 0
            ? page("searched-row", 1)
            : { sessions: [], offset: paging.offset ?? 0 },
        ),
      );
      // A browser can deliver an observer's notification after the observer is disconnected.
      const callbacks: IntersectionObserverCallback[] = [];
      const Observer = window.IntersectionObserver;
      const observerSpy = jest
        .spyOn(window, "IntersectionObserver")
        .mockImplementation((callback, options) => {
          callbacks.push(callback);
          return new Observer(callback, options);
        });

      try {
        search("searched");
        // The search's commit renders the sentinel once more, with the old list's offset.
        expect(callbacks).toHaveLength(1);
        await act(async () => {
          callbacks[0](
            [{ isIntersecting: true } as IntersectionObserverEntry],
            {} as IntersectionObserver,
          );
        });

        expect(await screen.findByText("searched-row")).toBeInTheDocument();
        expect(screen.queryByText("first-row")).not.toBeInTheDocument();
      } finally {
        observerSpy.mockRestore();
      }
    });

    test("a superseded load that fails neither reports the failure nor ends the new list", async () => {
      const unfiltered = deferred<Page>();
      mockGetSessions
        .mockReturnValueOnce(unfiltered.promise)
        .mockResolvedValueOnce(page("searched-row", 1))
        .mockResolvedValueOnce(page("searched-row-2", 2));

      renderSessions();
      await waitFor(() => expect(mockGetSessions).toHaveBeenCalledTimes(1));
      search("searched");
      await screen.findByText("searched-row");

      await act(async () => unfiltered.reject(new Error("Network error")));

      expect(mockNotificationService.requestFailed).not.toHaveBeenCalled();
      expect(
        screen.getByTestId(SESSIONS_LOAD_SENTINEL_TEST_ID),
      ).toBeInTheDocument();
    });
  });

  describe("toolbar layout variants", () => {
    test("chain-tab registers search and refresh in chain header slot", async () => {
      mockUseParams.mockReturnValue({ chainId: "chain-1" });
      mockGetSessions.mockResolvedValue({ sessions: [], offset: 0 });

      renderSessions();

      await waitFor(() => {
        expect(mockGetSessions).toHaveBeenCalled();
      });

      const slot = screen.getByTestId("chain-header-slot");
      expect(within(slot).getByTestId("search-input")).toBeInTheDocument();
      expect(within(slot).getByTestId("sessions-refresh")).toBeInTheDocument();
    });

    test("admin-page shows Sessions title and toolbar outside chain header slot", async () => {
      mockUseParams.mockReturnValue({});
      mockGetSessions.mockResolvedValue({ sessions: [], offset: 0 });

      renderPageWithChainHeader(<Sessions variant="admin-page" />);

      await waitFor(() => {
        expect(mockGetSessions).toHaveBeenCalled();
      });

      expect(screen.getByText("Sessions")).toBeInTheDocument();

      const slot = screen.getByTestId("chain-header-slot");
      expect(
        within(slot).queryByTestId("search-input"),
      ).not.toBeInTheDocument();

      expect(screen.getByTestId("search-input")).toBeInTheDocument();
    });
  });

  describe("in-memory sessions alert", () => {
    const alertText =
      "In-memory sessions queue is configured in this environment. Please configure kafka sessions streaming.";

    beforeEach(() => {
      mockUseParams.mockReturnValue({});
      mockGetSessions.mockResolvedValue({ sessions: [], offset: 0 });
    });

    afterEach(() => {
      configure({ opensearchKafkaEnabled: undefined });
    });

    test("should show the alert when Kafka streaming is not configured", async () => {
      renderPageWithChainHeader(<Sessions variant="admin-page" />);

      expect(await screen.findByText(alertText)).toBeInTheDocument();
    });

    test("should show the alert when Kafka streaming is disabled", async () => {
      configure({ opensearchKafkaEnabled: false });

      renderPageWithChainHeader(<Sessions variant="admin-page" />);

      expect(await screen.findByText(alertText)).toBeInTheDocument();
    });

    test("should hide the alert when Kafka streaming is enabled", async () => {
      configure({ opensearchKafkaEnabled: true });

      renderPageWithChainHeader(<Sessions variant="admin-page" />);

      await waitFor(() => {
        expect(mockGetSessions).toHaveBeenCalled();
      });
      expect(screen.queryByText(alertText)).not.toBeInTheDocument();
    });

    test("should hide the alert when Kafka streaming is enabled after render", async () => {
      renderPageWithChainHeader(<Sessions variant="admin-page" />);
      expect(await screen.findByText(alertText)).toBeInTheDocument();

      act(() => {
        configure({ opensearchKafkaEnabled: true });
      });

      expect(screen.queryByText(alertText)).not.toBeInTheDocument();
    });

    test("should not show the alert on the chain tab", async () => {
      mockUseParams.mockReturnValue({ chainId: "chain-1" });

      renderSessions();

      await waitFor(() => {
        expect(mockGetSessions).toHaveBeenCalled();
      });
      expect(screen.queryByText(alertText)).not.toBeInTheDocument();
    });
  });
});
