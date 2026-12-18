/**
 * @jest-environment jsdom
 */
import React, { useCallback, useState } from "react";
import { describe, it, expect, jest } from "@jest/globals";
import {
  render,
  screen,
  within,
  waitFor,
  fireEvent,
} from "@testing-library/react";
import { App } from "antd";
import "@testing-library/jest-dom";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import * as host from "../../../../src/api/rest/vscodeExtensionApi.ts";
import { api } from "../../../../src/api/api";
import {
  IntegrationSystem,
  IntegrationSystemType,
  Specification,
} from "../../../../src/api/apiTypes";
import { AntdAppBridge } from "../../../../src/misc/antd-app";
import { UserPermissionsContext } from "../../../../src/permissions/UserPermissionsContext";
import type { ServicesTreeTableProps } from "../../../../src/components/services/ServicesTreeTable";
import {
  ServiceContext,
  ServiceParametersToolbarContext,
} from "../../../../src/components/services/detail/ServiceParametersPage";
import { ServiceApiSpecsTab } from "../../../../src/components/services/detail/ServiceApiSpecsTab";

jest.mock("../../../../src/api/api", () => ({
  api: {
    getApiSpecifications: jest.fn().mockResolvedValue([] as never),
    getSpecificationModel: jest.fn().mockResolvedValue([] as never),
    exportServices: jest.fn().mockResolvedValue(new File([], "x") as never),
    exportSpecifications: jest
      .fn()
      .mockResolvedValue(new File([], "x") as never),
    updateApiSpecificationGroup: jest.fn(),
    updateSpecificationModel: jest.fn(),
    deprecateModel: jest.fn().mockResolvedValue(undefined as never),
    deleteSpecificationGroup: jest.fn().mockResolvedValue(undefined as never),
    deleteSpecificationModel: jest.fn().mockResolvedValue(undefined as never),
  },
}));

jest.mock("../../../../src/api/rest/vscodeExtensionApi.ts", () => ({
  __esModule: true,
  isVsCode: false,
}));

const mockShowModal = jest.fn();

jest.mock("../../../../src/Modals", () => ({
  useModalsContext: () => ({ showModal: mockShowModal }),
}));

jest.mock("../../../../src/hooks/useNotificationService", () => ({
  useNotificationService: () => ({ requestFailed: jest.fn(), info: jest.fn() }),
}));

jest.mock("../../../../src/misc/download-utils", () => ({
  downloadFile: jest.fn(),
}));

jest.mock("../../../../src/permissions/ProtectedButton.tsx", () => ({
  ProtectedButton: ({
    buttonProps,
    tooltipProps,
  }: {
    buttonProps: Record<string, unknown> & { type?: string };
    tooltipProps: { title: string };
  }) => {
    const { iconName: _i, icon: _n, onClick, type, ...rest } = buttonProps;
    const testId = `api-specs-action-${String(tooltipProps.title)
      .replace(/\s+/g, "-")
      .toLowerCase()}`;
    return (
      <button
        type="button"
        data-testid={testId}
        data-button-type={type === "primary" ? "primary" : "default"}
        onClick={onClick as () => void}
        {...rest}
      />
    );
  },
}));

jest.mock("../../../../src/components/services/ServicesTreeTable", () => {
  const actual = jest.requireActual<Record<string, unknown>>(
    "../../../../src/components/services/ServicesTreeTable",
  );
  return {
    ...actual,
    useServicesTreeTable: ({
      actionsColumn,
      onSelectedRowKeysChange,
      dataSource,
    }: ServicesTreeTableProps) => ({
      tableElement: (
        <div data-testid="mock-specs-tree-table">
          {dataSource.map((record, index) => (
            <div key={record.id}>
              {record.name}
              {onSelectedRowKeysChange && (
                <button onClick={() => onSelectedRowKeysChange([record.id])}>
                  Select {record.name}
                </button>
              )}
              {actionsColumn?.render?.(undefined, record, index)}
            </div>
          ))}
        </div>
      ),
      FilterButton: () => (
        <button type="button" data-testid="mock-columns-filter">
          Columns
        </button>
      ),
    }),
  };
});

function makeSystem(): IntegrationSystem {
  return {
    id: "sys-1",
    name: "S",
    type: IntegrationSystemType.IMPLEMENTED,
    activeEnvironmentId: "e",
    internalServiceName: "i",
    protocol: "http",
    extendedProtocol: "",
    specification: "",
  } as IntegrationSystem;
}

function ToolbarOutletShell({ children }: { children: React.ReactNode }) {
  const [toolbar, setToolbarNode] = useState<React.ReactNode>(null);
  const setToolbar = useCallback(
    (_owner: string, node: React.ReactNode) => setToolbarNode(node),
    [],
  );
  return (
    <ServiceParametersToolbarContext.Provider value={{ setToolbar }}>
      {children}
      <div data-testid="toolbar-outlet">{toolbar}</div>
    </ServiceParametersToolbarContext.Provider>
  );
}

