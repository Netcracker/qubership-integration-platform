/**
 * @jest-environment jsdom
 */
import React from "react";
import {
  render,
  screen,
  fireEvent,
  waitFor,
  within,
} from "@testing-library/react";
import "@testing-library/jest-dom";

jest.mock("react-resizable/css/styles.css", () => ({}));
jest.mock(
  "../../../../src/components/admin_tools/variables/Resizable.css",
  () => ({}),
);

jest.mock("../../../../src/hooks/useNotificationService", () => ({
  useNotificationService: () => ({
    requestFailed: jest.fn(),
    success: jest.fn(),
  }),
}));

jest.mock("../../../../src/components/modal/ErrorDetails.module.css", () => ({
  __esModule: true,
  default: {},
}));

jest.mock("../../../../src/components/table/ResizableTitle.tsx", () => ({
  ResizableTitle: React.forwardRef<
    HTMLTableCellElement,
    React.ThHTMLAttributes<HTMLTableCellElement> & {
      onResize?: unknown;
      onResizeStop?: unknown;
      width?: unknown;
      minResizeWidth?: unknown;
      maxResizeWidth?: unknown;
      resizeHandleZIndex?: unknown;
    }
  >((props, ref) => {
    const {
      onResize: _onResize,
      onResizeStop: _onResizeStop,
      width: _width,
      minResizeWidth: _minResizeWidth,
      maxResizeWidth: _maxResizeWidth,
      resizeHandleZIndex: _resizeHandleZIndex,
      ...rest
    } = props;
    return <th ref={ref} {...rest} />;
  }),
}));

jest.mock("antd", () =>
  require("tests/helpers/antdMockWithLightweightTable").antdMockWithLightweightTable(),
);

jest.mock("../../../../src/icons/IconProvider", () => ({
  OverridableIcon: ({ name }: { name: string }) => <span>{name}</span>,
}));

const mockConfirmAndRun = jest.fn();
jest.mock("../../../../src/misc/confirm-utils", () => ({
  confirmAndRun: (options: unknown) => mockConfirmAndRun(options),
}));

import VariablesTable from "../../../../src/components/admin_tools/variables/VariablesTable";
import { NEW_VARIABLE_KEY } from "../../../../src/components/admin_tools/variables/useVariablesState";

const sampleVariables = [
  { key: "var-key-1", value: "val-1" },
  { key: "var-key-2", value: "val-2" },
];

function renderTable(
  overrides: Partial<React.ComponentProps<typeof VariablesTable>> = {},
) {
  const props: React.ComponentProps<typeof VariablesTable> = {
    variables: sampleVariables,
    selectedKeys: [],
    onSelectedChange: jest.fn(),
    isValueHidden: false,
    isAddingNew: false,
    onAdd: jest.fn(),
    onDelete: jest.fn(),
    onStartEditing: jest.fn(),
    onCancelEditing: jest.fn(),
    editingKey: null,
    editingValue: "",
    onChangeEditingValue: jest.fn(),
    onConfirmEdit: jest.fn(),
    ...overrides,
  };
  return render(<VariablesTable {...props} />);
}

