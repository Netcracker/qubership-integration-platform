/**
 * @jest-environment jsdom
 */
import {
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from "@testing-library/react";
import {
  MaskedFields,
  type MaskedFieldRow,
} from "../../src/pages/MaskedFields";
import { UserPermissionsContext } from "../../src/permissions/UserPermissionsContext";
import type { UserPermissions } from "../../src/permissions/types";

jest.mock("antd", () =>
  jest
    .requireActual<
      typeof import("../helpers/antdMockWithLightweightTable")
    >("tests/helpers/antdMockWithLightweightTable")
    .antdMockWithLightweightTable(),
);

const permissions: UserPermissions = {
  maskedField: ["create", "update", "delete"],
};

const fields: MaskedFieldRow[] = [
  { key: "password-key", name: "password" },
  { key: "token-key", name: "token" },
];

function renderMaskedFields({
  value = fields,
  disabled = false,
  userPermissions = permissions,
}: {
  value?: MaskedFieldRow[];
  disabled?: boolean;
  userPermissions?: UserPermissions;
} = {}) {
  const onChange = jest.fn();
  render(
    <UserPermissionsContext.Provider value={userPermissions}>
      <MaskedFields
        value={value}
        disabled={disabled}
        loading={false}
        onChange={onChange}
      />
    </UserPermissionsContext.Provider>,
  );
  return onChange;
}

async function renameMaskedField(name: string, newName: string) {
  const table = within(screen.getByRole("table"));
  fireEvent.click(table.getAllByRole("button", { name })[0]);
  const editor = table.getByRole("textbox");
  fireEvent.change(editor, { target: { value: newName } });
  fireEvent.blur(editor);
  await waitFor(() => expect(table.queryByRole("textbox")).toBeNull());
}

describe("MaskedFields", () => {
  it("should report the renamed row when the new name is unique", async () => {
    const onChange = renderMaskedFields();
    await renameMaskedField("password", "passphrase");
    expect(onChange).toHaveBeenCalledWith([
      { key: "password-key", name: "passphrase" },
      { key: "token-key", name: "token" },
    ]);
  });

  it("should report no change when the new name duplicates another row", async () => {
    const onChange = renderMaskedFields();
    await renameMaskedField("password", "token");
    expect(onChange).not.toHaveBeenCalled();
  });

  it("should report no change when the submitted name equals the current one", async () => {
    const onChange = renderMaskedFields();
    await renameMaskedField("password", "password");
    expect(onChange).not.toHaveBeenCalled();
  });

  it("should prepend a blank row when create is clicked", () => {
    const onChange = renderMaskedFields();
    fireEvent.click(screen.getByTestId("masking-create"));
    expect(onChange).toHaveBeenCalledWith([
      { key: expect.any(String), name: "" },
      { key: "password-key", name: "password" },
      { key: "token-key", name: "token" },
    ]);
  });

  it("should report the remaining rows and clear the selection when delete is clicked", () => {
    const onChange = renderMaskedFields();
    expect(screen.getByTestId("masking-delete")).toBeDisabled();
    const row = screen.getByRole("row", { name: /password/ });
    fireEvent.click(within(row).getByRole("checkbox"));
    expect(screen.getByTestId("masking-delete")).toBeEnabled();
    fireEvent.click(screen.getByTestId("masking-delete"));
    expect(onChange).toHaveBeenCalledWith([
      { key: "token-key", name: "token" },
    ]);
    expect(screen.getByTestId("masking-delete")).toBeDisabled();
  });

  it("should filter rows by the search term", () => {
    renderMaskedFields();
    fireEvent.change(screen.getByPlaceholderText("Search masked fields..."), {
      target: { value: "pass" },
    });
    expect(
      screen.getByRole("button", { name: "password" }),
    ).toBeInTheDocument();
    expect(
      screen.queryByRole("button", { name: "token" }),
    ).not.toBeInTheDocument();
  });

  it("should render plain text and hide the toolbar actions without masked field permissions", () => {
    renderMaskedFields({ userPermissions: {} });
    expect(screen.getByText("password")).toBeInTheDocument();
    expect(
      screen.queryByRole("button", { name: "password" }),
    ).not.toBeInTheDocument();
    expect(screen.queryByTestId("masking-create")).not.toBeInTheDocument();
    expect(screen.queryByTestId("masking-delete")).not.toBeInTheDocument();
  });

  it("should render plain text and disable create when the table is disabled", () => {
    renderMaskedFields({ disabled: true });
    expect(screen.getByText("password")).toBeInTheDocument();
    expect(
      screen.queryByRole("button", { name: "password" }),
    ).not.toBeInTheDocument();
    expect(screen.getByTestId("masking-create")).toBeDisabled();
  });
});
