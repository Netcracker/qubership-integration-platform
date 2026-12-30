/**
 * @jest-environment jsdom
 */

Object.defineProperty(window, "matchMedia", {
  writable: true,
  value: jest.fn().mockImplementation((query: string) => ({
    matches: false,
    media: query,
    onchange: null,
    addListener: jest.fn(),
    removeListener: jest.fn(),
    addEventListener: jest.fn(),
    removeEventListener: jest.fn(),
    dispatchEvent: jest.fn(),
  })),
});

globalThis.ResizeObserver = class ResizeObserver {
  observe(): void {}
  unobserve(): void {}
  disconnect(): void {}
};

import React from "react";
import { describe, it, expect, beforeEach, afterEach } from "@jest/globals";
import {
  render,
  fireEvent,
  waitFor,
  screen,
  act,
} from "@testing-library/react";
import "@testing-library/jest-dom";
import { IntegrationSystemType } from "../../src/api/apiTypes";
import type { IntegrationSystem } from "../../src/api/apiTypes";
import type { EntityFilterModel } from "../../src/components/table/filter/filterTypes";

const mockGetServices = jest.fn<Promise<IntegrationSystem[]>, unknown[]>();
const mockFilterSystems = jest.fn<Promise<IntegrationSystem[]>, unknown[]>();
const mockSearchSystems = jest.fn<Promise<IntegrationSystem[]>, unknown[]>();
const mockGetApiSpecifications = jest.fn();
const mockUpdateService = jest.fn();
const mockRequestFailed = jest.fn();
const mockNotificationService = {
  requestFailed: mockRequestFailed,
  info: jest.fn(),
  warning: jest.fn(),
  errorWithDetails: jest.fn(),
};
const mockIsAutodiscoveryInProgress = jest.fn<Promise<number>, unknown[]>();
const mockGetAutodiscoveryResult = jest.fn();
const mockRunServiceDiscovery = jest.fn();
const mockShowModal = jest.fn();
const mockNavigate = jest.fn();
let mockCapturedEnsureLoaded:
  | ((record: unknown) => Promise<React.Key[]>)
  | undefined;
let mockCapturedOnUpdateLabels:
  | ((record: unknown, labels: string[]) => Promise<void>)
  | undefined;
let mockLatestDataSource: IntegrationSystem[] = [];

let mockFilters: EntityFilterModel[] = [];

jest.mock("../../src/api/api", () => ({
  api: {
    getServices: (...args: unknown[]) => mockGetServices(...args),
    filterServices: (...args: unknown[]) => mockFilterSystems(...args),
    searchServices: (...args: unknown[]) => mockSearchSystems(...args),
    getApiSpecifications: (...args: unknown[]) =>
      mockGetApiSpecifications(...args),
    exportServices: jest.fn().mockResolvedValue(new File([], "test")),
    exportContextServices: jest.fn().mockResolvedValue(new File([], "test")),
    updateService: (...args: unknown[]) => mockUpdateService(...args),
    updateApiSpecificationGroup: jest.fn(),
    updateSpecificationModel: jest.fn(),
    isAutodiscoveryInProgress: (...args: unknown[]) =>
      mockIsAutodiscoveryInProgress(...args),
    getAutodiscoveryResult: (...args: unknown[]) =>
      mockGetAutodiscoveryResult(...args),
    runServiceDiscovery: (...args: unknown[]) =>
      mockRunServiceDiscovery(...args),
  },
}));

jest.mock("../../src/Modals", () => ({
  useModalsContext: () => ({
    showModal: mockShowModal,
  }),
}));

jest.mock("react-router-dom", () => ({
  useNavigate: () => mockNavigate,
  useParams: () => ({}),
}));

jest.mock("../../src/hooks/useNotificationService", () => ({
  useNotificationService: () => mockNotificationService,
}));

jest.mock("../../src/hooks/useServiceFilter", () => ({
  useServiceFilters: () => ({
    filters: mockFilters,
    filterButton: <button data-testid="service-filter-button">Filter</button>,
    resetFilters: jest.fn(),
  }),
}));

jest.mock("../../src/icons/IconProvider.tsx", () => ({
  OverridableIcon: ({ name }: { name: string }) => (
    <span data-testid={`icon-${name}`} />
  ),
}));

// Mock CSS modules
jest.mock("../../src/components/services/Services.module.css", () => ({}), {
  virtual: true,
});

