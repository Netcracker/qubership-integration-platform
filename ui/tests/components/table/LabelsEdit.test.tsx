/**
 * @jest-environment jsdom
 */
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import "@testing-library/jest-dom";
import { jest } from "@jest/globals";
import { LabelsEdit } from "../../../src/components/table/LabelsEdit";
import { useNotificationService } from "../../../src/hooks/useNotificationService";

jest.mock("../../../src/hooks/useNotificationService", () => ({
  useNotificationService: jest.fn(),
}));

describe("LabelsEdit", () => {
  it("should retain the draft and report a failed save before retrying", async () => {
    const requestFailed = jest.fn();
    const onSave = jest
      .fn<() => Promise<void>>()
      .mockRejectedValueOnce(new Error("unavailable"))
      .mockResolvedValueOnce();
    jest.mocked(useNotificationService).mockReturnValue({
      requestFailed,
      errorWithDetails: jest.fn(),
      error: jest.fn(),
      info: jest.fn(),
      warning: jest.fn(),
    });

    render(
      <LabelsEdit
        labels={[
          { name: "existing", technical: false },
          { name: "internal", technical: true },
        ]}
        onSave={onSave}
      />,
    );

    fireEvent.click(screen.getByText("existing"));
    const input = screen.getByRole("combobox");
    fireEvent.change(input, { target: { value: "retry-label" } });
    fireEvent.keyDown(input, { key: "Enter", which: 13, keyCode: 13 });

    await waitFor(() => {
      expect(requestFailed).toHaveBeenCalledWith(
        "Failed to save labels",
        expect.any(Error),
      );
    });
    expect(onSave).toHaveBeenCalledTimes(1);
    expect(onSave).toHaveBeenNthCalledWith(1, ["existing", "retry-label"]);
    expect(screen.getByRole("combobox")).toBeInTheDocument();

    fireEvent.keyDown(screen.getByRole("combobox"), {
      key: "Enter",
      which: 13,
      keyCode: 13,
    });
    await waitFor(() => expect(onSave).toHaveBeenCalledTimes(2));
    await waitFor(() =>
      expect(screen.queryByRole("combobox")).not.toBeInTheDocument(),
    );
    expect(requestFailed).toHaveBeenCalledTimes(1);
    expect(onSave).toHaveBeenLastCalledWith(["existing", "retry-label"]);
  });
});
