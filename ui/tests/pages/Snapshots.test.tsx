/**
 * @jest-environment jsdom
 *
 * Tests `Snapshots` page chain header toolbar via full page render (toolbar is inlined).
 */

import React from "react";
import { screen, waitFor, fireEvent, within } from "@testing-library/react";
import "@testing-library/jest-dom";
import type { Snapshot } from "../../src/api/apiTypes.ts";
import { api } from "../../src/api/api.ts";
import { ChainContext } from "../../src/pages/ChainPage.tsx";
import { Snapshots } from "../../src/pages/Snapshots.tsx";
import { renderPageWithChainHeader } from "../helpers/renderWithChainHeader.tsx";

const mockUseParams = jest.fn(() => ({ chainId: "chain-1" }));
const mockNavigate = jest.fn();
const chainRefreshMock = jest.fn().mockResolvedValue(undefined);
const mockConfirmAndRun = jest.fn();
const mockSnapshotRequestFailed = jest.fn();
const mockLabelSaveRejected = jest.fn();
const mockGetSnapshots = jest.spyOn(api, "getSnapshots");
const mockCreateSnapshot = jest.spyOn(api, "createSnapshot");
const mockRevertToSnapshot = jest.spyOn(api, "revertToSnapshot");

jest.mock("react-router", () => ({
  useParams: () => mockUseParams(),
  useNavigate: () => mockNavigate,
}));