// Mock components that import CSS
jest.mock("../../src/components/table/useTableRowExpandCollapse", () => {
  const actual = jest.requireActual(
    "../../src/components/table/useTableRowExpandCollapse",
  );
  return {
    ...actual,
    useTableRowExpandCollapse: (opts: {
      getSubtreeIds: (record: unknown) => React.Key[];
      ensureLoaded?: (record: unknown) => Promise<React.Key[]>;
    }) => {
      mockCapturedEnsureLoaded = opts.ensureLoaded;
      return actual.useTableRowExpandCollapse(opts);
    },
  };
});

jest.mock("../../src/components/services/ServicesTreeTable", () => ({
  useServicesTreeTable: (options: {
    dataSource: IntegrationSystem[];
    onUpdateLabels: (record: unknown, labels: string[]) => Promise<void>;
  }) => {
    mockLatestDataSource = options.dataSource;
    mockCapturedOnUpdateLabels = options.onUpdateLabels;
    return {
      tableElement: <table data-testid="services-table" />,
      FilterButton: () => (
        <button data-testid="columns-filter-button">Columns</button>
      ),
    };
  },
  allServicesTreeTableColumns: [{ key: "name" }, { key: "protocol" }],
  getActionsColumn: () => ({ key: "actions" }),
  getServiceActions: () => [],
  isSpecification: (r: unknown) =>
    !!(
      (r as { specificationGroupId?: string })?.specificationGroupId &&
      "version" in (r as object) &&
      "source" in (r as object)
    ),
  isSpecificationGroup: (r: unknown) =>
    !!(
      (r as { systemId?: string })?.systemId &&
      "synchronization" in (r as object)
    ),
  isIntegrationSystem: (r: unknown) =>
    !!(r as { type?: string })?.type &&
    (r as { type: string }).type !== "CONTEXT",
  isContextSystem: (r: unknown) => (r as { type?: string })?.type === "CONTEXT",
}));

jest.mock("../../src/components/services/modals/CreateServiceModal", () => ({
  CreateServiceModal: () => <div data-testid="create-modal" />,
}));

jest.mock("../../src/components/services/modals/ImportServicesModal", () => ({
  __esModule: true,
  default: () => <div data-testid="import-modal" />,
}));

jest.mock("../../src/misc/download-utils", () => ({
  downloadFile: jest.fn(),
}));

jest.mock("../../src/components/services/utils.tsx", () => ({
  prepareFile: jest.fn(),
}));

jest.mock("../../src/misc/error-utils", () => ({
  getErrorMessage: (_e: unknown, msg: string) => msg,
}));

jest.mock("../../src/hooks/useResizeHeigth.tsx", () => ({
  useResizeHeight: () => [jest.fn(), 520],
}));

jest.mock("../../src/permissions/Require.tsx", () => ({
  Require: ({ children }: { children?: React.ReactNode }) => <>{children}</>,
}));

jest.mock("../../src/permissions/ProtectedButton.tsx", () => ({
  ProtectedButton: ({
    buttonProps,
    tooltipProps,
  }: {
    buttonProps: Record<string, unknown> & { onClick?: () => void };
    tooltipProps: { title: string };
  }) => {
    const { iconName: _i, icon: _n, loading: _l, ...rest } = buttonProps;
    return (
      <button
        type="button"
        data-testid={`svc-action-${String(tooltipProps.title).replace(/\s+/g, "-").toLowerCase()}`}
        {...rest}
      />
    );
  },
}));

import { message } from "antd";
import { ServicesList } from "../../src/components/services/ServicesList.tsx";

const makeService = (
  id: string,
  name: string,
  type: IntegrationSystemType,
): IntegrationSystem =>
  ({
    id,
    name,
    type,
    description: "",
    labels: [],
  }) as unknown as IntegrationSystem;

