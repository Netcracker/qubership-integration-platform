/**
 * @jest-environment jsdom
 */
import React from "react";
import { describe, it, expect, beforeEach, jest } from "@jest/globals";
import {
  render,
  screen,
  waitFor,
  fireEvent,
  within,
} from "@testing-library/react";
import "@testing-library/jest-dom";
import {
  IntegrationSystem,
  IntegrationSystemType,
} from "../../../../src/api/apiTypes";
import { UserPermissionsContext } from "../../../../src/permissions/UserPermissionsContext.tsx";
import { getAllPermissions } from "../../../../src/permissions/funcs.ts";
import { serviceCache } from "../../../../src/components/services/utils.tsx";
import { ServiceParametersToolbarContext } from "../../../../src/components/services/detail/ServiceParametersPage";
import { ServiceParametersTab } from "../../../../src/components/services/detail/ServiceParametersTab";
import { useNotificationService } from "../../../../src/hooks/useNotificationService.tsx";
import { useBlocker } from "react-router-dom";

const mockGetService =
  jest.fn<(...args: unknown[]) => Promise<IntegrationSystem>>();
const mockUpdateService =
  jest.fn<(...args: unknown[]) => Promise<IntegrationSystem>>();
const mockExportServices = jest.fn<(...args: unknown[]) => Promise<File>>();
const mockShowModal = jest.fn<(...args: unknown[]) => void>();
const mockSetToolbar = jest.fn<(...args: unknown[]) => void>();
const mockRequestFailed = jest.fn<(...args: unknown[]) => void>();
let isVsCodeFlag = false;

jest.mock("../../../../src/api/api", () => ({
  api: {
    getService: (...args: unknown[]) => mockGetService(...args),
    updateService: (...args: unknown[]) => mockUpdateService(...args),
    exportServices: (...args: unknown[]) => mockExportServices(...args),
  },
}));

jest.mock("../../../../src/api/rest/vscodeExtensionApi.ts", () => ({
  get isVsCode() {
    return isVsCodeFlag;
  },
}));

jest.mock("../../../../src/Modals.tsx", () => ({
  useModalsContext: () => ({ showModal: mockShowModal }),
}));

jest.mock("../../../../src/hooks/useNotificationService.tsx", () => ({
  useNotificationService: jest.fn(),
}));

jest.mock("react-router-dom", () => ({
  ...jest.requireActual<typeof import("react-router-dom")>("react-router-dom"),
  useBlocker: jest.fn(),
}));

const mockDownloadFile = jest.fn();
jest.mock("../../../../src/misc/download-utils.ts", () => ({
  downloadFile: (...args: unknown[]) => mockDownloadFile(...args),
}));

jest.mock("../../../../src/components/modal/UnsavedChangesModal.tsx", () => ({
  UnsavedChangesModal: ({
    onYes,
    onNo,
    onCancelQuestion,
  }: {
    onYes: () => void;
    onNo?: () => void;
    onCancelQuestion?: () => void;
  }) => (
    <div>
      <button type="button" data-testid="unsaved-yes" onClick={onYes}>
        Yes
      </button>
      <button type="button" data-testid="unsaved-no" onClick={() => onNo?.()}>
        No
      </button>
      <button
        type="button"
        data-testid="unsaved-close"
        onClick={() => onCancelQuestion?.()}
      >
        Close
      </button>
    </div>
  ),
}));

jest.mock("../../../../src/permissions/ProtectedButton.tsx", () => ({
  ProtectedButton: ({
    buttonProps,
    tooltipProps,
  }: {
    buttonProps: Record<string, unknown> & { onClick?: () => void };
    tooltipProps: { title: string };
  }) => {
    const { iconName: _i, icon: _n, ...rest } = buttonProps;
    return (
      <button
        type="button"
        data-testid={`param-toolbar-${String(tooltipProps.title).replace(/\s+/g, "-").toLowerCase()}`}
        {...rest}
      />
    );
  },
}));

function makeSystem(
  overrides: Partial<IntegrationSystem> = {},
): IntegrationSystem {
  return {
    id: "sys-1",
    name: "Svc",
    type: IntegrationSystemType.IMPLEMENTED,
    description: "d",
    activeEnvironmentId: "e1",
    internalServiceName: "int",
    protocol: "http",
    extendedProtocol: "",
    specification: "",
    labels: [],
    createdWhen: "2020-01-01T00:00:00Z",
    modifiedWhen: "2020-01-02T00:00:00Z",
    ...overrides,
  } as IntegrationSystem;
}