jest.mock("../../src/api/api.ts", () => ({
  api: {
    getSnapshots: jest.fn(),
    createSnapshot: jest.fn(),
    deleteSnapshot: jest.fn(),
    deleteSnapshots: jest.fn(),
    updateSnapshot: jest.fn(),
    revertToSnapshot: jest.fn(),
    getSnapshotSequenceDiagram: jest.fn(),
  },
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

jest.mock("../../src/hooks/useNotificationService.tsx", () => {
  const notificationService = {
    requestFailed: (...args: unknown[]) => mockSnapshotRequestFailed(...args),
    errorWithDetails: jest.fn(),
    info: jest.fn(),
    warning: jest.fn(),
  };
  return {
    useNotificationService: () => notificationService,
  };
});

jest.mock("../../src/Modals.tsx", () => ({
  Modals: ({ children }: { children: React.ReactNode }) => children,
  useModalsContext: () => ({
    showModal: jest.fn(),
    closeModal: jest.fn(),
  }),
}));

jest.mock("../../src/components/table/TextColumnFilterDropdown.tsx", () => {
  const actual = jest.requireActual<
    typeof import("../../src/components/table/TextColumnFilterDropdown.tsx")
  >("../../src/components/table/TextColumnFilterDropdown.tsx");
  return {
    ...actual,
    TextColumnFilterDropdown: () => <div />,
  };
});

jest.mock(
  "../../src/components/table/TimestampColumnFilterDropdown.tsx",
  () => {
    const actual = jest.requireActual<
      typeof import("../../src/components/table/TimestampColumnFilterDropdown.tsx")
    >("../../src/components/table/TimestampColumnFilterDropdown.tsx");
    return {
      ...actual,
      TimestampColumnFilterDropdown: () => <div />,
    };
  },
);

jest.mock("../../src/permissions/Require.tsx", () => ({
  Require: ({ children }: { children: React.ReactNode }) => <>{children}</>,
}));

jest.mock("../../src/components/InlineEdit.tsx", () => ({
  InlineEdit: ({
    viewer,
    onSubmit,
  }: {
    viewer: React.ReactNode;
    onSubmit?: (values: { name: string }) => Promise<void>;
  }) => (
    <>
      {viewer}
      {onSubmit && (
        <button
          type="button"
          onClick={() => void onSubmit({ name: "renamed snapshot" })}
        >
          Edit snapshot name
        </button>
      )}
    </>
  ),
}));

jest.mock("../../src/components/table/TextValueEdit.tsx", () => ({
  TextValueEdit: () => <input data-testid="text-value-edit" />,
}));

jest.mock("../../src/components/table/LabelsEdit.tsx", () => ({
  LabelsEdit: ({ onSave }: { onSave: (labels: string[]) => Promise<void> }) => (
    <button
      type="button"
      onClick={async () => {
        try {
          await onSave(["updated"]);
        } catch (error) {
          mockLabelSaveRejected(error);
        }
      }}
    >
      Edit labels
    </button>
  ),
}));

jest.mock("../../src/components/labels/EntityLabels.tsx", () => ({
  EntityLabels: () => <span />,
}));

jest.mock("../../src/permissions/ProtectedDropdown.tsx", () => ({
  ProtectedDropdown: ({
    children,
    menu,
  }: {
    children: React.ReactNode;
    menu?: { items?: { key: string; label: string; onClick?: () => void }[] };
  }) => (
    <div data-testid="protected-dropdown">
      {menu?.items?.map((it) => (
        <button
          key={it.key}
          type="button"
          data-testid={`snapshot-action-${it.key}`}
          onClick={it.onClick}
        >
          {it.label}
        </button>
      ))}
      {children}
    </div>
  ),
}));

jest.mock("../../src/icons/IconProvider.tsx", () => ({
  OverridableIcon: ({ name }: { name: string }) => (
    <span data-testid={`icon-${name}`}>{name}</span>
  ),
}));

jest.mock("../../src/components/modal/SequenceDiagram.tsx", () => ({
  SequenceDiagram: () => <div data-testid="sequence-diagram-stub" />,
}));

jest.mock("../../src/components/modal/SnapshotXml.tsx", () => ({
  SnapshotXmlView: () => <div data-testid="snapshot-xml-stub" />,
}));

jest.mock("../../src/components/chains/diff/ChainDiffPopup.tsx", () => ({
  ChainDiffPopup: () => <div data-testid="chain-diff-popup-stub" />,
}));

jest.mock("../../src/misc/confirm-utils.tsx", () => ({
  confirmAndRun: (...args: unknown[]): void => {
    mockConfirmAndRun(...args);
  },
}));

function baseSnapshot(id: string, name: string): Snapshot {
  return {
    id,
    name,
    description: "",
    xmlDefinition: "",
    labels: [],
  };
}

function renderSnapshots() {
  return renderPageWithChainHeader(
    <ChainContext.Provider
      value={{
        chain: undefined,
        update: jest.fn().mockResolvedValue(undefined),
        refresh: chainRefreshMock,
      }}
    >
      <Snapshots />
    </ChainContext.Provider>,
  );
}

describe("Snapshots chain header toolbar", () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockUseParams.mockReturnValue({ chainId: "chain-1" });
    chainRefreshMock.mockResolvedValue(undefined);
    mockGetSnapshots.mockResolvedValue([]);
    mockCreateSnapshot.mockResolvedValue(baseSnapshot("new-snap", "new"));
    mockRevertToSnapshot.mockResolvedValue(baseSnapshot("rev", "reverted"));
    mockSnapshotRequestFailed.mockClear();
    mockLabelSaveRejected.mockClear();
  });

  test("propagates a label update failure to LabelsEdit", async () => {
    mockGetSnapshots.mockResolvedValue([
      baseSnapshot("snap-1", "snapshot one"),
    ]);
    const updateError = new Error("save failed");
    jest.mocked(api.updateSnapshot).mockRejectedValue(updateError);

    renderSnapshots();
    const row = await screen.findByRole("row", { name: /snapshot one/i });
    fireEvent.click(within(row).getByRole("button", { name: "Edit labels" }));

    await waitFor(() =>
      expect(api.updateSnapshot).toHaveBeenCalledWith(
        "snap-1",
        "snapshot one",
        [{ name: "updated", technical: false }],
      ),
    );
    expect(mockLabelSaveRejected).toHaveBeenCalledWith(updateError);
    expect(mockSnapshotRequestFailed).not.toHaveBeenCalled();
  });

  test("reports a snapshot name update failure", async () => {
    mockGetSnapshots.mockResolvedValue([
      baseSnapshot("snap-1", "snapshot one"),
    ]);
    const updateError = new Error("save failed");
    jest.mocked(api.updateSnapshot).mockRejectedValue(updateError);

    renderSnapshots();
    const row = await screen.findByRole("row", { name: /snapshot one/i });
    fireEvent.click(
      within(row).getByRole("button", { name: "Edit snapshot name" }),
    );

    await waitFor(() =>
      expect(mockSnapshotRequestFailed).toHaveBeenCalledWith(
        "Failed to update snapshot",
        updateError,
      ),
    );
  });

  test("registers header toolbar with search and Compare / Delete / Create", async () => {
    renderSnapshots();

    const slot = await waitFor(() => screen.getByTestId("chain-header-slot"));
    expect(
      within(slot).getByPlaceholderText("Search snapshots..."),
    ).toBeInTheDocument();
    expect(within(slot).getByTestId("snapshots-compare")).toBeInTheDocument();
    expect(
      within(slot).getByTestId("protected-btn-delete-selected-snapshots"),
    ).toBeInTheDocument();
    expect(within(slot).getByTestId("snapshots-create")).toBeInTheDocument();
  });

  test("Create snapshot calls api.createSnapshot", async () => {
    renderSnapshots();

    const slot = await waitFor(() => screen.getByTestId("chain-header-slot"));
    fireEvent.click(within(slot).getByTestId("snapshots-create"));

    await waitFor(() => {
      expect(mockCreateSnapshot).toHaveBeenCalledWith("chain-1");
    });
    await waitFor(() => {
      expect(chainRefreshMock).toHaveBeenCalled();
    });
  });

  test("Revert to snapshot confirms, calls api, refresh, and navigates to graph", async () => {
    mockConfirmAndRun.mockImplementation(
      ({ onOk }: { onOk: () => void | Promise<void> }) => {
        void onOk();
      },
    );
    mockGetSnapshots.mockResolvedValue([baseSnapshot("snap-rev", "snap-rev")]);

    renderSnapshots();

    await waitFor(() => {
      expect(screen.getByText("snap-rev")).toBeInTheDocument();
    });

    const row = screen.getByRole("row", { name: /snap-rev/i });
    fireEvent.click(within(row).getByTestId("snapshot-action-revert"));

    await waitFor(() => {
      expect(mockConfirmAndRun).toHaveBeenCalled();
    });
    await waitFor(() => {
      expect(mockRevertToSnapshot).toHaveBeenCalledWith("chain-1", "snap-rev");
    });
    await waitFor(() => {
      expect(chainRefreshMock).toHaveBeenCalled();
    });
    expect(mockNavigate).toHaveBeenCalledWith("/chains/chain-1/graph");
  });

  test("Compare disabled unless exactly two rows selected", async () => {
    mockGetSnapshots.mockResolvedValue([
      baseSnapshot("a", "snap-a"),
      baseSnapshot("b", "snap-b"),
    ]);

    renderSnapshots();

    await waitFor(() => {
      expect(screen.getByText("snap-a")).toBeInTheDocument();
    });

    const slot = await waitFor(() => screen.getByTestId("chain-header-slot"));
    const compareBtn = within(slot).getByTestId("snapshots-compare");
    expect(compareBtn).toBeDisabled();

    const rowA = screen.getByRole("row", { name: /snap-a/i });
    fireEvent.click(within(rowA).getByRole("checkbox"));

    await waitFor(() => {
      expect(
        within(screen.getByTestId("chain-header-slot")).getByTestId(
          "snapshots-compare",
        ),
      ).toBeDisabled();
    });

    const rowB = screen.getByRole("row", { name: /snap-b/i });
    fireEvent.click(within(rowB).getByRole("checkbox"));

    await waitFor(() => {
      expect(
        within(screen.getByTestId("chain-header-slot")).getByTestId(
          "snapshots-compare",
        ),
      ).not.toBeDisabled();
    });
  });

  test("Delete disabled when no rows selected", async () => {
    mockGetSnapshots.mockResolvedValue([baseSnapshot("x", "snap-x")]);

    renderSnapshots();

    await waitFor(() => {
      expect(screen.getByText("snap-x")).toBeInTheDocument();
    });

    const slot = await waitFor(() => screen.getByTestId("chain-header-slot"));
    expect(
      within(slot).getByTestId("protected-btn-delete-selected-snapshots"),
    ).toBeDisabled();
  });

  test("table scroll includes empty y when filtered snapshots exist", async () => {
    mockGetSnapshots.mockResolvedValue([baseSnapshot("s1", "snap-one")]);

    renderSnapshots();

    await waitFor(() => {
      expect(screen.getByText("snap-one")).toBeInTheDocument();
    });

    await waitFor(() => {
      const raw = document
        .querySelector(".flex-table")
        ?.getAttribute("data-scroll");
      expect(raw).toBeTruthy();
      const scroll = JSON.parse(raw!) as { x: number; y?: string };
      expect(scroll.y).toBe("");
    });
  });

  test("table scroll omits y when search filters out all snapshots", async () => {
    mockGetSnapshots.mockResolvedValue([baseSnapshot("s1", "snap-one")]);

    renderSnapshots();

    await waitFor(() => {
      expect(screen.getByText("snap-one")).toBeInTheDocument();
    });

    const slot = screen.getByTestId("chain-header-slot");
    fireEvent.change(within(slot).getByPlaceholderText("Search snapshots..."), {
      target: { value: "__no_match__" },
    });

    await waitFor(() => {
      const raw = document
        .querySelector(".flex-table")
        ?.getAttribute("data-scroll");
      expect(raw).toBeTruthy();
      const scroll = JSON.parse(raw!) as { x: number; y?: string };
      expect("y" in scroll).toBe(false);
    });
  });
});