describe("ServicesListPage", () => {
  let messageInfoSpy: jest.SpyInstance;

  beforeEach(() => {
    jest.clearAllMocks();
    jest.useFakeTimers();
    mockCapturedEnsureLoaded = undefined;
    mockCapturedOnUpdateLabels = undefined;
    mockLatestDataSource = [];
    mockUpdateService.mockReset();
    mockGetApiSpecifications.mockResolvedValue([]);
    messageInfoSpy = jest
      .spyOn(message, "info")
      .mockImplementation((() => {}) as never);
    mockGetServices.mockResolvedValue([
      makeService("1", "Service A", IntegrationSystemType.EXTERNAL),
      makeService("2", "Service B", IntegrationSystemType.EXTERNAL),
    ]);
    mockFilterSystems.mockResolvedValue([]);
    mockSearchSystems.mockResolvedValue([]);
    mockIsAutodiscoveryInProgress.mockResolvedValue(100);
    mockGetAutodiscoveryResult.mockResolvedValue({
      discoveredSystemIds: [],
      updatedSystemsIds: [],
      discoveredGroupIds: [],
      discoveredSpecificationIds: [],
      errorMessages: [],
    });
    mockRunServiceDiscovery.mockResolvedValue(undefined);
  });

  afterEach(() => {
    jest.useRealTimers();
    mockFilters = [];
    messageInfoSpy.mockRestore();
  });

  it("asks the systems endpoint for chain usage on initial load", async () => {
    jest.useRealTimers();
    render(<ServicesList tab="external" />);
    await waitFor(() => {
      expect(mockGetServices).toHaveBeenCalledWith("", false, true);
    });
    expect(mockFilterSystems).not.toHaveBeenCalled();
    expect(mockSearchSystems).not.toHaveBeenCalled();
  });

  it("renders search input and updates value when typing", () => {
    render(<ServicesList tab="external" />);
    const searchInput = screen.getByPlaceholderText("Search services...");
    expect(searchInput).toBeInTheDocument();
    fireEvent.change(searchInput, { target: { value: "test query" } });
    expect((searchInput as HTMLInputElement).value).toBe("test query");
  });

  it("renders page without errors", () => {
    render(<ServicesList tab="external" />);
    expect(screen.getByTestId("services-table")).toBeInTheDocument();
  });

  it("keeps saved labels and reports a separate refresh failure", async () => {
    jest.useRealTimers();
    const service = makeService(
      "svc-1",
      "Service 1",
      IntegrationSystemType.EXTERNAL,
    );
    service.chains = [{ id: "chain-1", name: "Chain 1", description: "" }];
    const updatedService = {
      ...service,
      chains: undefined,
      labels: [{ name: "saved-label", technical: false }],
    };
    const refreshError = new Error("refresh unavailable");
    mockGetServices.mockResolvedValueOnce([service]);
    mockUpdateService.mockResolvedValue(updatedService);

    render(<ServicesList tab="external" />);
    await waitFor(() => expect(mockGetServices).toHaveBeenCalledTimes(1));
    mockGetServices.mockRejectedValueOnce(refreshError);

    await act(async () => {
      await mockCapturedOnUpdateLabels!(service, ["saved-label"]);
    });

    expect(mockLatestDataSource[0].labels).toEqual([
      { name: "saved-label", technical: false },
    ]);
    expect(mockLatestDataSource[0].chains).toEqual(service.chains);
    expect(mockRequestFailed).toHaveBeenCalledWith(
      "Failed to refresh services",
      refreshError,
    );
  });

  it("updates search input value when typing", () => {
    render(<ServicesList tab="external" />);

    const searchInput = screen.getByPlaceholderText("Search services...");
    fireEvent.change(searchInput, { target: { value: "test query" } });

    expect((searchInput as HTMLInputElement).value).toBe("test query");
  });

  it("calls searchServices after user types and debounce passes", async () => {
    render(<ServicesList tab="external" />);
    const searchInput = screen.getByPlaceholderText("Search services...");
    fireEvent.change(searchInput, { target: { value: "my-service" } });

    jest.advanceTimersByTime(500);

    await waitFor(() => {
      expect(mockSearchSystems).toHaveBeenCalledWith("my-service", true);
    });
  });

  it("calls filterServices when filters are present", async () => {
    mockFilters = [{ column: "NAME", condition: "CONTAINS", value: "x" }];
    mockFilterSystems.mockResolvedValue([]);
    render(<ServicesList tab="external" />);

    await waitFor(() => {
      expect(mockFilterSystems).toHaveBeenCalledWith(mockFilters, true);
    });
  });

  it("calls getServices when tab is internal", async () => {
    jest.useRealTimers();
    mockGetServices.mockResolvedValue([
      makeService("3", "Service C", IntegrationSystemType.INTERNAL),
    ]);
    render(<ServicesList tab="internal" />);

    await waitFor(() => {
      expect(mockGetServices).toHaveBeenCalledWith("", false, true);
    });
  });

  it("shows External Services title when tab is external", async () => {
    jest.useRealTimers();
    render(<ServicesList tab="external" />);
    await waitFor(() => expect(mockGetServices).toHaveBeenCalled());
    expect(screen.getByText("External Services")).toBeInTheDocument();
  });

  it("shows Implemented Services title when tab is implemented", async () => {
    jest.useRealTimers();
    render(<ServicesList tab="implemented" />);
    await waitFor(() => expect(mockGetServices).toHaveBeenCalled());
    expect(screen.getByText("Implemented Services")).toBeInTheDocument();
  });

  it.each([
    { tab: "external" as const, title: "External Services" },
    { tab: "internal" as const, title: "Internal Services" },
    { tab: "implemented" as const, title: "Implemented Services" },
  ])("renders $title without a title icon", async ({ tab, title }) => {
    jest.useRealTimers();
    render(<ServicesList tab={tab} />);
    await waitFor(() => expect(mockGetServices).toHaveBeenCalled());

    const heading = screen.getByText(title, { selector: "h4" });
    expect(
      heading.querySelector('[data-testid^="icon-"]'),
    ).not.toBeInTheDocument();
  });

  it("should reload services when Refresh is clicked", async () => {
    jest.useRealTimers();
    render(<ServicesList tab="external" />);
    await waitFor(() => expect(mockGetServices).toHaveBeenCalledTimes(1));
    fireEvent.click(screen.getByTestId("svc-action-refresh"));
    await waitFor(() => expect(mockGetServices).toHaveBeenCalledTimes(2));
  });

  it("calls showModal when Upload services is clicked", async () => {
    jest.useRealTimers();
    render(<ServicesList tab="external" />);
    await waitFor(() => expect(mockGetServices).toHaveBeenCalled());
    fireEvent.click(screen.getByTestId("services-import"));
    expect(mockShowModal).toHaveBeenCalledWith(
      expect.objectContaining({
        component: expect.anything(),
      }),
    );
  });

  it("opens Create service modal when Create service is clicked", async () => {
    jest.useRealTimers();
    render(<ServicesList tab="external" />);
    await waitFor(() => expect(mockGetServices).toHaveBeenCalled());
    fireEvent.click(screen.getByTestId("services-create"));
    expect(mockShowModal).toHaveBeenCalledWith(
      expect.objectContaining({
        component: expect.anything(),
      }),
    );
  });

  it("shows message when Download selected with no selection", async () => {
    jest.useRealTimers();
    render(<ServicesList tab="external" />);
    await waitFor(() => expect(mockGetServices).toHaveBeenCalled());
    fireEvent.click(screen.getByTestId("services-export"));
    expect(messageInfoSpy).toHaveBeenCalledWith("No services selected");
  });

  describe("ensureServiceSubtreeLoaded", () => {
    const makeSpec = (id: string, groupId: string) =>
      ({
        id,
        name: `spec-${id}`,
        specificationGroupId: groupId,
        version: "v1",
        source: "openapi",
        systemId: "svc-1",
      }) as unknown as import("../../src/api/apiTypes").Specification;

    const makeGroup = (
      id: string,
      systemId: string,
      specifications: import("../../src/api/apiTypes").Specification[] = [],
    ) =>
      ({
        id,
        name: `group-${id}`,
        systemId,
        synchronization: false,
        specifications,
      }) as unknown as import("../../src/api/apiTypes").SpecificationGroup;

    const renderAndCaptureEnsureLoaded = async () => {
      jest.useRealTimers();
      render(<ServicesList tab="external" />);
      await waitFor(() => expect(mockGetServices).toHaveBeenCalled());
      await waitFor(() => expect(mockCapturedEnsureLoaded).toBeDefined());
      return mockCapturedEnsureLoaded!;
    };

    it("should return empty array when record is neither a system nor a group", async () => {
      const ensureLoaded = await renderAndCaptureEnsureLoaded();
      const spec = makeSpec("spec-1", "group-1");
      await expect(ensureLoaded(spec)).resolves.toEqual([]);
      expect(mockGetApiSpecifications).not.toHaveBeenCalled();
    });

    it("should fetch groups for an uncached service and return service, group and spec ids", async () => {
      const specA = makeSpec("spec-a", "group-a");
      const specB = makeSpec("spec-b", "group-b");
      const groupA = makeGroup("group-a", "svc-1", [specA]);
      const groupB = makeGroup("group-b", "svc-1", [specB]);
      mockGetApiSpecifications.mockResolvedValue([groupA, groupB]);

      const ensureLoaded = await renderAndCaptureEnsureLoaded();
      const service = makeService(
        "svc-1",
        "Service 1",
        IntegrationSystemType.EXTERNAL,
      );

      await expect(ensureLoaded(service)).resolves.toEqual([
        "svc-1",
        "group-a",
        "group-b",
        "spec-a",
        "spec-b",
      ]);
      expect(mockGetApiSpecifications).toHaveBeenCalledWith("svc-1");
    });

    it("should not refetch groups when the service subtree is already loaded", async () => {
      const specA = makeSpec("spec-a", "group-a");
      const groupA = makeGroup("group-a", "svc-1", [specA]);
      mockGetApiSpecifications.mockResolvedValue([groupA]);

      const ensureLoaded = await renderAndCaptureEnsureLoaded();
      const service = makeService(
        "svc-1",
        "Service 1",
        IntegrationSystemType.EXTERNAL,
      );

      let firstResult: React.Key[] | undefined;
      await act(async () => {
        firstResult = await ensureLoaded(service);
      });
      expect(firstResult).toEqual(["svc-1", "group-a", "spec-a"]);
      expect(mockGetApiSpecifications).toHaveBeenCalledTimes(1);

      // The component re-renders with the fetched groups cached; the fresh
      // callback must reuse them without another API call.
      await waitFor(() =>
        expect(mockCapturedEnsureLoaded).not.toBe(ensureLoaded),
      );
      const freshEnsureLoaded = mockCapturedEnsureLoaded!;
      let secondResult: React.Key[] | undefined;
      await act(async () => {
        secondResult = await freshEnsureLoaded(service);
      });
      expect(secondResult).toEqual(["svc-1", "group-a", "spec-a"]);
      expect(mockGetApiSpecifications).toHaveBeenCalledTimes(1);
    });

    it("should notify and return empty array when loading groups fails", async () => {
      mockGetApiSpecifications.mockRejectedValue(new Error("boom"));
      const ensureLoaded = await renderAndCaptureEnsureLoaded();
      const service = makeService(
        "svc-1",
        "Service 1",
        IntegrationSystemType.EXTERNAL,
      );

      await expect(ensureLoaded(service)).resolves.toEqual([]);
      expect(mockRequestFailed).toHaveBeenCalledWith(
        "Error loading specifications groups",
        expect.any(Error),
      );
    });

    it("should cache specs from the group record and return group and spec ids", async () => {
      const ensureLoaded = await renderAndCaptureEnsureLoaded();
      const specA = makeSpec("spec-a", "group-a");
      const specC = makeSpec("spec-c", "group-a");
      const group = makeGroup("group-a", "svc-1", [specA, specC]);

      let firstResult: React.Key[] | undefined;
      await act(async () => {
        firstResult = await ensureLoaded(group);
      });
      expect(firstResult).toEqual(["group-a", "spec-a", "spec-c"]);
      expect(mockGetApiSpecifications).not.toHaveBeenCalled();

      // The specs cached from the record are reused on the next call.
      await waitFor(() =>
        expect(mockCapturedEnsureLoaded).not.toBe(ensureLoaded),
      );
      const groupWithoutSpecs = makeGroup("group-a", "svc-1", []);
      let secondResult: React.Key[] | undefined;
      await act(async () => {
        secondResult = await mockCapturedEnsureLoaded!(groupWithoutSpecs);
      });
      expect(secondResult).toEqual(["group-a", "spec-a", "spec-c"]);
    });

    it("should return cached group subtree without touching the record specs", async () => {
      const ensureLoaded = await renderAndCaptureEnsureLoaded();
      const specA = makeSpec("spec-a", "group-a");
      const group = makeGroup("group-a", "svc-1", [specA]);

      let firstResult: React.Key[] | undefined;
      await act(async () => {
        firstResult = await ensureLoaded(group);
      });
      expect(firstResult).toEqual(["group-a", "spec-a"]);

      await waitFor(() =>
        expect(mockCapturedEnsureLoaded).not.toBe(ensureLoaded),
      );
      // Even when the record carries different specs, the cached ones win.
      const staleGroup = makeGroup("group-a", "svc-1", [
        makeSpec("spec-other", "group-a"),
      ]);
      let secondResult: React.Key[] | undefined;
      await act(async () => {
        secondResult = await mockCapturedEnsureLoaded!(staleGroup);
      });
      expect(secondResult).toEqual(["group-a", "spec-a"]);
    });
  });
});
