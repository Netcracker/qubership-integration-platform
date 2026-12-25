/**
 * @jest-environment jsdom
 */

Object.defineProperty(window, "matchMedia", {
  writable: true,
  value: jest.fn().mockImplementation((query: string) => ({
    matches: false,
    media: query,
    onchange: null,
    addListener: jest.fn(),
    removeListener: jest.fn(),
    addEventListener: jest.fn(),
    removeEventListener: jest.fn(),
    dispatchEvent: jest.fn(),
  })),
});

import { describe, it, expect, beforeEach } from "@jest/globals";
import { render, fireEvent, waitFor, screen } from "@testing-library/react";
import { openSelect, getSelectTriggers } from "../helpers/antdSelect.ts";
import "@testing-library/jest-dom";
import type { FieldProps, RJSFSchema } from "@rjsf/utils";
import type { FormContext } from "../../src/components/modal/chain_element/ChainElementModificationContext";
import type {
  ResponseHandler,
  ResponseValidation,
  RequestValidation,
} from "../../src/components/modal/chain_element/field/CustomArrayField";

type ArrayItem = RequestValidation | ResponseValidation | ResponseHandler;

// --- Mocks ---

const mockGetOperationInfo = jest.fn();

jest.mock("../../src/api/api", () => ({
  api: {
    getOperationInfo: (...args: unknown[]): unknown =>
      mockGetOperationInfo(...args) as unknown,
  },
}));

jest.mock("../../src/icons/IconProvider", () => ({
  OverridableIcon: ({ name }: { name: string }) => (
    <span data-testid={`icon-${name}`} />
  ),
}));

jest.mock("../../src/hooks/useVSCodeTheme", () => ({
  useVSCodeTheme: () => ({
    isDark: false,
    colors: {},
    palette: { listHover: "#f0f6ff", buttonBg: "#0b66ff" },
  }),
}));

jest.mock("@monaco-editor/react", () => ({
  __esModule: true,
  Editor: (props: Record<string, unknown>) => (
    <textarea
      data-testid="monaco-editor"
      data-language={props.language}
      value={props.value as string}
      readOnly={(props.options as Record<string, unknown>)?.readOnly as boolean}
      onChange={(e) => {
        const onChangeProp = props.onChange as
          | ((v: string) => void)
          | undefined;
        onChangeProp?.(e.target.value);
      }}
    />
  ),
}));

jest.mock("monaco-editor", () => ({
  languages: {
    CompletionItemKind: { Variable: 0, Method: 1 },
    CompletionItemInsertTextRule: { InsertAsSnippet: 4 },
    getLanguages: () => [],
    register: jest.fn(),
    setMonarchTokensProvider: jest.fn(),
    registerCompletionItemProvider: jest.fn(),
  },
  editor: {},
}));

jest.mock("../../src/hooks/useMonacoTheme", () => ({
  useMonacoTheme: () => "vs",
  useMonacoEditorOptions: () => ({
    fontSize: 14,
    lineHeight: 20,
    fontFamily: "monospace",
    fontWeight: "normal",
  }),
  applyVSCodeThemeToMonaco: jest.fn(),
}));

jest.mock("../../src/components/mapper/Mapping", () => ({
  Mapping: ({
    elementId,
    onChange,
  }: {
    elementId: string;
    onChange?: (v: unknown) => void;
  }) => (
    <div data-testid="mapping-editor" data-element-id={elementId}>
      <button
        data-testid="mapping-change"
        onClick={() =>
          onChange?.({
            source: {},
            target: {},
            constants: [],
            actions: [{ id: "test" }],
          })
        }
      />
    </div>
  ),
}));

jest.mock("../../src/misc/protocol-utils", () => ({
  isHttpProtocol: (val: string) => val === "http" || val === "soap",
  isGraphqlProtocol: (val: string) => val === "graphql",
}));

