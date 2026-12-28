/**
 * @jest-environment jsdom
 */

const mockApi = {
  getSecuredVariables: jest.fn(),
  getSecuredVariablesForSecret: jest.fn(),
  createSecret: jest.fn(),
  createSecuredVariables: jest.fn(),
  updateSecuredVariables: jest.fn(),
  deleteSecuredVariables: jest.fn(),
  downloadHelmChart: jest.fn(),
};

jest.mock("../../../../src/api/api", () => ({
  api: mockApi,
}));

jest.mock("antd", () =>
  require("tests/helpers/antdMockWithLightweightTable").antdMockWithLightweightTable(),
);

jest.mock("antd/es/input/TextArea", () => require("antd").Input.TextArea);
import { Modals } from "../../../../src/Modals";
import React from "react";
import "@testing-library/jest-dom";
import {
  render,
  screen,
  waitFor,
  fireEvent,
  within,
} from "@testing-library/react";
import { SecuredVariables } from "../../../../src/components/admin_tools/variables/SecuredVariables";
import { ProtectedButtonProps } from "../../../../src/permissions/ProtectedButton";
import * as downloadUtils from "../../../../src/misc/download-utils";

// Mock CSS modules
jest.mock(
  "../../../../src/components/admin_tools/variables/SecuredVariables.module.css",
  () => ({}),
);
jest.mock(
  "../../../../src/components/admin_tools/CommonStyle.module.css",
  () => ({}),
);

jest.mock("../../../../src/misc/confirm-utils", () => ({
  confirmAndRun: ({ onOk }: { onOk: () => void }) => onOk(),
}));

// Mock utility modules
jest.mock("../../../../src/misc/download-utils", () => ({
  downloadFile: jest.fn(),
}));

jest.mock("../../../../src/icons/IconProvider", () => ({
  OverridableIcon: ({ name }: { name: string }) => (
    <span data-testid={`icon-${name}`} />
  ),
}));

jest.mock("../../../../src/components/LongActionButton", () => ({
  LongActionButton: ({
    children,
    onSubmit,
  }: {
    children: React.ReactNode;
    onSubmit?: () => void;
  }) => (
    <button data-testid="long-action-button" onClick={onSubmit}>
      {children}
    </button>
  ),
}));

jest.mock("../../../../src/permissions/ProtectedButton", () => ({
  ProtectedButton: ({ buttonProps, tooltipProps }: ProtectedButtonProps) => {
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
        title={String(tooltipProps.title)}
        {...(rest as React.ButtonHTMLAttributes<HTMLButtonElement>)}
      />
    );
  },
}));

jest.mock("../../../../src/permissions/Require", () => ({
  Require: ({ children }: any) => <>{children}</>,
}));

// Mock hooks
const mockNotificationService = {
  requestFailed: jest.fn(),
  info: jest.fn(),
};

jest.mock("../../../../src/hooks/useNotificationService", () => ({
  useNotificationService: jest.fn(() => mockNotificationService),
}));

const mockPermissions = {
  securedVariable: ["create", "read", "update", "delete"],
};
jest.mock("../../../../src/permissions/usePermissions", () => ({
  usePermissions: jest.fn(() => mockPermissions),
}));

jest.mock("../../../../src/permissions/funcs", () => ({
  hasPermissions: jest.fn(() => true),
}));

