/**
 * @jest-environment jsdom
 */

import { render, screen } from "@testing-library/react";
import { describe, it, expect, jest } from "@jest/globals";
import { FieldProps } from "@rjsf/utils";

const mockScript = jest.fn(
  (_props: {
    value?: string;
    mode?: string;
    onChange?: (value: string) => void;
  }) => <div data-testid="mock-script" />,
);

jest.mock("../../../../../src/components/Script", () => ({
  __esModule: true,
  Script: mockScript,
}));

// DescriptionTooltipFieldTemplate pulls antd + @rjsf/utils at runtime
// (incl. the ESM-only @x0k/json-schema-merge), same reason
// ChainElementModification.test.tsx mocks field components instead.
jest.mock(
  "../../../../../src/components/modal/chain_element/DescriptionTooltipFieldTemplate",
  () => ({
    __esModule: true,
    DescriptionTooltipIcon: () => <span data-testid="tooltip-icon" />,
  }),
);

import JsonField from "../../../../../src/components/modal/chain_element/field/JsonField";

describe("JsonField", () => {
  beforeEach(() => {
    mockScript.mockClear();
  });

  it("should format compact JSON strings for display without mutating formData and preserve user edits verbatim", () => {
    const formData = '{"type":"object"}';
    const onChange = jest.fn();
    const fieldPathId = { path: ["properties", "validationSchema"] };

    const { rerender } = render(
      <JsonField
        {...({
          formData,
          onChange,
          fieldPathId,
          schema: {},
          uiSchema: {},
        } as unknown as FieldProps)}
      />,
    );

    expect(mockScript).toHaveBeenCalledTimes(1);
    expect(mockScript).toHaveBeenCalledWith(
      expect.objectContaining({
        value: '{\n  "type": "object"\n}',
        mode: "json",
      }),
      undefined,
    );
    expect(onChange).not.toHaveBeenCalled();

    const calledProps = mockScript.mock.calls[0][0] as unknown as {
      onChange: (value: string) => void;
    };
    expect(calledProps.onChange).toEqual(expect.any(Function));

    calledProps.onChange('{"type":"string"}');

    expect(onChange).toHaveBeenCalledTimes(1);
    expect(onChange).toHaveBeenCalledWith(
      '{"type":"string"}',
      fieldPathId.path,
    );

    rerender(
      <JsonField
        {...({
          formData: '{"type":"string"}',
          onChange,
          fieldPathId,
          schema: {},
          uiSchema: {},
        } as unknown as FieldProps)}
      />,
    );

    expect(mockScript).toHaveBeenLastCalledWith(
      expect.objectContaining({
        value: '{"type":"string"}',
        mode: "json",
      }),
      undefined,
    );
  });

  it("should preserve malformed JSON strings verbatim for display", () => {
    render(
      <JsonField
        {...({
          formData: "{not-json",
          onChange: jest.fn(),
          fieldPathId: { path: ["properties", "validationSchema"] },
          schema: {},
          uiSchema: {},
        } as unknown as FieldProps)}
      />,
    );

    expect(mockScript).toHaveBeenCalledWith(
      expect.objectContaining({
        value: "{not-json",
        mode: "json",
      }),
      undefined,
    );
  });

  it("should preserve 64-bit integer constraints when formatting for display and saving an unrelated edit", () => {
    const formData =
      '{"type":"integer","title":"Old","maximum":9223372036854775807}';
    const onChange = jest.fn();
    const fieldPathId = { path: ["properties", "validationSchema"] };

    render(
      <JsonField
        {...({
          formData,
          onChange,
          fieldPathId,
          schema: {},
          uiSchema: {},
        } as unknown as FieldProps)}
      />,
    );

    const displayedValue = (
      mockScript.mock.calls[0][0] as unknown as {
        value: string;
        onChange: (value: string) => void;
      }
    ).value;
    expect(displayedValue).toBe(
      '{\n  "type": "integer",\n  "title": "Old",\n  "maximum": 9223372036854775807\n}',
    );

    const editedValue = displayedValue.replace('"Old"', '"New"');
    (
      mockScript.mock.calls[0][0] as unknown as {
        onChange: (value: string) => void;
      }
    ).onChange(editedValue);

    expect(onChange).toHaveBeenCalledWith(
      '{\n  "type": "integer",\n  "title": "New",\n  "maximum": 9223372036854775807\n}',
      fieldPathId.path,
    );
  });

  it("should show the schema title when the title is set", () => {
    render(
      <JsonField
        {...({
          formData: "{}",
          onChange: jest.fn(),
          fieldPathId: { path: ["properties", "validationSchema"] },
          schema: { title: "Scheme" },
          uiSchema: {},
        } as unknown as FieldProps)}
      />,
    );

    expect(screen.getByText("Scheme")).toBeDefined();
  });
});