jest.mock(
  "../../src/components/modal/chain_element/field/CustomArrayField.module.css",
  () => ({
    __esModule: true,
    default: {
      container: "container",
      leftColumn: "leftColumn",
      leftToolbar: "leftToolbar",
      rightColumn: "rightColumn",
      sectionTitle: "sectionTitle",
      listItem: "listItem",
      listItemActive: "listItemActive",
    },
  }),
);

import CustomArrayField from "../../src/components/modal/chain_element/field/CustomArrayField";

// --- Helpers ---

function makeProps(
  overrides: Partial<FieldProps<ArrayItem[], RJSFSchema, FormContext>> & {
    formContext?: Partial<FormContext>;
  } = {},
): FieldProps<ArrayItem[], RJSFSchema, FormContext> {
  const { formContext: fcOverrides, ...rest } = overrides;
  return {
    name: "after",
    formData: [],
    onChange: jest.fn(),
    disabled: false,
    readonly: false,
    schema: { type: "array" },
    registry: {
      formContext: {
        elementType: "service-call",
        integrationOperationProtocolType: "http",
        integrationOperationId: undefined,
        ...fcOverrides,
      },
    } as FieldProps<ArrayItem[], RJSFSchema, FormContext>["registry"],
    fieldPathId: { path: "root_after" },
    ...rest,
  } as FieldProps<ArrayItem[], RJSFSchema, FormContext>;
}

function makeResponseHandler(
  overrides: Partial<ResponseHandler> = {},
): ResponseHandler {
  return {
    code: "2xx",
    label: "2xx",
    id: "2xx",
    type: "none",
    wildcard: false,
    ...overrides,
  };
}

function makeResponseValidation(
  overrides: Partial<ResponseValidation> = {},
): ResponseValidation {
  return {
    code: "200",
    label: "200-application/json",
    id: "200-application/json",
    type: "responseValidation",
    contentType: "application/json",
    schema: '{"type":"object"}',
    ...overrides,
  };
}

function makeRequestValidation(
  overrides: Partial<RequestValidation> = {},
): RequestValidation {
  return {
    code: "200",
    label: "200-application/json",
    schema: '{"type":"object"}',
    ...overrides,
  };
}

// --- Tests ---

