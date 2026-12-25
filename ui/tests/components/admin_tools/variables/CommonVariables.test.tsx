/**
 * @jest-environment jsdom
 */
import { describe, it, expect, jest, beforeEach } from "@jest/globals";
import "@testing-library/jest-dom";
import {
  render,
  screen,
  waitFor,
  fireEvent,
  within,
} from "@testing-library/react";

// --- API ---
const mockApi = {
  getCommonVariables: jest.fn<
    () => Promise<{
      success: boolean;
      data: { key: string; value: string }[];
    }>
  >(),
  createCommonVariable:
    jest.fn<(v: unknown) => Promise<{ success: boolean }>>(),
  updateCommonVariable:
    jest.fn<(v: unknown) => Promise<{ success: boolean }>>(),
  deleteCommonVariables: jest.fn<(keys: string[]) => Promise<boolean>>(),
  exportVariables: jest.fn<(keys: string[], flag: boolean) => Promise<Blob>>(),
};
jest.mock("../../../../src/api/api", () => ({ api: mockApi }));

const mockConfirmAndRun = jest.fn<
  (opts: {
    title: unknown;
    content?: unknown;
    onOk: () => void | Promise<void>;
  }) => void
>(({ onOk }) => {
  void onOk();
});
jest.mock("../../../../src/misc/confirm-utils", () => ({
  confirmAndRun: mockConfirmAndRun,
}));

// --- antd (real, but with a lightweight Table) ---
jest.mock("antd", () =>
  require("tests/helpers/antdMockWithLightweightTable").antdMockWithLightweightTable(),
);

// --- child components ---
jest.mock(
  "../../../../src/components/admin_tools/variables/ImportVariablesModal",
  () => ({
    __esModule: true,
    default: () => <div data-testid="import-variables-modal" />,
  }),
);

jest.mock("../../../../src/icons/IconProvider", () => ({
  OverridableIcon: ({ name }: { name: string }) => (
    <span data-testid={`icon-${name}`} />
  ),
}));

jest.mock("../../../../src/permissions/ProtectedButton", () => ({
  ProtectedButton: ({
    buttonProps,
    tooltipProps,
  }: {
    buttonProps: Record<string, unknown>;
    tooltipProps: { title?: unknown };
  }) => {
    const {
      iconName: _icon,
      icon: _iconNode,
      loading: _loading,
      ...rest
    } = buttonProps;
    return (
      <button
        type="button"
        data-testid={String(tooltipProps.title)}
        {...rest}
      />
    );
  },
}));

// --- hooks / context ---
const mockNotificationService = {
  requestFailed: jest.fn(),
  info: jest.fn(),
  error: jest.fn(),
};
jest.mock("../../../../src/hooks/useNotificationService", () => ({
  useNotificationService: () => mockNotificationService,
}));

jest.mock("../../../../src/permissions/usePermissions", () => ({
  usePermissions: () => ({
    commonVariable: ["create", "read", "update", "delete", "import", "export"],
  }),
}));

jest.mock("../../../../src/permissions/funcs", () => ({
  hasPermissions: () => true,
}));

jest.mock("antd/es/input/TextArea", () => require("antd").Input.TextArea);
import { Modals } from "../../../../src/Modals";

jest.mock("../../../../src/misc/download-utils", () => ({
  downloadFile: jest.fn(),
}));

import { CommonVariables } from "../../../../src/components/admin_tools/variables/CommonVariables";

async function selectAlpha() {
  const key = await screen.findByText("ALPHA");
  fireEvent.click(within(key.closest("tr")!).getByRole("checkbox"));
}

