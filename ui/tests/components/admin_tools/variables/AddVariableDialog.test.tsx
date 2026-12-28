/** @jest-environment jsdom */
import "@testing-library/jest-dom";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { AddVariableDialog } from "../../../../src/components/admin_tools/variables/AddVariableDialog";

jest.mock("antd/es/input/TextArea", () => require("antd").Input.TextArea);
const mockClose = jest.fn();
jest.mock("../../../../src/ModalContextProvider", () => ({
  useModalContext: () => ({ closeContainingModal: mockClose }),
}));

function renderDialog() {
  const onSubmit = jest.fn().mockResolvedValue(undefined);
  render(<AddVariableDialog onSubmit={onSubmit} />);
  return {
    onSubmit,
    name: screen.getByLabelText("Name"),
    add: screen.getByRole("button", { name: "Add" }),
  };
}

describe("AddVariableDialog", () => {
  it.each(["1app", "App", "app_key", "app.url"])(
    "accepts the name %p",
    async (key) => {
      const { name, add, onSubmit } = renderDialog();
      fireEvent.change(name, { target: { value: key } });
      fireEvent.click(add);

      await waitFor(() => expect(mockClose).toHaveBeenCalledTimes(1));
      expect(onSubmit).toHaveBeenCalledWith({ key, value: "" });
    },
  );

  it.each(["", "app key", "app/key", "app@key"])(
    "rejects the name %p",
    async (value) => {
      const { name, add, onSubmit } = renderDialog();
      fireEvent.change(name, { target: { value } });
      fireEvent.click(add);

      await screen.findByText(/Enter a variable name/);
      expect(onSubmit).not.toHaveBeenCalled();
      expect(mockClose).not.toHaveBeenCalled();
    },
  );

  it("cancels without submitting", () => {
    const { onSubmit } = renderDialog();
    fireEvent.click(screen.getByRole("button", { name: "Cancel" }));
    expect(mockClose).toHaveBeenCalledTimes(1);
    expect(onSubmit).not.toHaveBeenCalled();
  });

  it("submits the key and preserves multiline values", async () => {
    const { name, add, onSubmit } = renderDialog();
    fireEvent.change(name, { target: { value: "app-2" } });
    fireEvent.change(screen.getByLabelText("Value"), {
      target: { value: "first\nsecond" },
    });
    fireEvent.click(add);

    await waitFor(() => expect(mockClose).toHaveBeenCalledTimes(1));
    expect(onSubmit).toHaveBeenCalledWith({
      key: "app-2",
      value: "first\nsecond",
    });
  });

  it("submits an empty string when the value is untouched", async () => {
    const { name, add, onSubmit } = renderDialog();
    fireEvent.change(name, { target: { value: "x" } });
    fireEvent.click(add);
    await waitFor(() => expect(mockClose).toHaveBeenCalledTimes(1));
    expect(onSubmit).toHaveBeenCalledWith({ key: "x", value: "" });
  });

  it("allows a retry after submission fails", async () => {
    const { name, add, onSubmit } = renderDialog();
    onSubmit.mockRejectedValueOnce(new Error("Request failed"));
    fireEvent.change(name, { target: { value: "app-2" } });
    fireEvent.click(add);

    await waitFor(() => expect(onSubmit).toHaveBeenCalledTimes(1));
    expect(onSubmit).toHaveBeenNthCalledWith(1, { key: "app-2", value: "" });
    expect(mockClose).not.toHaveBeenCalled();
    expect(name).toHaveValue("app-2");
    fireEvent.click(add);
    await waitFor(() => expect(mockClose).toHaveBeenCalledTimes(1));
    expect(onSubmit).toHaveBeenCalledTimes(2);
    expect(onSubmit).toHaveBeenNthCalledWith(2, { key: "app-2", value: "" });
  });
});