describe("CustomArrayField", () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockGetOperationInfo.mockResolvedValue({
      id: "op-1",
      specification: {},
      requestSchema: {},
      responseSchemas: {},
    });
  });

  describe("rendering", () => {
    it("renders empty state with Add button and Select", () => {
      const { container } = render(<CustomArrayField {...makeProps()} />);

      expect(screen.getByText("Add")).toBeTruthy();
      expect(container.querySelector(".ant-select")).toBeTruthy();
    });

    it("renders list items from formData", () => {
      const props = makeProps({
        formData: [
          makeResponseHandler({ label: "2xx" }),
          makeResponseHandler({ code: "4xx", label: "4xx", id: "4xx" }),
        ],
      });

      const { container } = render(<CustomArrayField {...props} />);

      expect(container.textContent).toContain("2xx");
      expect(container.textContent).toContain("4xx");
    });

    it("selects first item by default when formData is not empty", () => {
      const handler = makeResponseHandler({ type: "none" });
      const props = makeProps({ formData: [handler] });

      const { container } = render(<CustomArrayField {...props} />);

      expect(container.textContent).toContain("Action");
    });

    it("does not render right panel when formData is empty", () => {
      const { container } = render(<CustomArrayField {...makeProps()} />);

      expect(container.textContent).not.toContain("Action");
      expect(container.textContent).not.toContain("Schema");
    });

    it("renders delete button for each item", () => {
      const props = makeProps({
        formData: [
          makeResponseHandler({ label: "2xx" }),
          makeResponseHandler({ code: "4xx", label: "4xx", id: "4xx" }),
        ],
      });

      render(<CustomArrayField {...props} />);

      const deleteIcons = screen.getAllByTestId("icon-delete");
      expect(deleteIcons).toHaveLength(2);
    });
  });

  describe("handler mode (non-readOnly)", () => {
    it("shows Action selector when handler item is selected", () => {
      const handler = makeResponseHandler({ type: "none" });
      const props = makeProps({ formData: [handler] });

      const { container } = render(<CustomArrayField {...props} />);

      expect(container.textContent).toContain("Action");
    });

    it("shows Script editor when action type is 'script'", () => {
      const handler = makeResponseHandler({
        type: "script",
        script: "println 'hi'",
      });
      const props = makeProps({ formData: [handler] });

      const { container } = render(<CustomArrayField {...props} />);

      expect(container.textContent).toContain("Script");
      const editor = screen.getByTestId("monaco-editor");
      expect(editor).toBeTruthy();
      expect(editor).toHaveValue("println 'hi'");
    });

    it("shows Mapper when action type is 'mapper-2'", () => {
      const handler = makeResponseHandler({ type: "mapper-2" });
      const props = makeProps({ formData: [handler] });

      render(<CustomArrayField {...props} />);

      expect(screen.getByTestId("mapping-editor")).toBeTruthy();
    });

    it("does not show Script or Mapper when action type is 'none'", () => {
      const handler = makeResponseHandler({ type: "none" });
      const props = makeProps({ formData: [handler] });

      const { container } = render(<CustomArrayField {...props} />);

      expect(container.textContent).not.toContain("Script");
      expect(container.textContent).not.toContain("Mapper");
    });

    it("provides default code options for http protocol", () => {
      const props = makeProps({
        formContext: {
          integrationOperationProtocolType: "http",
        },
      });

      const { container } = render(<CustomArrayField {...props} />);

      // The Select should not be disabled (has options)
      const select = container.querySelector(".ant-select");
      expect(select).toBeTruthy();
      expect(select?.classList.contains("ant-select-disabled")).toBeFalsy();
    });

    it("offers the Default handler and wildcards for graphql protocol", async () => {
      const props = makeProps({
        formContext: { integrationOperationProtocolType: "graphql" },
      });

      const { container } = render(<CustomArrayField {...props} />);

      const select = container.querySelector(".ant-select");
      expect(select?.classList.contains("ant-select-disabled")).toBeFalsy();
      openSelect(container);

      await waitFor(() => {
        for (const title of ["1xx", "2xx", "3xx", "4xx", "5xx", "Default"]) {
          expect(screen.getByTitle(title)).toBeTruthy();
        }
      });
    });

    it("does not touch errorThrowing when a Default handler is added or deleted", async () => {
      const updateContext = jest.fn();
      const onChange = jest.fn();
      const props = makeProps({
        onChange,
        formContext: {
          integrationOperationProtocolType: "http",
          updateContext,
        },
      });

      const { container } = render(<CustomArrayField {...props} />);
      openSelect(container);
      await waitFor(() => expect(screen.getByTitle("Default")).toBeTruthy());
      fireEvent.click(screen.getByTitle("Default"));
      fireEvent.click(screen.getByText("Add"));
      expect(onChange).toHaveBeenCalled();

      const withDefault = makeProps({
        formData: [
          makeResponseHandler({
            code: "default",
            label: "Default",
            id: "default",
          }),
        ],
        formContext: {
          integrationOperationProtocolType: "http",
          updateContext,
        },
      });
      render(<CustomArrayField {...withDefault} />);
      fireEvent.click(screen.getByTestId("icon-delete"));

      for (const [arg] of updateContext.mock.calls) {
        expect(arg).not.toHaveProperty("errorThrowing");
      }
    });

    it("provides empty code options for non-http protocol", () => {
      const props = makeProps({
        formContext: {
          integrationOperationProtocolType: "kafka",
        },
      });

      const { container } = render(<CustomArrayField {...props} />);

      const select = container.querySelector(".ant-select");
      expect(select?.classList.contains("ant-select-disabled")).toBeTruthy();
    });
  });

  describe("readOnly mode", () => {
    it("enters readOnly mode for async-api-trigger elements", () => {
      const item = makeRequestValidation();
      const props = makeProps({
        formData: [item],
        formContext: {
          elementType: "async-api-trigger",
        },
      });

      const { container } = render(<CustomArrayField {...props} />);

      // readOnly mode shows Schema, not Action
      expect(container.textContent).toContain("Schema");
      expect(container.textContent).not.toContain("Action");
    });

    it("enters readOnly mode for afterValidation field name", () => {
      const item = makeResponseValidation();
      const props = makeProps({
        name: "afterValidation",
        formData: [item],
        formContext: {
          elementType: "service-call",
        },
      });

      const { container } = render(<CustomArrayField {...props} />);

      expect(container.textContent).toContain("Schema");
      expect(container.textContent).not.toContain("Action");
    });

    it("renders schema in readOnly json mode", () => {
      const item = makeRequestValidation({ schema: '{"foo":"bar"}' });
      const props = makeProps({
        formData: [item],
        formContext: { elementType: "async-api-trigger" },
      });

      render(<CustomArrayField {...props} />);

      const editor = screen.getByTestId("monaco-editor");
      expect(editor).toHaveAttribute("data-language", "json");
      expect(editor).toHaveValue('{\n  "foo": "bar"\n}');
    });
  });

  describe("adding items", () => {
    it("Add button is disabled when no code is selected", () => {
      render(<CustomArrayField {...makeProps()} />);

      const addButton = screen.getByText("Add").closest("button")!;
      expect(addButton).toBeDisabled();
    });

    it("calls onChange with new ResponseHandler when adding in handler mode", async () => {
      const onChange = jest.fn();
      const props = makeProps({
        onChange,
        formContext: { integrationOperationProtocolType: "http" },
      });

      const { container } = render(<CustomArrayField {...props} />);

      // Open the Select dropdown and choose "2xx"
      openSelect(container);

      await waitFor(() => {
        expect(screen.getByTitle("2xx")).toBeTruthy();
      });

      fireEvent.click(screen.getByTitle("2xx"));

      // Click Add
      fireEvent.click(screen.getByText("Add"));

      expect(onChange).toHaveBeenCalledWith(
        [
          expect.objectContaining({
            code: "200..299",
            label: "2xx",
            id: "200..299",
            type: "none",
            wildcard: true,
          }),
        ],
        "root_after",
      );
    });

    it.each(["Add", "Enter"])(
      "adds a code missing from the specification with %s",
      (action) => {
        const onChange = jest.fn();
        const props = makeProps({
          onChange,
          formContext: {
            integrationOperationId: "op-123",
            operationResponseSchemas: { "200": null },
          },
        });
        render(<CustomArrayField {...props} />);

        const input = screen.getByRole("combobox");
        fireEvent.change(input, { target: { value: "418" } });
        if (action === "Enter") {
          fireEvent.keyDown(input, { key: "Enter" });
        } else {
          fireEvent.click(screen.getByRole("button", { name: "Add" }));
        }

        expect(onChange).toHaveBeenCalledWith(
          [
            {
              code: "418",
              id: "418",
              label: "418",
              type: "none",
              wildcard: false,
            },
          ],
          "root_after",
        );
        expect(input).toHaveValue("");
      },
    );

    it("disables Add when the typed value is not a response code", () => {
      render(<CustomArrayField {...makeProps()} />);

      const input = screen.getByRole("combobox");
      fireEvent.change(input, { target: { value: "20" } });

      expect(screen.getByRole("button", { name: "Add" })).toBeDisabled();
    });

    it("does not add a typed code that already has a handler", () => {
      const onChange = jest.fn();
      const existing = makeResponseHandler({
        code: "418",
        label: "418",
        id: "418",
      });
      const props = makeProps({
        formData: [existing],
        onChange,
      });
      render(<CustomArrayField {...props} />);

      const input = screen.getAllByRole("combobox")[0];
      fireEvent.change(input, { target: { value: "418" } });
      expect(screen.getByRole("button", { name: "Add" })).toBeDisabled();
      fireEvent.keyDown(input, { key: "Enter" });

      expect(onChange).not.toHaveBeenCalled();
    });
  });

  describe("deleting items", () => {
    it("calls onChange without the deleted item", () => {
      const onChange = jest.fn();
      const items = [
        makeResponseHandler({ code: "2xx", label: "2xx", id: "2xx" }),
        makeResponseHandler({ code: "4xx", label: "4xx", id: "4xx" }),
      ];
      const props = makeProps({ formData: items, onChange });

      render(<CustomArrayField {...props} />);

      const deleteButtons = screen.getAllByTestId("icon-delete");
      // Delete first item
      fireEvent.click(deleteButtons[0].closest("button")!);

      expect(onChange).toHaveBeenCalledWith(
        [expect.objectContaining({ code: "4xx" })],
        "root_after",
      );
    });

    it("selects first remaining item after deleting selected item", () => {
      const onChange = jest.fn();
      const items = [
        makeResponseHandler({ code: "2xx", label: "2xx", id: "2xx" }),
        makeResponseHandler({
          code: "4xx",
          label: "4xx",
          id: "4xx",
          type: "script",
          script: "test",
        }),
      ];
      const props = makeProps({ formData: items, onChange });

      const { container } = render(<CustomArrayField {...props} />);

      // Initially first item is selected — Action panel visible
      expect(container.textContent).toContain("Action");

      const deleteButtons = screen.getAllByTestId("icon-delete");
      // Delete first item (the selected one)
      fireEvent.click(deleteButtons[0].closest("button")!);

      // onChange should have been called with the remaining item
      expect(onChange).toHaveBeenCalledWith(
        [expect.objectContaining({ code: "4xx" })],
        "root_after",
      );
    });

    it("returns code to available options after deletion in handler mode", () => {
      const onChange = jest.fn();
      const items = [
        makeResponseHandler({ code: "2xx", label: "2xx", id: "2xx" }),
      ];
      const props = makeProps({
        formData: items,
        onChange,
        formContext: { integrationOperationProtocolType: "http" },
      });

      const { container } = render(<CustomArrayField {...props} />);

      const deleteButton = screen.getByTestId("icon-delete").closest("button")!;
      fireEvent.click(deleteButton);

      expect(onChange).toHaveBeenCalled();
      // After deletion, the code should be returned to available codes
      // We verify this indirectly - the Select should not be disabled
      const select = container.querySelector(".ant-select");
      expect(select?.classList.contains("ant-select-disabled")).toBeFalsy();
    });
  });

  describe("selecting items", () => {
    it("shows details of clicked item", () => {
      const items = [
        makeResponseHandler({
          code: "2xx",
          label: "2xx",
          id: "2xx",
          type: "none",
        }),
        makeResponseHandler({
          code: "4xx",
          label: "4xx",
          id: "4xx",
          type: "script",
          script: "println 'error'",
        }),
      ];
      const props = makeProps({ formData: items });

      const { container } = render(<CustomArrayField {...props} />);

      // Click second item
      const listItems = container.querySelectorAll(".ant-list-item");
      fireEvent.click(listItems[1]);

      // Should show Script section for the script handler
      expect(container.textContent).toContain("Script");
    });
  });

  describe("action type change", () => {
    it("calls onChange when action type is changed", async () => {
      const onChange = jest.fn();
      const handler = makeResponseHandler({ type: "none" });
      const props = makeProps({ formData: [handler], onChange });

      const { container } = render(<CustomArrayField {...props} />);

      // Find the Action select (second select on the page, after the code select)
      // [0] = code select in toolbar, [1] = action select
      const actionSelect = getSelectTriggers(container)[1];
      expect(actionSelect).toBeTruthy();

      fireEvent.mouseDown(actionSelect);

      await waitFor(() => {
        expect(screen.getByText("Scripting")).toBeTruthy();
      });

      fireEvent.click(screen.getByText("Scripting"));

      expect(onChange).toHaveBeenCalledWith(
        [expect.objectContaining({ type: "script" })],
        "root_after",
      );
    });
  });

  describe("disabled and readonly states", () => {
    it("disables Add button when field is disabled", () => {
      const props = makeProps({ disabled: true });
      render(<CustomArrayField {...props} />);

      const addButton = screen.getByText("Add").closest("button")!;
      expect(addButton).toBeDisabled();
    });

    it("disables Add button when field is readonly", () => {
      const props = makeProps({ readonly: true });
      render(<CustomArrayField {...props} />);

      const addButton = screen.getByText("Add").closest("button")!;
      expect(addButton).toBeDisabled();
    });

    it("disables delete buttons when field is disabled", () => {
      const items = [makeResponseHandler()];
      const props = makeProps({ formData: items, disabled: true });

      render(<CustomArrayField {...props} />);

      const deleteButton = screen.getByTestId("icon-delete").closest("button")!;
      expect(deleteButton).toBeDisabled();
    });

    it("disables Select when field is disabled", () => {
      const props = makeProps({ disabled: true });
      const { container } = render(<CustomArrayField {...props} />);

      const select = container.querySelector(".ant-select");
      expect(select?.classList.contains("ant-select-disabled")).toBeTruthy();
    });
  });

  describe("schemas from FormContext (no direct API call)", () => {
    it("does not call getOperationInfo — schemas come from FormContext", () => {
      const props = makeProps({
        formContext: {
          integrationOperationId: "op-123",
          integrationOperationProtocolType: "http",
          operationResponseSchemas: {
            "200": { "application/json": { type: "object" } },
          },
        },
      });

      render(<CustomArrayField {...props} />);

      // Centralized loader in SystemOperationField populates context;
      // CustomArrayField no longer makes its own request.
      expect(mockGetOperationInfo).not.toHaveBeenCalled();
    });

    it("populates available codes from FormContext responseSchemas in handler mode", async () => {
      const props = makeProps({
        formContext: {
          integrationOperationId: "op-123",
          integrationOperationProtocolType: "http",
          operationResponseSchemas: {
            "200": { "application/json": { type: "object" } },
            "404": { "application/json": { type: "string" } },
          },
        },
      });

      const { container } = render(<CustomArrayField {...props} />);

      await waitFor(() => {
        const select = container.querySelector(".ant-select");
        expect(select?.classList.contains("ant-select-disabled")).toBeFalsy();
      });
    });

    it("populates validation schemas for readOnly mode (afterValidation)", async () => {
      const props = makeProps({
        name: "afterValidation",
        formContext: {
          elementType: "service-call",
          integrationOperationId: "op-123",
          integrationOperationProtocolType: "http",
          operationResponseSchemas: {
            "200": { "application/json": { type: "object", title: "Success" } },
          },
        },
      });

      const { container } = render(<CustomArrayField {...props} />);

      await waitFor(() => {
        const select = container.querySelector(".ant-select");
        expect(select?.classList.contains("ant-select-disabled")).toBeFalsy();
      });
    });

    it("populates validation schemas for async-api-trigger", async () => {
      const props = makeProps({
        formContext: {
          elementType: "async-api-trigger",
          integrationOperationId: "op-123",
          operationResponseSchemas: {
            "200": { type: "object" },
          },
        },
      });

      const { container } = render(<CustomArrayField {...props} />);

      await waitFor(() => {
        const select = container.querySelector(".ant-select");
        expect(select?.classList.contains("ant-select-disabled")).toBeFalsy();
      });
    });

    it("offers only 2xx JSON validations", async () => {
      const props = makeProps({
        name: "afterValidation",
        formContext: {
          elementType: "service-call",
          integrationOperationId: "op-123",
          integrationOperationProtocolType: "http",
          operationResponseSchemas: {
            "200": {
              "application/json": {},
              "application/xml": {},
              "*/*": {},
            },
            "201": { "application/problem+json": {} },
            "400": { "application/json": {} },
            "404": null,
          },
        },
      });

      const { container } = render(<CustomArrayField {...props} />);
      openSelect(container);

      await waitFor(() => {
        expect(screen.getByTitle("200-application/json")).toBeTruthy();
      });
      const titles = Array.from(
        document.querySelectorAll(".ant-select-item-option"),
      ).map((e) => e.getAttribute("title"));
      expect(titles.sort()).toEqual(
        [
          "200-*/*",
          "200-application/json",
          "201-application/problem+json",
        ].sort(),
      );
    });

    it("filters out already-used codes from available codes", async () => {
      const existing = makeResponseValidation({
        code: "200",
        label: "200-application/json",
        id: "200-application/json",
      });

      const props = makeProps({
        name: "afterValidation",
        formData: [existing],
        formContext: {
          elementType: "service-call",
          integrationOperationId: "op-123",
          integrationOperationProtocolType: "http",
          operationResponseSchemas: {
            "200": { "application/json": { type: "object" } },
            "201": { "application/json": { type: "object" } },
            "400": { "application/json": { type: "string" } },
          },
        },
      });

      const { container } = render(<CustomArrayField {...props} />);
      openSelect(container);

      await waitFor(() => {
        expect(screen.getByTitle("201-application/json")).toBeTruthy();
      });
      expect(screen.queryByTitle("200-application/json")).toBeNull();
      expect(screen.queryByTitle("400-application/json")).toBeNull();
    });
  });

  describe("auto-apply response schema to inline mapper-2 Mapping", () => {
    it("auto-fills source.body for a mapper-2 handler when body is empty", async () => {
      const onChange = jest.fn();
      const handler = makeResponseHandler({
        code: "200",
        label: "200",
        id: "200",
        type: "mapper-2",
        mappingDescription: undefined,
      });
      const props = makeProps({
        formData: [handler],
        onChange,
        formContext: {
          integrationOperationId: "op-1",
          integrationOperationProtocolType: "http",
          operationResponseSchemas: {
            "200": {
              "application/json": {
                type: "object",
                properties: { id: { type: "string" } },
              },
            },
          },
        },
      });

      render(<CustomArrayField {...props} />);

      await waitFor(() => {
        expect(onChange).toHaveBeenCalled();
      });

      const calls = onChange.mock.calls as unknown as unknown[][];
      const lastCallArray = calls.at(-1)?.[0] as ArrayItem[] | undefined;
      const updated = lastCallArray?.[0] as ResponseHandler;
      expect(updated?.mappingDescription?.source.body).toBeTruthy();
      expect(updated?.mappingDescription?.source.body?.name).toBe("object");
    });

    it("does not overwrite source.body if it's already populated", async () => {
      const onChange = jest.fn();
      const handler = makeResponseHandler({
        code: "200",
        label: "200",
        id: "200",
        type: "mapper-2",
        mappingDescription: {
          source: {
            headers: [],
            properties: [],
            // Existing user data — must not be replaced silently.
            body: { name: "string" } as unknown as Record<string, unknown>,
          },
          target: { headers: [], properties: [], body: null },
          constants: [],
          actions: [],
        } as unknown as ResponseHandler["mappingDescription"],
      });
      const props = makeProps({
        formData: [handler],
        onChange,
        formContext: {
          integrationOperationId: "op-1",
          integrationOperationProtocolType: "http",
          operationResponseSchemas: {
            "200": {
              "application/json": { type: "object" },
            },
          },
        },
      });

      render(<CustomArrayField {...props} />);

      // Let any pending effects flush.
      await new Promise((resolve) => setTimeout(resolve, 10));

      // No onChange should be triggered — user's existing mapping is preserved.
      expect(onChange).not.toHaveBeenCalled();
    });

    it("does nothing when handler is not mapper-2 yet", async () => {
      const onChange = jest.fn();
      const handler = makeResponseHandler({
        code: "200",
        label: "200",
        id: "200",
        type: "none",
      });
      const props = makeProps({
        formData: [handler],
        onChange,
        formContext: {
          integrationOperationId: "op-1",
          integrationOperationProtocolType: "http",
          operationResponseSchemas: {
            "200": { "application/json": { type: "object" } },
          },
        },
      });

      render(<CustomArrayField {...props} />);
      await new Promise((resolve) => setTimeout(resolve, 10));

      expect(onChange).not.toHaveBeenCalled();
    });
  });

  describe("type guard: hasSchema", () => {
    it("shows Schema section for items with schema property in readOnly mode", () => {
      const item = makeRequestValidation({
        schema: '{"description":"test schema"}',
      });
      const props = makeProps({
        formData: [item],
        formContext: { elementType: "async-api-trigger" },
      });

      const { container } = render(<CustomArrayField {...props} />);

      expect(container.textContent).toContain("Schema");

      const editor = screen.getByTestId("monaco-editor");
      expect(editor).toHaveValue('{\n  "description": "test schema"\n}');
    });

    it("formats non-string inline schema objects for async-api-trigger without crashing", () => {
      const asyncItem = makeRequestValidation({
        schema: { type: "object" } as unknown as string,
      });
      render(
        <CustomArrayField
          {...makeProps({
            formData: [asyncItem],
            formContext: { elementType: "async-api-trigger" },
          })}
        />,
      );

      expect(screen.getByTestId("monaco-editor")).toHaveValue(
        '{\n  "type": "object"\n}',
      );
    });

    it("formats non-string inline schema objects for service-call without crashing", () => {
      const serviceItem = makeResponseValidation({
        schema: { type: "string" } as unknown as string,
      });
      render(
        <CustomArrayField
          {...makeProps({
            name: "afterValidation",
            formData: [serviceItem],
            formContext: { elementType: "service-call" },
          })}
        />,
      );

      expect(screen.getByTestId("monaco-editor")).toHaveValue(
        '{\n  "type": "string"\n}',
      );
    });

    it("renders formatted values when switching between object, boolean, null, and string entries", () => {
      const items = [
        makeRequestValidation({
          code: "Obj",
          label: "Obj",
          schema: { type: "object" } as unknown as string,
        }),
        makeRequestValidation({
          code: "Bool",
          label: "Bool",
          schema: true as unknown as string,
        }),
        makeRequestValidation({
          code: "Null",
          label: "Null",
          schema: null as unknown as string,
        }),
        makeRequestValidation({
          code: "Str",
          label: "Str",
          schema: '{"type":"string"}',
        }),
      ];
      render(
        <CustomArrayField
          {...makeProps({
            formData: items,
            formContext: { elementType: "async-api-trigger" },
          })}
        />,
      );

      expect(screen.getByTestId("monaco-editor")).toHaveValue(
        '{\n  "type": "object"\n}',
      );

      fireEvent.click(screen.getByText("Bool"));
      expect(screen.getByTestId("monaco-editor")).toHaveValue("true");

      fireEvent.click(screen.getByText("Null"));
      expect(screen.getByTestId("monaco-editor")).toHaveValue("");

      fireEvent.click(screen.getByText("Str"));
      expect(screen.getByTestId("monaco-editor")).toHaveValue(
        '{\n  "type": "string"\n}',
      );
    });

    it("renders an empty editor when inline schema is null", () => {
      const nullSchemaItem = makeRequestValidation({
        schema: null as unknown as string,
      });
      render(
        <CustomArrayField
          {...makeProps({
            formData: [nullSchemaItem],
            formContext: { elementType: "async-api-trigger" },
          })}
        />,
      );

      expect(screen.getByTestId("monaco-editor")).toHaveValue("");
    });
  });
});