describe("ServiceApiSpecsTab toolbar (groups)", () => {
  it("renders columns filter first, then export, then primary add group", async () => {
    render(
      <MemoryRouter
        initialEntries={["/services/systems/sys-1/specificationGroups"]}
      >
        <ServiceContext.Provider value={makeSystem()}>
          <ToolbarOutletShell>
            <Routes>
              <Route
                path="/services/systems/:systemId/specificationGroups"
                element={<ServiceApiSpecsTab />}
              />
            </Routes>
          </ToolbarOutletShell>
        </ServiceContext.Provider>
      </MemoryRouter>,
    );

    await waitFor(() => {
      expect(
        within(screen.getByTestId("toolbar-outlet")).getByTestId(
          "api-specs-groups-toolbar",
        ),
      ).toBeInTheDocument();
    });
    const toolbar = within(screen.getByTestId("toolbar-outlet")).getByTestId(
      "api-specs-groups-toolbar",
    );
    const buttons = within(toolbar).getAllByRole("button");
    expect(buttons[0]).toHaveAttribute("data-testid", "mock-columns-filter");
    expect(buttons[1]).toHaveAttribute(
      "data-testid",
      "api-specs-action-export-service",
    );
    expect(buttons[2]).toHaveAttribute("data-testid", "api-specs-add-group");
    expect(buttons[2]).toHaveAttribute("data-button-type", "primary");
    expect(buttons[2]).toHaveTextContent("Add API Group");
  });

  it("places the primary Add API Version last in the specifications toolbar", async () => {
    render(
      <MemoryRouter
        initialEntries={[
          "/services/systems/sys-1/specificationGroups/group-1/specifications",
        ]}
      >
        <ServiceContext.Provider value={makeSystem()}>
          <ToolbarOutletShell>
            <Routes>
              <Route
                path="/services/systems/:systemId/specificationGroups/:groupId/specifications"
                element={<ServiceApiSpecsTab />}
              />
            </Routes>
          </ToolbarOutletShell>
        </ServiceContext.Provider>
      </MemoryRouter>,
    );

    const toolbar = await waitFor(() =>
      within(screen.getByTestId("toolbar-outlet")).getByTestId(
        "api-specs-specifications-toolbar",
      ),
    );

    const buttons = within(toolbar).getAllByRole("button");
    expect(buttons.map((button) => button.getAttribute("data-testid"))).toEqual(
      [
        "api-specs-action-export-selected-api-versions",
        "mock-columns-filter",
        "api-specs-add-specification",
      ],
    );
    expect(buttons[2]).toHaveTextContent("Add API Version");
    expect(buttons[2]).toHaveAttribute("data-button-type", "primary");
  });

  it("passes an implemented service type to the add-group dialog after the service loads", async () => {
    const { rerender } = render(
      <MemoryRouter
        initialEntries={["/services/systems/sys-1/specificationGroups"]}
      >
        <ServiceContext.Provider value={null}>
          <ToolbarOutletShell>
            <Routes>
              <Route
                path="/services/systems/:systemId/specificationGroups"
                element={<ServiceApiSpecsTab />}
              />
            </Routes>
          </ToolbarOutletShell>
        </ServiceContext.Provider>
      </MemoryRouter>,
    );

    const addGroup = () =>
      within(screen.getByTestId("toolbar-outlet")).getByTestId(
        "api-specs-add-group",
      );

    await waitFor(() => expect(addGroup()).toBeInTheDocument());

    rerender(
      <MemoryRouter
        initialEntries={["/services/systems/sys-1/specificationGroups"]}
      >
        <ServiceContext.Provider value={makeSystem()}>
          <ToolbarOutletShell>
            <Routes>
              <Route
                path="/services/systems/:systemId/specificationGroups"
                element={<ServiceApiSpecsTab />}
              />
            </Routes>
          </ToolbarOutletShell>
        </ServiceContext.Provider>
      </MemoryRouter>,
    );

    fireEvent.click(addGroup());

    expect(mockShowModal).toHaveBeenCalledTimes(1);
    const [modal] = mockShowModal.mock.calls[0] as [
      { component: React.ReactElement<{ isImplementedService?: boolean }> },
    ];
    expect(modal.component.props.isImplementedService).toBe(true);
  });
});

