/**
 * @jest-environment jsdom
 */

import { describe, it, expect, beforeEach, jest } from "@jest/globals";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import "@testing-library/jest-dom";

// ─── Mocks ─────────────────────────────────────────────────────────────────

type CapturedSelectProps = {
  showSearch?: boolean;
  optionFilterProp?: string;
  filterOption?: (input: string, option?: { value?: string }) => boolean;
};

// Capture what reaches antd: this component is the only thing standing between
// a field's search configuration and the Select that has to honor it.
let captured: CapturedSelectProps = {};
jest.mock("antd", () => {
  const actual = jest.requireActual<Record<string, unknown>>("antd");
  return {
    ...actual,
    Select: (props: CapturedSelectProps) => {
      captured = props;
      return <div data-testid="antd-select" />;
    },
  };
});

jest.mock("../../../../../../src/api/api", () => ({ api: {} }));
jest.mock("../../../../../../src/api/rest/vscodeExtensionApi", () => ({
  isVsCode: false,
  VSCodeExtensionApi: class MockedVSCode {},
}));

const mockCopyToClipboard = jest.fn<(text: string) => Promise<void>>();
jest.mock("../../../../../../src/misc/clipboard-util.ts", () => ({
  copyToClipboard: (text: string) => mockCopyToClipboard(text),
}));
jest.mock("../../../../../../src/misc/antd-app.ts", () => ({
  message: { info: jest.fn() },
}));

import { SelectAndNavigateField } from "../../../../../../src/components/modal/chain_element/field/select/SelectAndNavigateField";

// ─── Helpers ───────────────────────────────────────────────────────────────

const baseProps = {
  title: "Chain trigger",
  selectValue: undefined as string | undefined,
  selectOptions: [{ value: "t-1", label: "Trigger" }],
  selectOnChange: jest.fn(),
  selectDisabled: false,
  buttonTitle: "Go to chain",
  buttonDisabled: true,
  buttonOnClick: "/chains/c-1",
};

// ─── Tests ─────────────────────────────────────────────────────────────────

describe("SelectAndNavigateField", () => {
  beforeEach(() => {
    jest.clearAllMocks();
    captured = {};
    mockCopyToClipboard.mockResolvedValue(undefined);
  });

  it("should turn search on and hand a custom filter to the select", () => {
    const selectFilterOption = jest.fn(() => true);

    render(
      <SelectAndNavigateField
        {...baseProps}
        selectFilterOption={selectFilterOption}
      />,
    );

    expect(captured.showSearch).toBe(true);
    expect(captured.filterOption).toBe(selectFilterOption);
  });

  it("should turn search on and filter by option property when given one", () => {
    render(
      <SelectAndNavigateField
        {...baseProps}
        selectOptionFilterProp="labelString"
      />,
    );

    expect(captured.showSearch).toBe(true);
    expect(captured.optionFilterProp).toBe("labelString");
    expect(captured.filterOption).toBeUndefined();
  });

  it("should leave search off when neither is given", () => {
    render(<SelectAndNavigateField {...baseProps} />);

    expect(captured.showSearch).toBeUndefined();
    expect(captured.filterOption).toBeUndefined();
    expect(captured.optionFilterProp).toBeUndefined();
  });

  it("should copy the provided text when the copy button is clicked", async () => {
    render(
      <SelectAndNavigateField {...baseProps} copyText="/v1/customers" />,
    );

    fireEvent.click(screen.getByRole("button", { name: "Copy to clipboard" }));

    await waitFor(() =>
      expect(mockCopyToClipboard).toHaveBeenCalledWith("/v1/customers"),
    );
  });
});