describe("CommonVariables", () => {
  beforeEach(() => {
    mockApi.getCommonVariables.mockResolvedValue({
      success: true,
      data: [
        { key: "ALPHA", value: "one" },
        { key: "BETA", value: "two" },
      ],
    });
    mockApi.createCommonVariable.mockResolvedValue({ success: true });
    mockApi.updateCommonVariable.mockResolvedValue({ success: true });
    mockApi.deleteCommonVariables.mockResolvedValue(true);
    mockApi.exportVariables.mockResolvedValue(new Blob(["x"]));
  });

  it("should render the header and variable rows when the API returns variables", async () => {
    render(<CommonVariables />, { wrapper: Modals });

    expect(screen.getByText("Common Variables")).toBeInTheDocument();

    await screen.findByText("ALPHA");
    expect(screen.getByText("BETA")).toBeInTheDocument();
    expect(mockApi.getCommonVariables).toHaveBeenCalledTimes(1);
  });

  function submitVariable(key: string, value: string) {
    fireEvent.click(screen.getByRole("button", { name: "Add Variable" }));
    fireEvent.change(screen.getByLabelText("Name"), {
      target: { value: key },
    });
    fireEvent.change(screen.getByLabelText("Value"), {
      target: { value },
    });
    fireEvent.click(screen.getByRole("button", { name: "Add" }));
  }

  async function addVariable(key: string, value: string) {
    submitVariable(key, value);
    await screen.findByText(value);
  }

  it("keeps the common variable for retry after a failed create", async () => {
    mockApi.createCommonVariable.mockResolvedValueOnce({ success: false });
    render(<CommonVariables />, { wrapper: Modals });
    await screen.findByText("ALPHA");
    submitVariable("zone", "west");

    await waitFor(() =>
      expect(mockNotificationService.requestFailed).toHaveBeenCalledTimes(1),
    );
    expect(screen.getByLabelText("Name")).toHaveValue("zone");
    expect(screen.getByLabelText("Value")).toHaveValue("west");
    expect(screen.queryByText("zone")).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole("button", { name: "Add" }));
    await screen.findByText("zone");
    expect(mockApi.createCommonVariable).toHaveBeenNthCalledWith(2, {
      key: "zone",
      value: "west",
    });
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
  });

  it("shows new variables first until the user refreshes", async () => {
    render(<CommonVariables />, { wrapper: Modals });
    await screen.findByText("ALPHA");
    await addVariable("api-url", "https://example.org");
    expect(mockApi.createCommonVariable).toHaveBeenCalledWith({
      key: "api-url",
      value: "https://example.org",
    });
    expect(mockNotificationService.info).toHaveBeenCalledWith("Variable added");
    await addVariable("zone", "west");
    expect(
      screen
        .getAllByText(/^(zone|api-url|ALPHA|BETA)$/)
        .map((node) => node.textContent),
    ).toEqual(["zone", "api-url", "ALPHA", "BETA"]);
    expect(mockApi.getCommonVariables).toHaveBeenCalledTimes(1);

    fireEvent.click(screen.getByRole("button", { name: "Refresh" }));
    await waitFor(() =>
      expect(screen.queryByText("zone")).not.toBeInTheDocument(),
    );
    expect(mockApi.getCommonVariables).toHaveBeenCalledTimes(2);
  });

  it("replaces an existing key when added again", async () => {
    render(<CommonVariables />, { wrapper: Modals });
    await screen.findByText("ALPHA");
    await addVariable("zone", "west");
    await addVariable("zone", "east");
    expect(screen.getAllByText("zone")).toHaveLength(1);
    expect(screen.queryByText("west")).not.toBeInTheDocument();
  });

  it("updates the value without moving the row", async () => {
    render(<CommonVariables />, { wrapper: Modals });
    fireEvent.click(await screen.findByText("two"));
    const input = within(screen.getByText("BETA").closest("tr")!).getByRole(
      "textbox",
    );
    fireEvent.change(input, { target: { value: "edited" } });
    fireEvent.blur(input);
    await screen.findByText("edited");
    expect(
      screen.getAllByText(/^(one|edited)$/).map((node) => node.textContent),
    ).toEqual(["one", "edited"]);
    expect(mockApi.getCommonVariables).toHaveBeenCalledTimes(1);
  });

  it("removes a deleted row from the table and selection", async () => {
    render(<CommonVariables />, { wrapper: Modals });
    await selectAlpha();
    fireEvent.click(
      within(screen.getByText("ALPHA").closest("tr")!).getByTestId(
        "icon-delete",
      ),
    );
    await waitFor(() =>
      expect(screen.queryByText("ALPHA")).not.toBeInTheDocument(),
    );
    expect(screen.getByTestId("Delete selected variables")).toBeDisabled();
    expect(mockApi.getCommonVariables).toHaveBeenCalledTimes(1);
  });

  it("keeps the edited value when the update fails", async () => {
    mockApi.updateCommonVariable.mockResolvedValueOnce({ success: false });
    render(<CommonVariables />, { wrapper: Modals });
    fireEvent.click(await screen.findByText("one"));
    const row = within(screen.getByText("ALPHA").closest("tr")!);
    const input = row.getByRole("textbox");
    fireEvent.change(input, { target: { value: "edited" } });
    fireEvent.blur(input);

    await waitFor(() =>
      expect(mockNotificationService.requestFailed).toHaveBeenCalled(),
    );
    expect(row.getByRole("textbox")).toHaveValue("edited");
    expect(input).toBeEnabled();
  });

  it("should confirm and delete selected variables when the delete action is triggered", async () => {
    render(<CommonVariables />, { wrapper: Modals });

    await selectAlpha();

    fireEvent.click(screen.getByTestId("Delete selected variables"));

    expect(mockConfirmAndRun).toHaveBeenCalledTimes(1);
    expect(mockConfirmAndRun).toHaveBeenCalledWith(
      expect.objectContaining({
        title: expect.stringContaining("Delete 1 selected variable"),
        onOk: expect.any(Function),
      }),
    );

    await waitFor(() =>
      expect(mockApi.deleteCommonVariables).toHaveBeenCalledWith(["ALPHA"]),
    );
    await waitFor(() =>
      expect(mockNotificationService.info).toHaveBeenCalledWith(
        "Deleted selected variables",
      ),
    );
    expect(screen.queryByText("ALPHA")).not.toBeInTheDocument();
    expect(screen.getByText("BETA")).toBeInTheDocument();
    expect(mockApi.getCommonVariables).toHaveBeenCalledTimes(1);
  });

  it("should report success when the export succeeds", async () => {
    render(<CommonVariables />, { wrapper: Modals });
    await selectAlpha();
    fireEvent.click(screen.getByTestId("Export selected variables"));

    await waitFor(() =>
      expect(mockNotificationService.info).toHaveBeenCalledWith("Exported"),
    );
    expect(mockNotificationService.requestFailed).not.toHaveBeenCalled();
  });

  it("should report only the failure when the export fails", async () => {
    mockApi.exportVariables.mockRejectedValue(new Error("404"));
    render(<CommonVariables />, { wrapper: Modals });
    await selectAlpha();
    fireEvent.click(screen.getByTestId("Export selected variables"));

    await waitFor(() =>
      expect(mockNotificationService.requestFailed).toHaveBeenCalledWith(
        "Failed to export variables",
        expect.any(Error),
      ),
    );
    expect(mockNotificationService.info).not.toHaveBeenCalled();
  });
});
