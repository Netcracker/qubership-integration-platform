/** @jest-environment jsdom */
import {
  act,
  fireEvent,
  render,
  screen,
  waitFor,
} from "@testing-library/react";
import "@testing-library/jest-dom";
import { InlineEdit } from "../../../src/components/InlineEdit";
import { InlineEditWithButtons } from "../../../src/components/InlineEditWithButtons";
import { TextAreaValueEdit } from "../../../src/components/table/TextAreaValueEdit";

function renderEditor(editor = <TextAreaValueEdit name="value" />) {
  const onSubmit = jest.fn();
  render(
    <InlineEditWithButtons
      values={{ value: "first" }}
      editor={editor}
      viewer="first"
      initialActive
      onSubmit={onSubmit}
    />,
  );
  return { input: screen.getByRole("textbox"), onSubmit };
}

describe("TextAreaValueEdit", () => {
  it("should submit without adding a newline when Enter is pressed", async () => {
    const { input, onSubmit } = renderEditor();
    const value = "first\nsecond";
    fireEvent.change(input, { target: { value } });
    expect(fireEvent.keyDown(input, { key: "Enter", keyCode: 13 })).toBe(false);
    await waitFor(() => expect(onSubmit).toHaveBeenCalledWith({ value }));
  });

  it("should allow a newline without submitting when Shift+Enter is pressed", async () => {
    const { input, onSubmit } = renderEditor();
    expect(input).toBeInstanceOf(HTMLTextAreaElement);
    expect(input).toHaveValue("first");
    await act(async () => {
      expect(
        fireEvent.keyDown(input, { key: "Enter", keyCode: 13, shiftKey: true }),
      ).toBe(true);
    });
    expect(onSubmit).not.toHaveBeenCalled();

    const value = "first\nsecond";
    fireEvent.change(input, { target: { value } });
    fireEvent.click(screen.getByRole("button", { name: "Apply" }));
    await waitFor(() => expect(onSubmit).toHaveBeenCalledWith({ value }));
  });

  it("should discard changes when Cancel is clicked", () => {
    const { input, onSubmit } = renderEditor();
    fireEvent.change(input, { target: { value: "changed" } });
    fireEvent.click(screen.getByRole("button", { name: "Cancel" }));
    expect(screen.getByText("first")).toBeInTheDocument();
    expect(onSubmit).not.toHaveBeenCalled();
  });

  it("should discard changes without submitting when Escape is pressed", async () => {
    const onSubmit = jest.fn();
    render(
      <InlineEdit
        values={{ value: "first" }}
        editor={<TextAreaValueEdit name="value" />}
        viewer="first"
        onSubmit={onSubmit}
        initialActive
      />,
    );
    const input = screen.getByRole("textbox");
    fireEvent.change(input, { target: { value: "discard me" } });
    fireEvent.keyDown(input, { key: "Escape" });

    expect(screen.queryByRole("textbox")).not.toBeInTheDocument();
    await act(async () => {
      fireEvent.click(document.body);
    });
    expect(onSubmit).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole("button", { name: "first" }));
    expect(screen.getByRole("textbox")).toHaveValue("first");
  });

  it("should accept an empty value by default", async () => {
    const { input, onSubmit } = renderEditor();
    fireEvent.change(input, { target: { value: "" } });
    fireEvent.click(screen.getByRole("button", { name: "Apply" }));
    await waitFor(() => expect(onSubmit).toHaveBeenCalledWith({ value: "" }));
  });

  it("should enforce an explicit required rule", async () => {
    const { input, onSubmit } = renderEditor(
      <TextAreaValueEdit
        name="value"
        rules={[{ required: true, message: "Value is required." }]}
      />,
    );
    fireEvent.change(input, { target: { value: "" } });
    fireEvent.click(screen.getByRole("button", { name: "Apply" }));
    expect(await screen.findByText("Value is required.")).toBeInTheDocument();
    expect(onSubmit).not.toHaveBeenCalled();
  });
});
