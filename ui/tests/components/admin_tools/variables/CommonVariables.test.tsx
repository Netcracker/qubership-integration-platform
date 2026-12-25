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

  it("should create a common variable and reload the list when submitted", async () => {
    render(<CommonVariables />, { wrapper: Modals });
    await screen.findByText("ALPHA");
    fireEvent.click(screen.getByRole("button", { name: "Add Variable" }));
    fireEvent.change(screen.getByLabelText("Name"), {
      target: { value: "api-url" },
    });
    fireEvent.change(screen.getByLabelText("Value"), {
      target: { value: "https://example.org" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Add" }));

    await waitFor(() =>
      expect(mockApi.getCommonVariables).toHaveBeenCalledTimes(2),
    );
    expect(mockApi.createCommonVariable).toHaveBeenCalledWith({
      key: "api-url",
      value: "https://example.org",
    });
    expect(mockNotificationService.info).toHaveBeenCalledWith("Variable added");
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
    await waitFor(() =>
      expect(mockApi.getCommonVariables).toHaveBeenCalledTimes(2),
    );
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