describe("API group and version actions", () => {
  const groupsPath = "/services/systems/sys-1/specificationGroups";
  const versionsPath = `${groupsPath}/group-1/specifications`;
  const orders: Specification = {
    id: "orders-1",
    name: "Orders",
    version: "1.0.0",
    source: "Imported",
    specificationGroupId: "group-1",
    systemId: "sys-1",
  };

  function openTab(path: string) {
    render(
      <App>
        <AntdAppBridge />
        <UserPermissionsContext.Provider
          value={{
            specificationGroup: ["delete"],
            specification: ["delete", "execute"],
          }}
        >
          <MemoryRouter initialEntries={[path]}>
            <ServiceContext.Provider value={makeSystem()}>
              <ToolbarOutletShell>
                <Routes>
                  <Route
                    path="/services/systems/:systemId/specificationGroups"
                    element={<ServiceApiSpecsTab />}
                  />
                  <Route
                    path="/services/systems/:systemId/specificationGroups/:groupId/specifications"
                    element={<ServiceApiSpecsTab />}
                  />
                </Routes>
              </ToolbarOutletShell>
            </ServiceContext.Provider>
          </MemoryRouter>
        </UserPermissionsContext.Provider>
      </App>,
    );
  }

  async function confirmAction(name: string, confirmation: string) {
    fireEvent.click(await screen.findByTestId("services-row-actions"));
    fireEvent.click(await screen.findByRole("menuitem", { name }));
    const dialog = await screen.findByRole("dialog", { name: confirmation });
    fireEvent.click(within(dialog).getByRole("button", { name }));
  }

  it("exports the current selection when the number of selected versions stays the same", async () => {
    jest
      .mocked(api.getSpecificationModel)
      .mockResolvedValueOnce([
        orders,
        { ...orders, id: "orders-2", name: "Second" },
      ]);
    openTab(versionsPath);
    fireEvent.click(
      await screen.findByRole("button", { name: "Select Orders" }),
    );
    fireEvent.click(screen.getByRole("button", { name: "Select Second" }));
    fireEvent.click(
      screen.getByTestId("api-specs-action-export-selected-api-versions"),
    );
    expect(api.exportSpecifications).toHaveBeenLastCalledWith(
      ["orders-2"],
      ["group-1"],
    );
  });

  it.each([false, true])(
    "refreshes the group tree on return with isVsCode=%s",
    async (extension) => {
      Object.assign(host, { isVsCode: extension });
      const group = {
        id: "group-1",
        name: "Original",
        systemId: "sys-1",
        synchronization: false,
        specifications: [orders],
      };
      jest
        .mocked(api.getApiSpecifications)
        .mockResolvedValueOnce([group])
        .mockResolvedValueOnce([{ ...group, name: "Updated" }]);
      if (!extension)
        jest.mocked(api.getSpecificationModel).mockResolvedValueOnce([orders]);
      try {
        openTab(versionsPath);
        await screen.findByText("Orders");
        fireEvent.click(screen.getByRole("button", { name: "To API Groups" }));
        expect(await screen.findByText("Updated")).toBeVisible();
      } finally {
        Object.assign(host, { isVsCode: false });
        jest.mocked(api.getApiSpecifications).mockReset().mockResolvedValue([]);
      }
    },
  );

  it("deletes the API group after confirmation", async () => {
    jest.mocked(api.getApiSpecifications).mockResolvedValueOnce([
      {
        id: "group-1",
        name: "Orders",
        systemId: "sys-1",
        synchronization: false,
        specifications: [],
      },
    ]);
    openTab(groupsPath);

    await confirmAction(
      "Delete",
      "Are you sure you want to permanently delete this API group?",
    );

    expect(await screen.findByText("API group deleted")).toBeVisible();
    expect(api.deleteSpecificationGroup).toHaveBeenCalledWith("group-1");
    expect(screen.queryByText("Orders")).not.toBeInTheDocument();
  });

  it("deprecates the API version after confirmation", async () => {
    jest
      .mocked(api.getSpecificationModel)
      .mockResolvedValueOnce([orders])
      .mockResolvedValueOnce([{ ...orders, deprecated: true }]);
    openTab(versionsPath);

    await confirmAction("Deprecate", "Deprecate this API version?");

    expect(await screen.findByText("API version deprecated")).toBeVisible();
    expect(api.deprecateModel).toHaveBeenCalledWith(orders.id);
  });

  it("deletes a deprecated API version", async () => {
    jest
      .mocked(api.getSpecificationModel)
      .mockResolvedValueOnce([{ ...orders, deprecated: true }]);
    openTab(versionsPath);

    await confirmAction("Delete", "Delete this API version?");

    expect(await screen.findByText("API version deleted")).toBeVisible();
    expect(api.deleteSpecificationModel).toHaveBeenCalledWith(orders.id);
    expect(screen.queryByText("Orders")).not.toBeInTheDocument();
  });

  it("asks the user to select API versions before exporting", async () => {
    jest.mocked(api.exportSpecifications).mockClear();
    openTab(versionsPath);

    fireEvent.click(
      await screen.findByTestId(
        "api-specs-action-export-selected-api-versions",
      ),
    );

    expect(
      await screen.findByText("There are no selected API versions yet"),
    ).toBeVisible();
    expect(api.exportSpecifications).not.toHaveBeenCalled();
  });
});
