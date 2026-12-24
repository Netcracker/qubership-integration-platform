/** @jest-environment jsdom */
import "@testing-library/jest-dom";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { AddSecretDialog } from "../../../../src/components/admin_tools/variables/AddSecretDialog";

const mockClose = jest.fn();
jest.mock("../../../../src/ModalContextProvider", () => ({
  useModalContext: () => ({ closeContainingModal: mockClose }),
}));

function renderDialog() {
  const onSubmit = jest.fn().mockResolvedValue(undefined);
  render(<AddSecretDialog onSubmit={onSubmit} />);
  return {
    onSubmit,
    name: screen.getByLabelText("Name"),
    add: screen.getByRole("button", { name: "Add" }),
  };
}

describe("AddSecretDialog", () => {
  it.each(["", "1app", "App", "app_key"])(
    "rejects the name %p",
    async (value) => {
      const { name, add, onSubmit } = renderDialog();
      fireEvent.change(name, { target: { value } });
      fireEvent.click(add);

      await screen.findByText(/Secret's name must be specified/);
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

  it("closes only after the secret has been created", async () => {
    const { name, add, onSubmit } = renderDialog();
    let finish!: () => void;
    onSubmit.mockReturnValueOnce(
      new Promise<void>((resolve) => {
        finish = resolve;
      }),
    );
    fireEvent.change(name, { target: { value: "app-2" } });
    fireEvent.click(add);

    await waitFor(() => expect(onSubmit).toHaveBeenCalledWith("app-2"));
    expect(mockClose).not.toHaveBeenCalled();
    finish();
    await waitFor(() => expect(mockClose).toHaveBeenCalledTimes(1));
  });

  it("allows a retry after submission fails", async () => {
    const { name, add, onSubmit } = renderDialog();
    onSubmit.mockRejectedValueOnce(new Error("Request failed"));
    fireEvent.change(name, { target: { value: "app-2" } });
    fireEvent.click(add);

    await waitFor(() => expect(onSubmit).toHaveBeenCalledTimes(1));
    expect(mockClose).not.toHaveBeenCalled();
    expect(name).toHaveValue("app-2");
    fireEvent.click(add);
    await waitFor(() => expect(mockClose).toHaveBeenCalledTimes(1));
    expect(onSubmit).toHaveBeenCalledTimes(2);
  });
});