describe("SecuredVariables", () => {
  beforeEach(() => {
    jest.clearAllMocks();

    // Default successful API responses
    mockApi.getSecuredVariables.mockResolvedValue({
      success: true,
      data: [
        {
          secretName: "default-secret",
          variables: [
            { key: "DB_PASSWORD", value: "secret123" },
            { key: "API_KEY", value: "key456" },
          ],
          isDefaultSecret: true,
          disabled: false,
        },
        {
          secretName: "app-secret",
          variables: [{ key: "TOKEN", value: "token789" }],
          isDefaultSecret: false,
        },
      ],
    });

    mockApi.createSecret.mockResolvedValue({ success: true });
    mockApi.createSecuredVariables.mockResolvedValue({ success: true });
    mockApi.updateSecuredVariables.mockResolvedValue({ success: true });
    mockApi.deleteSecuredVariables.mockResolvedValue({ success: true });
    mockApi.downloadHelmChart.mockResolvedValue(
      new Blob(["test"], { type: "text/plain" }),
    );
  });

  describe("Initial Rendering", () => {
    it("renders the component header with title", () => {
      render(<SecuredVariables />, { wrapper: Modals });

      expect(screen.getByText("Secured Variables")).toBeInTheDocument();
    });

    it("renders toolbar search with Search secrets placeholder", () => {
      render(<SecuredVariables />, { wrapper: Modals });

      expect(screen.getByPlaceholderText("Search secrets")).toBeInTheDocument();
    });

    it("loads and displays secrets on mount", async () => {
      render(<SecuredVariables />, { wrapper: Modals });

      await screen.findByText("default-secret");
      await screen.findByText("app-secret");
      expect(mockApi.getSecuredVariables).toHaveBeenCalledTimes(1);
    });

    it("shows deprecation banner when default secret is enabled", async () => {
      render(<SecuredVariables />, { wrapper: Modals });

      await screen.findByText(
        "Default secret for secured variables is deprecated. Please migrate to named secrets.",
      );
    });

    it("shows disabled-but-present banner when default secret row is disabled (e.g. toggle off)", async () => {
      mockApi.getSecuredVariables.mockResolvedValueOnce({
        success: true,
        data: [
          {
            secretName: "default-secret",
            variables: [{ key: "LEGACY", value: "x" }],
            isDefaultSecret: true,
            disabled: true,
          },
          {
            secretName: "app-secret",
            variables: [{ key: "TOKEN", value: "token789" }],
            isDefaultSecret: false,
          },
        ],
      });

      render(<SecuredVariables />, { wrapper: Modals });

      await screen.findByText(
        "Default secret for secured variables is disabled but still present in this environment. Please migrate to named secrets.",
      );
    });

    it("does not show deprecation banner when default secret is disabled and absent", async () => {
      mockApi.getSecuredVariables.mockResolvedValueOnce({
        success: true,
        data: [
          {
            secretName: "app-secret",
            variables: [{ key: "TOKEN", value: "token789" }],
            isDefaultSecret: false,
          },
        ],
      });

      render(<SecuredVariables />, { wrapper: Modals });

      await screen.findByText("app-secret");
      expect(
        screen.queryByText(
          /Default secret for secured variables is deprecated/,
        ),
      ).not.toBeInTheDocument();
      expect(
        screen.queryByText(
          /Default secret for secured variables is disabled but still present/,
        ),
      ).not.toBeInTheDocument();
    });

    it('marks the default secret with a "default" tag', async () => {
      render(<SecuredVariables />, { wrapper: Modals });

      await screen.findByText("default-secret");
      const defaultSecretRow = screen.getByText("default-secret").closest("tr");
      expect(
        within(defaultSecretRow!).getByText("default"),
      ).toBeInTheDocument();
    });

    it("displays variables table when secret row is expanded", async () => {
      render(<SecuredVariables />, { wrapper: Modals });

      await screen.findByText("default-secret");

      fireEvent.click(getExpandButton("default-secret"));
      await screen.findByText("DB_PASSWORD");
      expect(screen.getAllByText("*****")).toHaveLength(2);
      expect(screen.queryByTestId("variable-create")).not.toBeInTheDocument();
    });

    it.each(["default-secret", "app-secret"])(
      "exports the Helm chart for %s",
      async (secret) => {
        render(<SecuredVariables />, { wrapper: Modals });
        const row = (await screen.findByText(secret)).closest("tr")!;
        fireEvent.click(within(row).getByTestId("long-action-button"));
        await waitFor(() =>
          expect(downloadUtils.downloadFile).toHaveBeenCalled(),
        );
        expect(mockApi.downloadHelmChart).toHaveBeenCalledWith(secret);
      },
    );
  });

  describe("Secret Management", () => {
    it('opens the secret dialog when the user clicks "Add Secret"', async () => {
      render(<SecuredVariables />, { wrapper: Modals });

      expect(screen.getByText("Secured Variables")).toBeInTheDocument();

      const createButton = screen.getByRole("button", { name: "Add Secret" });
      fireEvent.click(createButton);

      expect(await screen.findByLabelText("Name")).toBeInTheDocument();
    });

    it("creates a new secret successfully", async () => {
      render(<SecuredVariables />, { wrapper: Modals });

      expect(screen.getByText("Secured Variables")).toBeInTheDocument();

      const createButton = screen.getByRole("button", { name: "Add Secret" });
      fireEvent.click(createButton);

      const nameInput = await screen.findByLabelText("Name");
      fireEvent.change(nameInput, { target: { value: "new-secret" } });
      fireEvent.click(screen.getByRole("button", { name: "Add" }));

      await waitFor(() => {
        expect(mockApi.createSecret).toHaveBeenCalledWith("new-secret");
        expect(mockNotificationService.info).toHaveBeenCalledWith(
          'Secret "new-secret" created',
        );
        expect(mockApi.getSecuredVariables).toHaveBeenCalledTimes(2);
        expect(mockNotificationService.requestFailed).not.toHaveBeenCalled();
      });
    });

    it("keeps the secret name for retry after a failed create", async () => {
      const consoleErrorSpy = jest
        .spyOn(console, "error")
        .mockImplementation(() => {});

      mockApi.createSecret.mockResolvedValueOnce({
        success: false,
        error: { responseBody: { errorMessage: "Secret already exists" } },
      });

      try {
        render(<SecuredVariables />, { wrapper: Modals });

        expect(screen.getByText("Secured Variables")).toBeInTheDocument();

        const createButton = screen.getByRole("button", { name: "Add Secret" });
        fireEvent.click(createButton);

        const nameInput = await screen.findByLabelText("Name");
        fireEvent.change(nameInput, { target: { value: "duplicate-secret" } });
        fireEvent.click(screen.getByRole("button", { name: "Add" }));

        await waitFor(() =>
          expect(mockNotificationService.requestFailed).toHaveBeenCalledWith(
            "Secret already exists",
            null,
          ),
        );
        expect(mockNotificationService.requestFailed).toHaveBeenCalledTimes(1);
        expect(screen.getByLabelText("Name")).toHaveValue("duplicate-secret");

        fireEvent.change(nameInput, { target: { value: "another-secret" } });
        fireEvent.click(screen.getByRole("button", { name: "Add" }));
        await waitFor(() =>
          expect(screen.queryByRole("dialog")).not.toBeInTheDocument(),
        );
        expect(mockApi.createSecret).toHaveBeenNthCalledWith(
          2,
          "another-secret",
        );
      } finally {
        consoleErrorSpy.mockRestore();
      }
    });

    it("Cancel clears secret name when modal is reopened", async () => {
      render(<SecuredVariables />, { wrapper: Modals });

      await screen.findByText("Secured Variables");
      fireEvent.click(screen.getByRole("button", { name: "Add Secret" }));

      const dialog = await screen.findByRole("dialog");
      const nameInput = within(dialog).getByLabelText("Name");
      fireEvent.change(nameInput, { target: { value: "tmp-secret" } });
      fireEvent.click(
        within(dialog).getByRole("button", { name: /^cancel$/i }),
      );

      fireEvent.click(screen.getByRole("button", { name: "Add Secret" }));
      const dialog2 = await screen.findByRole("dialog");
      expect(within(dialog2).getByLabelText("Name")).toHaveValue("");
    });

    it("Modal close icon resets secret name when reopened", async () => {
      render(<SecuredVariables />, { wrapper: Modals });

      await screen.findByText("Secured Variables");
      fireEvent.click(screen.getByRole("button", { name: "Add Secret" }));

      const dialog = await screen.findByRole("dialog");
      const nameInput = within(dialog).getByLabelText("Name");
      fireEvent.change(nameInput, { target: { value: "x-secret" } });

      fireEvent.click(within(dialog).getByRole("button", { name: "Close" }));

      fireEvent.click(screen.getByRole("button", { name: "Add Secret" }));
      const dialog2 = await screen.findByRole("dialog");
      expect(within(dialog2).getByLabelText("Name")).toHaveValue("");
    });
  });

  describe("Variable Management", () => {
    beforeEach(async () => {
      render(<SecuredVariables />, { wrapper: Modals });
      await screen.findByText("app-secret");
      fireEvent.click(getExpandButton("app-secret"));
      await screen.findByText("TOKEN");
    });

    function addVariable(key = "api-key") {
      fireEvent.click(screen.getByTestId("variable-create"));
      fireEvent.change(screen.getByLabelText("Name"), {
        target: { value: key },
      });
      fireEvent.change(screen.getByLabelText("Value"), {
        target: { value: "new-value" },
      });
      fireEvent.click(screen.getByRole("button", { name: "Add" }));
    }

    it("adds a variable to the expanded secret", async () => {
      addVariable();
      await waitFor(() =>
        expect(mockNotificationService.info).toHaveBeenCalledWith(
          "Variable added",
        ),
      );
      expect(mockApi.createSecuredVariables).toHaveBeenCalledWith(
        "app-secret",
        [{ key: "api-key", value: "new-value" }],
      );
      await screen.findByText("api-key");
      addVariable("zone");
      await screen.findByText("zone");
      expect(
        screen
          .getAllByText(/^(zone|api-key|TOKEN)$/)
          .map((node) => node.textContent),
      ).toEqual(["zone", "api-key", "TOKEN"]);
      expect(screen.getAllByText("*****")).toHaveLength(3);
      expect(screen.queryByText("new-value")).not.toBeInTheDocument();
      expect(mockApi.getSecuredVariablesForSecret).not.toHaveBeenCalled();
      expect(mockApi.getSecuredVariables).toHaveBeenCalledTimes(1);
    });

    it("keeps the secured variable for retry after a failed create", async () => {
      const error = { responseBody: { errorMessage: "Validation failed" } };
      mockApi.createSecuredVariables.mockResolvedValueOnce({
        success: false,
        error,
      });
      addVariable();
      await waitFor(() =>
        expect(mockNotificationService.requestFailed).toHaveBeenCalledWith(
          "Validation failed",
          error,
        ),
      );
      expect(mockNotificationService.info).not.toHaveBeenCalled();
      expect(mockNotificationService.requestFailed).toHaveBeenCalledTimes(1);
      expect(screen.getByLabelText("Name")).toHaveValue("api-key");
      expect(screen.getByLabelText("Value")).toHaveValue("new-value");

      fireEvent.click(screen.getByRole("button", { name: "Add" }));
      await screen.findByText("api-key");
      expect(mockApi.createSecuredVariables).toHaveBeenNthCalledWith(
        2,
        "app-secret",
        [{ key: "api-key", value: "new-value" }],
      );
      expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
    });

    it("updates the selected secret when the value changes", async () => {
      fireEvent.click(screen.getByText("*****"));
      const input = within(screen.getByText("TOKEN").closest("tr")!).getByRole(
        "textbox",
      );
      fireEvent.change(input, { target: { value: "updated-value" } });
      fireEvent.blur(input);
      await waitFor(() =>
        expect(mockNotificationService.info).toHaveBeenCalledWith(
          "Value updated",
        ),
      );
      expect(mockApi.updateSecuredVariables).toHaveBeenCalledWith(
        "app-secret",
        [{ key: "TOKEN", value: "updated-value" }],
      );
      await screen.findByText("*****");
      expect(mockApi.getSecuredVariablesForSecret).not.toHaveBeenCalled();
    });

    it("keeps the edited value when the update fails", async () => {
      mockApi.updateSecuredVariables.mockResolvedValueOnce({ success: false });
      fireEvent.click(screen.getByText("*****"));
      const row = within(screen.getByText("TOKEN").closest("tr")!);
      const input = row.getByRole("textbox");
      fireEvent.change(input, { target: { value: "edited" } });
      fireEvent.blur(input);

      await waitFor(() =>
        expect(mockNotificationService.requestFailed).toHaveBeenCalled(),
      );
      expect(row.getByRole("textbox")).toHaveValue("edited");
      expect(input).toBeEnabled();
    });

    it("skips the update when the user clears the value", async () => {
      fireEvent.click(screen.getByText("*****"));
      const input = within(screen.getByText("TOKEN").closest("tr")!).getByRole(
        "textbox",
      );
      expect(input).toHaveValue("");
      fireEvent.change(input, { target: { value: "temporary" } });
      fireEvent.change(input, { target: { value: "" } });
      fireEvent.blur(input);
      await screen.findByText("*****");
      expect(mockApi.updateSecuredVariables).not.toHaveBeenCalled();
    });

    it("deletes the variable from the expanded secret", async () => {
      fireEvent.click(
        within(screen.getByText("TOKEN").closest("tr")!).getByTestId(
          "icon-delete",
        ),
      );
      await waitFor(() =>
        expect(mockNotificationService.info).toHaveBeenCalledWith(
          "Variable deleted",
        ),
      );
      expect(mockApi.deleteSecuredVariables).toHaveBeenCalledWith(
        "app-secret",
        ["TOKEN"],
      );
      expect(screen.queryByText("TOKEN")).not.toBeInTheDocument();
      expect(mockApi.getSecuredVariablesForSecret).not.toHaveBeenCalled();
    });

    it("deletes selected variables only from their secret", async () => {
      fireEvent.click(getExpandButton("default-secret"));
      await screen.findByText("DB_PASSWORD");
      fireEvent.click(
        within(screen.getByText("TOKEN").closest("tr")!).getByRole("checkbox"),
      );
      const button = screen.getByTestId("Delete selected variables");
      fireEvent.click(button);
      await waitFor(() =>
        expect(screen.queryByText("TOKEN")).not.toBeInTheDocument(),
      );
      expect(screen.getByText("DB_PASSWORD")).toBeInTheDocument();
      expect(button).toBeDisabled();
      expect(mockApi.getSecuredVariables).toHaveBeenCalledTimes(1);
    });
  });
});

function getExpandButton(secretName: string): HTMLElement {
  const row = screen.getByText(secretName).closest("tr");
  if (!row) {
    throw new Error(`${secretName} row not found`);
  }
  const fromAntCell = row.querySelector<HTMLElement>(
    ".ant-table-row-expand-icon-cell button",
  );
  if (fromAntCell) {
    return fromAntCell;
  }
  const icon =
    within(row).queryByTestId("icon-right") ??
    within(row).queryByTestId("icon-down");
  const btn = icon?.closest("button");
  if (!btn) {
    throw new Error(`expand button not found for ${secretName} row`);
  }
  return btn;
}
