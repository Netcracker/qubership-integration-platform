/** @jest-environment jsdom */
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { api } from "../../../../src/api/api";
import { LoggingPage } from "../../../../src/components/admin_tools/logging/LoggingPage";
import { downloadFile } from "../../../../src/misc/download-utils";
import { Modals } from "../../../../src/Modals";
import { UserPermissionsContext } from "../../../../src/permissions/UserPermissionsContext";
import type { UserPermissions } from "../../../../src/permissions/types";

const mockRequestFailed = jest.fn();

jest.mock("../../../../src/hooks/useNotificationService", () => ({
  useNotificationService: () => ({ requestFailed: mockRequestFailed }),
}));
jest.mock("../../../../src/api/api", () => ({
  api: { exportRuntimeConfiguration: jest.fn() },
}));
jest.mock("../../../../src/misc/download-utils", () => ({
  downloadFile: jest.fn(),
}));

function renderPage(permissions: UserPermissions) {
  render(
    <UserPermissionsContext.Provider value={permissions}>
      <Modals>
        <LoggingPage />
      </Modals>
    </UserPermissionsContext.Provider>,
  );
}

function startExport() {
  renderPage({ loggingSettings: ["export"] });
  fireEvent.click(screen.getByRole("button", { name: "Export" }));
  fireEvent.change(screen.getByLabelText("Resource name"), {
    target: { value: "logging.prod-1" },
  });
  fireEvent.click(screen.getByRole("button", { name: "Submit" }));
}

describe("LoggingPage", () => {
  it("should hide Export when the user can only read logging settings", () => {
    renderPage({ loggingSettings: ["read"] });
    expect(
      screen.queryByRole("button", { name: "Export" }),
    ).not.toBeInTheDocument();
  });

  it("should download the exported configuration for the submitted resource name", async () => {
    const file = new File(["kind: ConsulKV"], "");
    jest.mocked(api.exportRuntimeConfiguration).mockResolvedValue(file);

    startExport();

    await waitFor(() =>
      expect(screen.queryByRole("dialog")).not.toBeInTheDocument(),
    );
    expect(api.exportRuntimeConfiguration).toHaveBeenCalledWith(
      "logging.prod-1",
    );
    expect(downloadFile).toHaveBeenCalledWith(file, "logging-settings.yaml");
  });

  it("should report a failed export without downloading a file", async () => {
    const error = new Error("Export failed");
    jest.mocked(api.exportRuntimeConfiguration).mockRejectedValue(error);

    startExport();

    await waitFor(() =>
      expect(mockRequestFailed).toHaveBeenCalledWith(
        "Failed to export logging settings",
        error,
      ),
    );
    expect(downloadFile).not.toHaveBeenCalled();
  });
});
