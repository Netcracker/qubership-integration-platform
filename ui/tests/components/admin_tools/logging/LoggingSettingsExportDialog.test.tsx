/** @jest-environment jsdom */
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import {
  isValidK8sResourceName,
  LoggingSettingsExportDialog,
} from "../../../../src/components/admin_tools/logging/LoggingSettingsExportDialog";

const mockClose = jest.fn();
jest.mock("../../../../src/ModalContextProvider", () => ({
  useModalContext: () => ({ closeContainingModal: mockClose }),
}));

describe("isValidK8sResourceName", () => {
  it.each(["a", "1", "logs-1.prod", "a".repeat(252)])(
    "should accept %s",
    (name) => {
      expect(isValidK8sResourceName(name)).toBe(true);
    },
  );

  it.each([
    "",
    "-logs",
    "logs-",
    "logs..prod",
    "logs.-prod",
    "Logs",
    "logs_prod",
    "a".repeat(253),
  ])("should reject %s", (name) => {
    expect(isValidK8sResourceName(name)).toBe(false);
  });
});

describe("LoggingSettingsExportDialog", () => {
  function submit(name: string) {
    fireEvent.change(screen.getByLabelText("Resource name"), {
      target: { value: name },
    });
    fireEvent.click(screen.getByRole("button", { name: "Submit" }));
  }

  it.each([
    ["", "Resource name is required"],
    ["Invalid name", "Should be valid K8s resource name"],
  ])(
    "should block submission of '%s' and show the validation error",
    async (name, message) => {
      const onSubmit = jest.fn();
      render(<LoggingSettingsExportDialog onSubmit={onSubmit} />);
      submit(name);
      expect(await screen.findByText(message)).toBeInTheDocument();
      expect(onSubmit).not.toHaveBeenCalled();
      expect(mockClose).not.toHaveBeenCalled();
    },
  );

  it("should close without submitting when the user cancels", () => {
    const onSubmit = jest.fn();
    render(<LoggingSettingsExportDialog onSubmit={onSubmit} />);
    fireEvent.click(screen.getByRole("button", { name: "Cancel" }));
    expect(mockClose).toHaveBeenCalledTimes(1);
    expect(onSubmit).not.toHaveBeenCalled();
  });

  it("should keep the form open when onSubmit throws", async () => {
    const onSubmit = jest.fn(() => {
      throw new Error("Export failed");
    });
    render(<LoggingSettingsExportDialog onSubmit={onSubmit} />);

    submit("logs");

    await waitFor(() => expect(onSubmit).toHaveBeenCalledTimes(1));
    expect(mockClose).not.toHaveBeenCalled();
    expect(screen.getByLabelText("Resource name")).toBeEnabled();
  });

  it("should allow a retry when the pending submission fails", async () => {
    let rejectSubmit!: (error: Error) => void;
    const pending = new Promise<void>((_, reject) => {
      rejectSubmit = reject;
    });
    const onSubmit = jest.fn().mockReturnValueOnce(pending);
    render(<LoggingSettingsExportDialog onSubmit={onSubmit} />);
    const input = screen.getByLabelText("Resource name");
    const cancel = screen.getByRole("button", { name: "Cancel" });

    submit("logs");
    await waitFor(() => expect(input).toBeDisabled());
    expect(cancel).toBeDisabled();
    rejectSubmit(new Error("Export failed"));
    await waitFor(() => expect(input).toBeEnabled());
    expect(cancel).toBeEnabled();
    expect(mockClose).not.toHaveBeenCalled();

    submit("logs-2");
    await waitFor(() => expect(mockClose).toHaveBeenCalledTimes(1));
    expect(onSubmit).toHaveBeenLastCalledWith({ resourceName: "logs-2" });
  });
});