function renderTab(ui?: React.ReactElement<any>) {
  const el = ui ?? (
    <ServiceParametersTab
      systemId="sys-1"
      activeTab="parameters"
      formatTimestamp={(v) => String(v ?? "")}
      sidePadding={8}
      styles={{ "variables-actions": "va" }}
    />
  );
  return render(
    <UserPermissionsContext.Provider value={getAllPermissions()}>
      <ServiceParametersToolbarContext.Provider
        value={{ setToolbar: mockSetToolbar }}
      >
        {el}
      </ServiceParametersToolbarContext.Provider>
    </UserPermissionsContext.Provider>,
  );
}

describe("ServiceParametersTab", () => {
  beforeEach(() => {
    jest.clearAllMocks();
    delete serviceCache["sys-1"];
    isVsCodeFlag = false;
    mockGetService.mockResolvedValue(makeSystem());
    mockUpdateService.mockImplementation(async (_id, changes, current) => ({
      ...(current as IntegrationSystem),
      ...(changes as Partial<IntegrationSystem>),
    }));
    mockExportServices.mockResolvedValue(new File([], "x"));
    jest.mocked(useNotificationService).mockReturnValue({
      requestFailed: mockRequestFailed,
      error: jest.fn(),
      info: jest.fn(),
      warning: jest.fn(),
      errorWithDetails: jest.fn(),
    });
    jest.mocked(useBlocker).mockReturnValue({
      state: "unblocked",
      proceed: jest.fn(),
      reset: jest.fn(),
      location: undefined,
    } as unknown as ReturnType<typeof useBlocker>);
  });

  it("hides Type field on web (not VS Code)", async () => {
    renderTab();
    await waitFor(() => expect(mockGetService).toHaveBeenCalledWith("sys-1"));
    expect(
      screen.queryByRole("combobox", { name: /type/i }),
    ).not.toBeInTheDocument();
  });

  it("shows Type field in VS Code", async () => {
    isVsCodeFlag = true;
    mockGetService.mockResolvedValue(
      makeSystem({ type: IntegrationSystemType.IMPLEMENTED }),
    );
    renderTab();
    await waitFor(() => expect(mockGetService).toHaveBeenCalledWith("sys-1"));
    expect(screen.getByText("Implemented")).toBeInTheDocument();
    expect(
      screen.queryByRole("combobox", { name: /type/i }),
    ).not.toBeInTheDocument();
  });

  it("passes the original service with the form changes", async () => {
    mockGetService.mockResolvedValue(
      makeSystem({ type: IntegrationSystemType.IMPLEMENTED }),
    );
    renderTab();
    await waitFor(() =>
      expect(
        screen.getByRole("textbox", { name: /name/i }),
      ).toBeInTheDocument(),
    );

    fireEvent.change(screen.getByRole("textbox", { name: /name/i }), {
      target: { value: "Renamed" },
    });
    fireEvent.click(screen.getByRole("button", { name: /save/i }));

    await waitFor(() => expect(mockUpdateService).toHaveBeenCalled());
    const [, changes, current] = mockUpdateService.mock.calls[0];
    expect(changes).toMatchObject({ name: "Renamed" });
    expect(current).toEqual(
      makeSystem({ type: IntegrationSystemType.IMPLEMENTED }),
    );
  });

  it("loads from serviceCache without calling getService", async () => {
    serviceCache["sys-1"] = makeSystem({ name: "Cached" });
    renderTab();
    await waitFor(() =>
      expect(screen.getByRole("textbox", { name: /name/i })).toHaveValue(
        "Cached",
      ),
    );
    expect(mockGetService).not.toHaveBeenCalled();
  });

  it("shows load error when getService fails", async () => {
    mockGetService.mockRejectedValue(new Error("boom"));
    renderTab();
    await waitFor(() => expect(screen.getByText(/boom/)).toBeInTheDocument());
  });

  it("on web registers export toolbar and export success calls downloadFile", async () => {
    renderTab();
    await waitFor(() => {
      expect(mockSetToolbar.mock.calls.some((c) => c[1] !== null)).toBe(true);
    });
    const toolbarCall = mockSetToolbar.mock.calls.find(
      (c) => c[1] !== null,
    )?.[1] as React.ReactElement<any>;
    expect(toolbarCall).toBeTruthy();
    render(
      <UserPermissionsContext.Provider value={getAllPermissions()}>
        {toolbarCall}
      </UserPermissionsContext.Provider>,
    );
    const exportBtn = screen.getByTestId("param-toolbar-export-service");
    fireEvent.click(exportBtn);
    await waitFor(() => expect(mockDownloadFile).toHaveBeenCalled());
  });

  it("export failure calls notification requestFailed", async () => {
    mockExportServices.mockRejectedValue(new Error("export failed"));
    renderTab();
    await waitFor(() => {
      expect(mockSetToolbar.mock.calls.some((c) => c[1] !== null)).toBe(true);
    });
    const toolbarNode = mockSetToolbar.mock.calls.find(
      (c) => c[1] !== null,
    )?.[1] as React.ReactElement<any> | undefined;
    expect(toolbarNode).toBeTruthy();
    render(
      <UserPermissionsContext.Provider value={getAllPermissions()}>
        {toolbarNode!}
      </UserPermissionsContext.Provider>,
    );
    fireEvent.click(screen.getByTestId("param-toolbar-export-service"));
    await waitFor(() =>
      expect(mockRequestFailed).toHaveBeenCalledWith(
        "Export error",
        expect.any(Error),
      ),
    );
  });

  it("unsaved modal Yes saves and then calls blocker proceed", async () => {
    const proceed = jest.fn();
    jest.mocked(useBlocker).mockReturnValue({
      state: "blocked",
      proceed,
      reset: jest.fn(),
      location: { pathname: "/" },
    } as unknown as ReturnType<typeof useBlocker>);
    renderTab();
    await waitFor(() =>
      expect(screen.getByRole("textbox", { name: /name/i })).toHaveValue("Svc"),
    );
    await waitFor(() => expect(mockShowModal).toHaveBeenCalled());
    const modal = (
      mockShowModal.mock.calls.at(-1)?.[0] as {
        component: React.ReactElement<any>;
      }
    ).component;
    render(modal);
    fireEvent.click(screen.getByTestId("unsaved-yes"));
    await waitFor(() => expect(mockUpdateService).toHaveBeenCalled());
    expect(proceed).toHaveBeenCalled();
  });

  it("unsaved modal Yes does not open a second prompt when save updates system", async () => {
    const proceed = jest.fn();
    jest.mocked(useBlocker).mockReturnValue({
      state: "blocked",
      proceed,
      reset: jest.fn(),
      location: { pathname: "/" },
    } as unknown as ReturnType<typeof useBlocker>);
    renderTab();
    await waitFor(() =>
      expect(screen.getByRole("textbox", { name: /name/i })).toHaveValue("Svc"),
    );
    await waitFor(() => expect(mockShowModal).toHaveBeenCalledTimes(1));
    const showModalCallsAfterFirstPrompt = mockShowModal.mock.calls.length;
    const modal = (
      mockShowModal.mock.calls.at(-1)?.[0] as {
        component: React.ReactElement<any>;
      }
    ).component;
    render(modal);
    fireEvent.click(screen.getByTestId("unsaved-yes"));
    await waitFor(() => expect(mockUpdateService).toHaveBeenCalled());
    expect(proceed).toHaveBeenCalled();
    await waitFor(() => {
      expect(mockShowModal.mock.calls.length).toBe(
        showModalCallsAfterFirstPrompt,
      );
    });
  });

  it("unsaved modal No calls blocker proceed without saving", async () => {
    const proceed = jest.fn();
    jest.mocked(useBlocker).mockReturnValue({
      state: "blocked",
      proceed,
      reset: jest.fn(),
      location: { pathname: "/" },
    } as unknown as ReturnType<typeof useBlocker>);
    renderTab();
    await waitFor(() => expect(mockShowModal).toHaveBeenCalled());
    const modal = (
      mockShowModal.mock.calls.at(-1)?.[0] as {
        component: React.ReactElement<any>;
      }
    ).component;
    render(modal);
    fireEvent.click(screen.getByTestId("unsaved-no"));
    expect(proceed).toHaveBeenCalled();
    expect(mockUpdateService).not.toHaveBeenCalled();
  });

  it("unsaved modal close keeps editing by resetting blocker", async () => {
    const reset = jest.fn();
    jest.mocked(useBlocker).mockReturnValue({
      state: "blocked",
      proceed: jest.fn(),
      reset,
      location: { pathname: "/" },
    } as unknown as ReturnType<typeof useBlocker>);
    renderTab();
    await waitFor(() => expect(mockShowModal).toHaveBeenCalled());
    const modal = (
      mockShowModal.mock.calls.at(-1)?.[0] as {
        component: React.ReactElement<any>;
      }
    ).component;
    render(modal);
    fireEvent.click(screen.getByTestId("unsaved-close"));
    expect(reset).toHaveBeenCalled();
    expect(mockUpdateService).not.toHaveBeenCalled();
  });

  it("shows dash when protocol is missing", async () => {
    mockGetService.mockResolvedValue(makeSystem({ protocol: "" }));
    renderTab();
    await waitFor(() =>
      expect(screen.getAllByText("-").length).toBeGreaterThan(0),
    );
  });

  it("maps technical and user labels from loaded system", async () => {
    mockGetService.mockResolvedValue(
      makeSystem({
        labels: [
          { name: "techL", technical: true },
          { name: "userL", technical: false },
        ],
      }),
    );
    renderTab();
    await waitFor(() => expect(screen.getByText("techL")).toBeInTheDocument());
    expect(screen.getByText("userL")).toBeInTheDocument();
  });

  it("keeps technical labels when a user label is removed", async () => {
    mockGetService.mockResolvedValue(
      makeSystem({
        labels: [
          { name: "techL", technical: true },
          { name: "userL", technical: false },
        ],
      }),
    );
    renderTab();
    const userLabel = await screen.findByText("userL");
    fireEvent.click(within(userLabel).getByRole("button"));
    fireEvent.click(screen.getByRole("button", { name: /save/i }));
    await waitFor(() => expect(mockUpdateService).toHaveBeenCalled());
    const payload = mockUpdateService.mock.calls[0][1] as IntegrationSystem;
    expect(payload).toEqual({
      labels: [{ name: "techL", technical: true }],
    });
  });

  it("shows save error and keeps the changes unsaved when updateService fails", async () => {
    mockUpdateService.mockRejectedValue(new Error("save failed"));
    renderTab();
    await waitFor(() =>
      expect(
        screen.getByRole("textbox", { name: /name/i }),
      ).toBeInTheDocument(),
    );
    fireEvent.change(screen.getByRole("textbox", { name: /name/i }), {
      target: { value: "Z" },
    });
    fireEvent.click(screen.getByRole("button", { name: /save/i }));
    await waitFor(() =>
      expect(screen.getByText(/save failed/)).toBeInTheDocument(),
    );
    expect(screen.getByRole("button", { name: /save/i })).toBeEnabled();
    expect(useBlocker).toHaveBeenLastCalledWith(true);
  });

  it("keeps the changes unsaved when the name is empty", async () => {
    renderTab();
    await waitFor(() =>
      expect(screen.getByRole("textbox", { name: /name/i })).toHaveValue("Svc"),
    );
    fireEvent.change(screen.getByRole("textbox", { name: /name/i }), {
      target: { value: "" },
    });
    fireEvent.click(screen.getByRole("button", { name: /save/i }));
    await waitFor(() =>
      expect(screen.getAllByText("Enter service name").length).toBeGreaterThan(
        0,
      ),
    );
    expect(mockUpdateService).not.toHaveBeenCalled();
    expect(screen.getByRole("button", { name: /save/i })).toBeEnabled();
    expect(useBlocker).toHaveBeenLastCalledWith(true);
  });

  it.each([
    {
      field: "Name",
      value: "Renamed in form",
      changes: { name: "Renamed in form" },
    },
    {
      field: "Description",
      value: "",
      changes: { description: "" },
    },
  ])(
    "saves only $field after the service changes in YAML",
    async ({ field, value, changes }) => {
      isVsCodeFlag = true;
      const original = makeSystem();
      const editedInYaml = makeSystem({
        name: "Renamed in YAML",
        description: "Edited in YAML",
        labels: [{ name: "yaml-label", technical: false }],
      });
      mockUpdateService.mockImplementation(async (_id, patch) => ({
        ...editedInYaml,
        ...(patch as Partial<IntegrationSystem>),
      }));
      renderTab();
      const input = await screen.findByRole("textbox", { name: field });
      fireEvent.change(input, { target: { value } });

      serviceCache["sys-1"] = editedInYaml;
      fireEvent.click(screen.getByRole("button", { name: /save/i }));

      expect(await screen.findByText("yaml-label")).toBeInTheDocument();
      expect(mockUpdateService).toHaveBeenCalledWith(
        "sys-1",
        changes,
        original,
      );
      expect(screen.getByRole("textbox", { name: "Name" })).toHaveValue(
        changes.name ?? editedInYaml.name,
      );
      expect(screen.getByRole("textbox", { name: "Description" })).toHaveValue(
        changes.description ?? editedInYaml.description,
      );
    },
  );
});