describe("VariablesTable", () => {
  it("renders variable keys and values", () => {
    renderTable();
    expect(screen.getByText("var-key-1")).toBeInTheDocument();
    expect(screen.getByText("var-key-2")).toBeInTheDocument();
    expect(screen.getByText("val-1")).toBeInTheDocument();
    expect(screen.getByText("val-2")).toBeInTheDocument();
  });

  it("renders column headers Key and Value", () => {
    renderTable();
    const keyHeaders = screen.getAllByText("Key");
    expect(keyHeaders.length).toBeGreaterThan(0);
    const valueHeaders = screen.getAllByText("Value");
    expect(valueHeaders.length).toBeGreaterThan(0);
  });

  it("closes the editor only after the save succeeds", async () => {
    let finishSave!: () => void;
    const save = new Promise<void>((resolve) => {
      finishSave = resolve;
    });
    const onConfirmEdit = jest.fn(() => save);
    renderTable({ onConfirmEdit });
    fireEvent.click(screen.getByText("val-1"));
    const input = screen.getByRole("textbox");
    expect(input).toHaveValue("val-1");
    fireEvent.change(input, { target: { value: "new-value" } });
    fireEvent.keyDown(input, { key: "Enter", keyCode: 13 });
    await waitFor(() =>
      expect(onConfirmEdit).toHaveBeenCalledWith("var-key-1", "new-value"),
    );
    expect(screen.getByRole("textbox")).toBeDisabled();
    finishSave();
    await waitFor(() =>
      expect(screen.queryByRole("textbox")).not.toBeInTheDocument(),
    );
  });

  it("closes the editor without saving an unchanged value on blur", async () => {
    const onConfirmEdit = jest.fn();
    renderTable({ onConfirmEdit });
    fireEvent.click(screen.getByText("val-1"));
    fireEvent.blur(screen.getByRole("textbox"));
    await screen.findByText("val-1");
    expect(onConfirmEdit).not.toHaveBeenCalled();
  });

  it("keeps the editor open on Shift+Enter and saves the full value on blur", async () => {
    const onConfirmEdit = jest.fn();
    renderTable({
      onConfirmEdit,
      variables: [{ key: "lines", value: "first\nsecond" }],
    });
    fireEvent.click(screen.getByText("first..."));
    const input = screen.getByRole("textbox");
    expect(input).toHaveValue("first\nsecond");
    expect(
      fireEvent.keyDown(input, { key: "Enter", keyCode: 13, shiftKey: true }),
    ).toBe(true);
    fireEvent.change(input, { target: { value: "first\nsecond\nthird" } });
    fireEvent.blur(input);
    await waitFor(() =>
      expect(onConfirmEdit).toHaveBeenCalledWith(
        "lines",
        "first\nsecond\nthird",
      ),
    );
  });

  it("masks secured values", () => {
    renderTable({ isValueHidden: true });
    expect(screen.getAllByText("*****")).toHaveLength(sampleVariables.length);
    expect(screen.queryByText("val-1")).not.toBeInTheDocument();
  });

  it("shows a read-only value when editing is disabled", () => {
    renderTable({ enableEdit: false });
    fireEvent.click(screen.getByText("val-1"));
    expect(screen.queryByRole("textbox")).not.toBeInTheDocument();
  });

  it("calls onAdd via Enter on key input when value is not filled", () => {
    const onAdd = jest.fn();
    renderTable({ isAddingNew: true, onAdd });
    const keyInput = screen.getByPlaceholderText("Key");
    fireEvent.change(keyInput, { target: { value: "my-new-key" } });
    fireEvent.keyDown(keyInput, { key: "Enter" });
    expect(onAdd).toHaveBeenCalledWith("my-new-key", "");
  });

  it("does not include NEW_VARIABLE_KEY row when isAddingNew=false", () => {
    renderTable({ isAddingNew: false });
    expect(screen.queryByPlaceholderText("Key")).not.toBeInTheDocument();
  });

  it("renders variables with NEW_VARIABLE_KEY key correctly as new row", () => {
    const variables = [{ key: NEW_VARIABLE_KEY, value: "" }];
    renderTable({ variables, isAddingNew: false });
    expect(screen.getByPlaceholderText("Key")).toBeInTheDocument();
  });

  it("renders without error when enableKeySort and enableKeyFilter are enabled", () => {
    renderTable({ enableKeySort: true });
    const keyHeaders = screen.getAllByText("Key");
    expect(keyHeaders.length).toBeGreaterThan(0);
  });

  it("renders without error when enableValueSort and enableValueFilter are enabled", () => {
    renderTable({ enableValueSort: true });
    const valueHeaders = screen.getAllByText("Value");
    expect(valueHeaders.length).toBeGreaterThan(0);
  });

  it("deletes the selected key only after confirmation", () => {
    const onDelete = jest.fn();
    renderTable({ onDelete });
    const row = screen.getByText("var-key-2").closest("tr")!;
    fireEvent.click(within(row).getByRole("button", { name: "delete" }));
    expect(onDelete).not.toHaveBeenCalled();
    expect(mockConfirmAndRun).toHaveBeenCalledWith(
      expect.objectContaining({
        title: "Delete key",
        onOk: expect.any(Function),
      }),
    );
    mockConfirmAndRun.mock.calls[0][0].onOk();
    expect(onDelete).toHaveBeenCalledWith("var-key-2");
  });

  it("clicking row checkbox calls onSelectedChange", () => {
    const onSelectedChange = jest.fn();
    renderTable({ onSelectedChange });
    const checkboxes = document.querySelectorAll(
      'tbody input[type="checkbox"]',
    );
    expect(checkboxes.length).toBeGreaterThan(0);
    fireEvent.click(checkboxes[0]);
    expect(onSelectedChange).toHaveBeenCalledWith(["var-key-1"]);
  });
});
