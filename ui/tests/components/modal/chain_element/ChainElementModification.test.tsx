/**
 * @jest-environment jsdom
 */
import React from "react";
import {
  act,
  render,
  screen,
  waitFor,
  within,
  fireEvent,
} from "@testing-library/react";
import "@testing-library/jest-dom";
import type { ChainGraphNode } from "../../../../src/components/graph/nodes/ChainGraphNodeTypes";
import type { UserPermissions } from "../../../../src/permissions/types";
import { UserPermissionsContext } from "../../../../src/permissions/UserPermissionsContext";
import { ChainElementModification } from "../../../../src/components/modal/chain_element/ChainElementModification";
import { ChainContext } from "../../../../src/pages/ChainPage";
import { jest } from "@jest/globals";

jest.mock("@monaco-editor/react", () => ({
  __esModule: true,
  Editor: (props: Record<string, unknown>) => {
    return <div data-testid="monaco-editor" data-language={props.language} />;
  },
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

Object.defineProperty(globalThis, "matchMedia", {
  writable: true,
  value: jest.fn().mockImplementation(((query: string) => ({
    matches: false,
    media: query,
    onchange: null,
    addListener: jest.fn(),
    removeListener: jest.fn(),
    addEventListener: jest.fn(),
    removeEventListener: jest.fn(),
    dispatchEvent: jest.fn(),
  })) as (...args: unknown[]) => unknown),
});

const mockCloseContainingModal = jest.fn();
jest.mock("../../../../src/ModalContextProvider", () => ({
  useModalContext: () => ({ closeContainingModal: mockCloseContainingModal }),
}));

const mockUpdateElement = jest.fn<(...args: unknown[]) => Promise<unknown>>();
mockUpdateElement.mockResolvedValue({
  id: "el-1",
  name: "My Script",
  description: "",
  type: "script",
  properties: {},
});
jest.mock("../../../../src/hooks/useElement", () => ({
  useElement: () => ({ updateElement: mockUpdateElement }),
}));

const mockGetElements = jest.fn<(...args: unknown[]) => Promise<unknown>>();

const mockGetOperationInfo =
  jest.fn<(...args: unknown[]) => Promise<unknown>>();
mockGetOperationInfo.mockResolvedValue({
  id: "op-any",
  specification: {},
  requestSchema: {},
  responseSchemas: {},
});
jest.mock("../../../../src/api/api", () => ({
  api: {
    getElements: (...args: unknown[]) => mockGetElements(...args),
    getOperationInfo: (id: string): Promise<unknown> =>
      mockGetOperationInfo(id),
  },
}));

const mockNotificationService = {
  errorWithDetails: jest.fn(),
  requestFailed: jest.fn(),
};
jest.mock("../../../../src/hooks/useNotificationService", () => ({
  useNotificationService: () => mockNotificationService,
}));

const mockOpenElementDoc = jest.fn();
jest.mock("../../../../src/hooks/useDocumentation", () => ({
  useDocumentation: () => ({ openElementDoc: mockOpenElementDoc }),
}));

const mockShowModal =
  jest.fn<(args: { component: React.ReactElement<any> }) => void>();
jest.mock("../../../../src/Modals", () => ({
  useModalsContext: () => ({ showModal: mockShowModal }),
}));

jest.mock("../../../../src/hooks/useLibraryElement", () => ({
  useLibraryElement: () => ({
    isLoading: false,
    libraryElement: { title: "Script" },
  }),
}));

const mockScriptSchema =
  "type: object\ntitle: Script\ndescription: Script element\nproperties:\n  type:\n    type: string\n  name:\n    type: string\n  description:\n    type: string\n  properties:\n    type: object\nrequired: [type]";

const defaultSchemaModules = {
  script: mockScriptSchema,
};

let schemaModulesOverride: Record<string, string> | null = null;
let formContextShouldAutoUpdateOnMount = false;

jest.mock(
  "../../../../src/components/modal/chain_element/ChainElementModificationContext",
  () => {
    const actual = jest.requireActual<
      typeof import("../../../../src/components/modal/chain_element/ChainElementModificationContext")
    >(
      "../../../../src/components/modal/chain_element/ChainElementModificationContext",
    );

    return {
      ...actual,
      buildFormContextFromProperties: (
        formProperties: Record<string, unknown>,
        elementType: string,
        chainId: string,
        updateContextCallback: (
          updatedProperties: Record<string, unknown>,
        ) => void,
      ) => {
        const context = actual.buildFormContextFromProperties(
          formProperties,
          elementType,
          chainId,
          updateContextCallback,
        );

        if (formContextShouldAutoUpdateOnMount) {
          setTimeout(() => {
            updateContextCallback({ integrationSpecificationId: "auto-spec" });
          }, 10);
        }

        return context;
      },
    };
  },
);

jest.mock(
  "../../../../src/components/modal/chain_element/chainElementSchemaModules",
  () => ({
    getSchemaModules: () => schemaModulesOverride ?? defaultSchemaModules,
  }),
);

jest.mock("@rjsf/validator-ajv8", () => ({
  __esModule: true,
  default: {
    validateFormData: () => ({ errors: [] }),
  },
}));

jest.mock(
  "../../../../src/components/modal/chain_element/DescriptionTooltipFieldTemplate",
  () => ({
    __esModule: true,
    default: ({ children }: { children?: React.ReactNode }) => (
      <div data-testid="field-template">{children}</div>
    ),
  }),
);

jest.mock(
  "../../../../src/components/modal/chain_element/field/MappingField",
  () => ({
    __esModule: true,
    default: () => <div data-testid="mapping-field" />,
  }),
);

jest.mock(
  "../../../../src/components/modal/chain_element/field/CustomArrayField",
  () => ({
    __esModule: true,
    default: () => <div data-testid="custom-array-field" />,
  }),
);

jest.mock(
  "../../../../src/components/modal/chain_element/field/ScriptField",
  () => ({
    __esModule: true,
    default: () => <div data-testid="script-field" />,
  }),
);

jest.mock(
  "../../../../src/components/modal/chain_element/field/JsonField",
  () => ({
    __esModule: true,
    default: () => <div data-testid="json-field" />,
  }),
);

jest.mock(
  "../../../../src/components/modal/chain_element/field/CustomOneOfField",
  () => ({
    __esModule: true,
    default: () => <div data-testid="custom-one-of-field" />,
  }),
);

let formMockOnMountChangeMode: "none" | "same" | "dirty" = "none";
jest.mock("@rjsf/antd", () => {
  const FormMock = React.forwardRef<
    { validateForm?: () => void },
    {
      schema?: unknown;
      formData?: unknown;
      onChange?: (e: { formData?: unknown }) => void;
      onClickCapture?: React.MouseEventHandler<HTMLFormElement>;
      onKeyDownCapture?: React.KeyboardEventHandler<HTMLFormElement>;
      onMouseDownCapture?: React.MouseEventHandler<HTMLFormElement>;
    }
  >(
    (
      {
        schema,
        formData,
        onChange,
        onClickCapture,
        onKeyDownCapture,
        onMouseDownCapture,
      },
      ref,
    ) => {
      React.useImperativeHandle(ref, () => ({ validateForm: () => {} }));
      const firedRef = React.useRef(false);
      React.useEffect(() => {
        if (firedRef.current || !onChange) return;
        if (formMockOnMountChangeMode === "same") {
          firedRef.current = true;
          onChange({ formData });
        } else if (formMockOnMountChangeMode === "dirty") {
          firedRef.current = true;
          onChange({
            formData: { ...(formData as object), __testDirty: true },
          });
        }
      }, [formData, onChange]);
      return (
        <form
          data-testid="rjsf-form"
          id="elementModificationForm"
          onClickCapture={onClickCapture}
          onKeyDownCapture={onKeyDownCapture}
          onMouseDownCapture={onMouseDownCapture}
        >
          <button
            type="button"
            data-testid="rjsf-user-change"
            onClick={() =>
              onChange?.({
                formData: { ...(formData as object), __testDirty: true },
              })
            }
          />
          {schema && formData ? "Form" : null}
        </form>
      );
    },
  );
  FormMock.displayName = "FormMock";
  return {
    __esModule: true,
    default: FormMock,
  };
});

jest.mock("../../../../src/icons/IconProvider", () => ({
  OverridableIcon: ({ name }: { name: string }) => (
    <span data-testid="icon" data-icon={name} />
  ),
}));

jest.mock("../../../../src/components/modal/FullscreenButton", () => ({
  FullscreenButton: ({ onClick }: { onClick?: () => void }) => (
    <button data-testid="fullscreen-btn" type="button" onClick={onClick} />
  ),
}));

jest.mock("../../../../src/components/InlineEdit.module.css", () => ({
  __esModule: true,
  default: {
    inlineEditValueWrap: "inline-edit-value-wrap",
    inlineEditButtons: "inline-edit-buttons",
    inlineEditFormWrap: "inline-edit-form-wrap",
  },
}));

jest.mock(
  "../../../../src/components/modal/chain_element/ChainElementModification.module.css",
  () => ({
    __esModule: true,
    default: {
      modal: "modal",
      "modal-fullscreen": "modal-fullscreen",
      "modal-body": "modal-body",
      "modal-body-fullscreen": "modal-body-fullscreen",
      "modal-footer": "modal-footer",
      "modal-header": "modal-header",
      "parameters-form": "parameters-form",
      "element-name-edit-wrapper": "element-name-edit-wrapper",
      "element-name-inline-editor": "element-name-inline-editor",
      "element-name-input": "element-name-input",
      "modal-title-name": "modal-title-name",
      "modal-title-type": "modal-title-type",
      "element-name-edit-icon": "element-name-edit-icon",
      "element-name-inline-viewer": "element-name-inline-viewer",
    },
  }),
);

const mockNode: ChainGraphNode = {
  id: "el-1",
  data: {
    elementType: "script",
    label: "My Script",
    description: "",
    properties: { common: [], advanced: [], hidden: [], unknown: [] },
    typeTitle: "Script",
  },
  parentId: undefined,
  position: { x: 0, y: 0 },
  type: "unit",
};

const defaultProps = {
  node: mockNode,
  chainId: "chain-1",
  elementId: "el-1",
  onSubmit: jest.fn(),
  onClose: jest.fn(),
};

function renderWithPermissions(
  permissions: UserPermissions,
  props = defaultProps,
) {
  return render(
    <UserPermissionsContext.Provider value={permissions}>
      <ChainElementModification {...props} />
    </UserPermissionsContext.Provider>,
  );
}

describe("ChainElementModification", () => {
  beforeEach(() => {
    jest.clearAllMocks();
    formMockOnMountChangeMode = "none";
    formContextShouldAutoUpdateOnMount = false;
    schemaModulesOverride = null;
    mockUpdateElement.mockResolvedValue({
      id: "el-1",
      name: "My Script",
      description: "",
      type: "script",
      properties: {},
    });
  });

  const notifyWrite = async () => {
    await act(async () => {
      window.dispatchEvent(
        new CustomEvent("qip-catalog-changed", {
          detail: { chainIds: ["chain-1"], chainsListChanged: true },
        }),
      );
    });
  };

  it("updates a pristine element after a confirmed catalog write", async () => {
    mockGetElements.mockResolvedValue([
      { id: "el-1", type: "script", name: "Updated script", properties: {} },
    ]);
    renderWithPermissions({ chain: ["update"] });
    await screen.findByText("My Script");
    await notifyWrite();
    await screen.findByText("Updated script");
    expect(mockUpdateElement).not.toHaveBeenCalled();
  });

  it("preserves an inline name draft when catalog data changes", async () => {
    mockGetElements.mockResolvedValue([
      { id: "el-1", type: "script", name: "Updated script", properties: {} },
    ]);
    renderWithPermissions({ chain: ["update"] });
    fireEvent.click(await screen.findByRole("button", { name: "Edit name" }));
    fireEvent.change(screen.getByTestId("element-name-input"), {
      target: { value: "My unsaved name" },
    });
    await notifyWrite();
    await screen.findByText(
      "This element changed in the catalog. Your draft is preserved.",
    );
    expect(screen.getByTestId("element-name-input")).toHaveValue(
      "My unsaved name",
    );
    expect(mockUpdateElement).not.toHaveBeenCalled();
  });

  it("keeps the form and prevents saving after the element is deleted", async () => {
    mockGetElements.mockResolvedValue([]);
    renderWithPermissions({ chain: ["update"] });
    await screen.findByText("My Script");
    await notifyWrite();
    await waitFor(() =>
      expect(screen.getByRole("button", { name: "Save" })).toBeDisabled(),
    );
    expect(mockCloseContainingModal).not.toHaveBeenCalled();
    expect(mockUpdateElement).not.toHaveBeenCalled();
  });

  it("renders modal with name and type in header", async () => {
    renderWithPermissions({ chain: ["update"] });

    await waitFor(() => {
      expect(screen.getByRole("dialog")).toBeInTheDocument();
    });

    expect(screen.getByText("My Script")).toBeInTheDocument();
    expect(screen.getByText("Script")).toBeInTheDocument();
  });

  it("should keep Parameters last after schema-specific tabs", async () => {
    schemaModulesOverride = {
      "mcp-trigger": `type: object
title: MCP Trigger
properties:
  type:
    type: string
    const: mcp-trigger
  name:
    type: string
  properties:
    type: object
    properties:
      contextPath:
        type: string
      script:
        type: string
      inputSchema:
        type: string
      outputSchema:
        type: string
      idempotency:
        type: object
        properties:
          enabled:
            type: boolean
required: [type]`,
    };

    const node: ChainGraphNode = {
      ...mockNode,
      data: {
        ...mockNode.data,
        elementType: "mcp-trigger",
        typeTitle: "MCP Trigger",
      },
    };
    renderWithPermissions({ chain: ["update"] }, { ...defaultProps, node });

    await waitFor(() =>
      expect(screen.getAllByRole("tab").map((tab) => tab.textContent)).toEqual([
        "Endpoint",
        "Script",
        "Input schema",
        "Output schema",
        "Idempotency",
        "Parameters",
      ]),
    );
  });

  it("shows Save button in footer", async () => {
    renderWithPermissions({ chain: ["update"] });

    await waitFor(() => {
      expect(screen.getByRole("dialog")).toBeInTheDocument();
    });

    const saveButton = screen.getByRole("button", { name: /save/i });
    expect(saveButton).toBeInTheDocument();
  });

  it("should show a warning and keep Save enabled when the element is deprecated", async () => {
    const deprecatedNode: ChainGraphNode = {
      ...mockNode,
      data: { ...mockNode.data, deprecated: true },
    };

    renderWithPermissions(
      { chain: ["update"] },
      { ...defaultProps, node: deprecatedNode },
    );

    const alert = await screen.findByRole("alert");

    expect(alert).toHaveClass("ant-alert-warning");
    expect(within(alert).getByText("Deprecated element")).toBeInTheDocument();
    expect(
      within(alert).getByText(
        "This element is deprecated and may be removed in a future release.",
      ),
    ).toBeInTheDocument();
    expect(screen.getByRole("button", { name: /save/i })).not.toBeDisabled();
  });

  it("should not show a warning when the element is not deprecated", async () => {
    renderWithPermissions({ chain: ["update"] });

    await waitFor(() => {
      expect(screen.getByRole("dialog")).toBeInTheDocument();
    });

    expect(screen.queryByText("Deprecated element")).not.toBeInTheDocument();
  });

  it("should show only the error when the element is deprecated and unsupported", async () => {
    const unsupportedDeprecatedNode: ChainGraphNode = {
      ...mockNode,
      data: { ...mockNode.data, deprecated: true, unsupported: true },
    };

    renderWithPermissions(
      { chain: ["update"] },
      { ...defaultProps, node: unsupportedDeprecatedNode },
    );

    const alert = await screen.findByRole("alert");

    expect(alert).toHaveClass("ant-alert-error");
    expect(within(alert).getByText("Unsupported element")).toBeInTheDocument();
    expect(screen.queryByText("Deprecated element")).not.toBeInTheDocument();
    expect(screen.getByRole("button", { name: /save/i })).toBeDisabled();
  });

  it("ElementNameInlineEdit has no Edit button when permissions empty", async () => {
    renderWithPermissions({});

    await waitFor(() => {
      expect(screen.getByRole("dialog")).toBeInTheDocument();
    });

    expect(
      screen.queryByRole("button", { name: /edit name/i }),
    ).not.toBeInTheDocument();
    expect(screen.getByText("My Script")).toBeInTheDocument();
  });

  it("Save button is disabled when permissions empty", async () => {
    renderWithPermissions({});

    await waitFor(() => {
      expect(screen.getByRole("dialog")).toBeInTheDocument();
    });

    const saveButton = screen.getByRole("button", { name: /save/i });
    expect(saveButton).toBeDisabled();
  });

  it("ElementNameInlineEdit has Edit button when chain update permission present", async () => {
    renderWithPermissions({ chain: ["update"] });

    await waitFor(() => {
      expect(screen.getByRole("dialog")).toBeInTheDocument();
    });

    expect(
      screen.getByRole("button", { name: /edit name/i }),
    ).toBeInTheDocument();
  });

  it("Save button is not disabled when chain update permission present and no validation errors", async () => {
    renderWithPermissions({ chain: ["update"] });

    await waitFor(() => {
      expect(screen.getByRole("dialog")).toBeInTheDocument();
    });

    const saveButton = screen.getByRole("button", { name: /save/i });
    expect(saveButton).not.toBeDisabled();
  });

  it("Help button calls openElementDoc with elementType", async () => {
    renderWithPermissions({ chain: ["update"] });

    await waitFor(() => {
      expect(screen.getByRole("dialog")).toBeInTheDocument();
    });

    const helpBtn = screen.getByRole("button", { name: /help/i });
    fireEvent.click(helpBtn);

    expect(mockOpenElementDoc).toHaveBeenCalledWith("script");
  });

  it("FullscreenButton toggles fullscreen styles on modal", async () => {
    renderWithPermissions({ chain: ["update"] });

    await waitFor(() => {
      expect(screen.getByRole("dialog")).toBeInTheDocument();
    });

    fireEvent.click(screen.getByTestId("fullscreen-btn"));

    await waitFor(() => {
      const modalContent = document.querySelector(".modal-fullscreen");
      expect(modalContent).toBeInTheDocument();
    });
  });

  it("Cancel button calls closeContainingModal and onClose when no changes", async () => {
    renderWithPermissions({ chain: ["update"] });

    await waitFor(() => {
      expect(screen.getByRole("dialog")).toBeInTheDocument();
    });

    fireEvent.click(screen.getByRole("button", { name: /cancel/i }));

    expect(mockCloseContainingModal).toHaveBeenCalled();
    expect(defaultProps.onClose).toHaveBeenCalled();
  });

  it("ignores mount-time form onChange when user made no edits", async () => {
    formMockOnMountChangeMode = "same";
    renderWithPermissions({ chain: ["update"] });

    await waitFor(() => {
      expect(screen.getByRole("dialog")).toBeInTheDocument();
    });

    fireEvent.click(screen.getByRole("button", { name: /cancel/i }));

    expect(mockShowModal).not.toHaveBeenCalled();
    expect(mockCloseContainingModal).toHaveBeenCalled();
    expect(defaultProps.onClose).toHaveBeenCalled();
  });

  it("ignores mount-time dirty form onChange when user made no edits", async () => {
    formMockOnMountChangeMode = "dirty";
    renderWithPermissions({ chain: ["update"] });

    await waitFor(() => {
      expect(screen.getByRole("dialog")).toBeInTheDocument();
    });

    fireEvent.click(screen.getByRole("button", { name: /cancel/i }));

    expect(mockShowModal).not.toHaveBeenCalled();
    expect(mockCloseContainingModal).toHaveBeenCalled();
    expect(defaultProps.onClose).toHaveBeenCalled();
  });

  it("ignores auto-initialized context updates when user made no edits", async () => {
    formContextShouldAutoUpdateOnMount = true;
    renderWithPermissions({ chain: ["update"] });

    await waitFor(() => {
      expect(screen.getByRole("dialog")).toBeInTheDocument();
    });

    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, 30));
    });

    fireEvent.click(screen.getByRole("button", { name: /cancel/i }));

    expect(mockShowModal).not.toHaveBeenCalled();
    expect(mockCloseContainingModal).toHaveBeenCalled();
    expect(defaultProps.onClose).toHaveBeenCalled();
  });

  it("unsaved dialog Yes closes parent modal without saving", async () => {
    renderWithPermissions({ chain: ["update"] });

    await waitFor(() => {
      expect(screen.getByRole("dialog")).toBeInTheDocument();
    });

    fireEvent.click(screen.getByTestId("rjsf-user-change"));
    fireEvent.click(screen.getByRole("button", { name: /cancel/i }));

    const unsavedModal = mockShowModal.mock.calls[0][0].component;
    render(unsavedModal);

    fireEvent.click(screen.getByRole("button", { name: "Yes" }));

    expect(defaultProps.onClose).toHaveBeenCalled();
    expect(mockUpdateElement).not.toHaveBeenCalled();
  });

  it("unsaved dialog close icon keeps editing and does not close parent modal", async () => {
    renderWithPermissions({ chain: ["update"] });

    await waitFor(() => {
      expect(screen.getByRole("dialog")).toBeInTheDocument();
    });

    fireEvent.click(screen.getByTestId("rjsf-user-change"));
    fireEvent.click(screen.getByRole("button", { name: /cancel/i }));

    const unsavedModal = mockShowModal.mock.calls[0][0].component;
    render(unsavedModal);

    const dialogs = screen.getAllByRole("dialog");
    const unsavedDialog = dialogs[dialogs.length - 1];
    fireEvent.click(
      within(unsavedDialog).getByRole("button", { name: "Close" }),
    );

    expect(defaultProps.onClose).not.toHaveBeenCalled();
    expect(mockUpdateElement).not.toHaveBeenCalled();
  });

  it("Save button calls updateElement and onSubmit on success", async () => {
    renderWithPermissions({ chain: ["update"] });

    await waitFor(() => {
      expect(screen.getByRole("dialog")).toBeInTheDocument();
    });

    fireEvent.click(screen.getByRole("button", { name: /save/i }));

    await waitFor(() => {
      expect(mockUpdateElement).toHaveBeenCalledWith(
        "chain-1",
        "el-1",
        expect.objectContaining({
          name: "My Script",
          type: "script",
        }),
      );
    });

    await waitFor(() => {
      expect(defaultProps.onSubmit).toHaveBeenCalled();
      expect(mockCloseContainingModal).toHaveBeenCalled();
    });
  });

  it("should refresh the chain when an element save succeeds", async () => {
    const refresh = jest.fn<() => Promise<void>>().mockResolvedValue(undefined);
    render(
      <ChainContext.Provider
        value={{
          chain: undefined,
          refresh,
          update: jest.fn<() => Promise<void>>().mockResolvedValue(undefined),
        }}
      >
        <UserPermissionsContext.Provider value={{ chain: ["update"] }}>
          <ChainElementModification {...defaultProps} />
        </UserPermissionsContext.Provider>
      </ChainContext.Provider>,
    );

    await waitFor(() => {
      expect(screen.getByRole("dialog")).toBeInTheDocument();
    });

    fireEvent.click(screen.getByRole("button", { name: /save/i }));

    await waitFor(() => {
      expect(mockUpdateElement).toHaveBeenCalled();
    });
    // Saving marks the chain unsaved on the backend; the modal must refresh the
    // chain so the header banner reflects the edit without a page reload.
    await waitFor(() => {
      expect(refresh).toHaveBeenCalled();
    });
  });

  it("should not refresh the chain when the element save fails", async () => {
    mockUpdateElement.mockRejectedValueOnce(new Error("API error"));
    const refresh = jest.fn<() => Promise<void>>().mockResolvedValue(undefined);
    render(
      <ChainContext.Provider
        value={{
          chain: undefined,
          refresh,
          update: jest.fn<() => Promise<void>>().mockResolvedValue(undefined),
        }}
      >
        <UserPermissionsContext.Provider value={{ chain: ["update"] }}>
          <ChainElementModification {...defaultProps} />
        </UserPermissionsContext.Provider>
      </ChainContext.Provider>,
    );

    await waitFor(() => {
      expect(screen.getByRole("dialog")).toBeInTheDocument();
    });

    fireEvent.click(screen.getByRole("button", { name: /save/i }));

    await waitFor(() => {
      expect(mockNotificationService.errorWithDetails).toHaveBeenCalled();
    });
    expect(refresh).not.toHaveBeenCalled();
  });

  it("should preserve the open form and report the original save error", async () => {
    mockUpdateElement.mockRejectedValueOnce(new Error("API error"));
    renderWithPermissions({ chain: ["update"] });

    await waitFor(() => {
      expect(screen.getByRole("dialog")).toBeInTheDocument();
    });

    fireEvent.click(screen.getByRole("button", { name: /save/i }));

    await waitFor(() => {
      expect(mockNotificationService.errorWithDetails).toHaveBeenCalledWith(
        "Save element failed",
        "Failed to save element",
        expect.any(Error),
      );
    });

    expect(mockCloseContainingModal).not.toHaveBeenCalled();
    expect(screen.getByRole("dialog")).toBeInTheDocument();
  });

  it("handleNameSave: inline name edit only updates local state, no API call until Save", async () => {
    renderWithPermissions({ chain: ["update"] });

    await waitFor(() => {
      expect(screen.getByRole("dialog")).toBeInTheDocument();
    });

    fireEvent.click(screen.getByRole("button", { name: /edit name/i }));

    const input = screen.getByTestId("element-name-input");
    fireEvent.change(input, { target: { value: "Updated Script Name" } });
    fireEvent.blur(input);

    await waitFor(() => {
      expect(
        screen.getByDisplayValue("Updated Script Name"),
      ).toBeInTheDocument();
    });

    expect(mockUpdateElement).not.toHaveBeenCalled();
    expect(defaultProps.onSubmit).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole("button", { name: /save/i }));

    await waitFor(() => {
      expect(mockUpdateElement).toHaveBeenCalledWith(
        "chain-1",
        "el-1",
        expect.objectContaining({
          name: "Updated Script Name",
          type: "script",
        }),
      );
    });

    await waitFor(() => {
      expect(defaultProps.onSubmit).toHaveBeenCalled();
    });
  });

  it("handleNameSave: inline edit with unchanged name does not dirty the modal", async () => {
    renderWithPermissions({ chain: ["update"] });

    await waitFor(() => {
      expect(screen.getByRole("dialog")).toBeInTheDocument();
    });

    fireEvent.click(screen.getByRole("button", { name: /edit name/i }));

    const input = screen.getByTestId("element-name-input");
    fireEvent.blur(input);

    await waitFor(() => {
      expect(
        screen.queryByTestId("element-name-input"),
      ).not.toBeInTheDocument();
    });

    fireEvent.click(screen.getByRole("button", { name: /cancel/i }));

    expect(mockShowModal).not.toHaveBeenCalled();
    expect(mockCloseContainingModal).toHaveBeenCalled();
    expect(defaultProps.onClose).toHaveBeenCalled();
  });

  describe("Focus on open", () => {
    let pendingFrames: FrameRequestCallback[];

    beforeEach(() => {
      pendingFrames = [];
      jest
        .spyOn(globalThis, "requestAnimationFrame")
        .mockImplementation((callback) => {
          pendingFrames.push(callback);
          return pendingFrames.length;
        });
    });

    afterEach(() => {
      jest.restoreAllMocks();
    });

    const runPendingFrames = () =>
      act(() => {
        pendingFrames.splice(0).forEach((callback) => callback(0));
      });

    it("moves focus into the form when nothing in it has focus", async () => {
      renderWithPermissions({ chain: ["update"] });
      const dialog = await screen.findByRole("dialog");

      runPendingFrames();

      expect(dialog).toContainElement(document.activeElement as HTMLElement);
      expect(document.activeElement).not.toBe(dialog);
      expect(document.activeElement).toHaveAttribute("tabindex", "-1");
    });

    it("keeps focus on a form field the user focused first", async () => {
      renderWithPermissions({ chain: ["update"] });
      const field = await screen.findByTestId("rjsf-user-change");
      act(() => field.focus());

      runPendingFrames();

      expect(field).toHaveFocus();
    });

    it("keeps the name editor open when the user opened it first", async () => {
      renderWithPermissions({ chain: ["update"] });
      fireEvent.click(await screen.findByRole("button", { name: "Edit name" }));
      const input = screen.getByTestId("element-name-input");

      runPendingFrames();

      expect(input).toHaveFocus();
    });
  });

  describe("Schema errors", () => {
    const nodeWithUnknownType: ChainGraphNode = {
      ...mockNode,
      data: {
        ...mockNode.data,
        elementType: "unknown-type",
        typeTitle: "Unknown",
      },
    };

    it("calls errorWithDetails when schema is not found", async () => {
      schemaModulesOverride = {};
      render(
        <UserPermissionsContext.Provider value={{ chain: ["update"] }}>
          <ChainElementModification
            {...defaultProps}
            node={nodeWithUnknownType}
          />
        </UserPermissionsContext.Provider>,
      );

      await waitFor(() => {
        expect(mockNotificationService.errorWithDetails).toHaveBeenCalledWith(
          "Schema not found",
          expect.stringContaining("unknown-type"),
          undefined,
        );
      });
    });

    it("calls errorWithDetails when schema YAML is invalid", async () => {
      schemaModulesOverride = {
        script: "invalid: {{",
      };
      renderWithPermissions({ chain: ["update"] });

      await waitFor(() => {
        expect(mockNotificationService.errorWithDetails).toHaveBeenCalledWith(
          "Failed to load schema",
          expect.any(String),
          expect.any(Error),
        );
      });
    });
  });

  describe("Centralized OperationInfo loader", () => {
    // A service-call node so integrationOperationId is part of the form.
    const mockServiceCallSchema = `type: object
title: Service Call
properties:
  type:
    type: string
  name:
    type: string
  description:
    type: string
  properties:
    type: object
    properties:
      integrationOperationId:
        type: string
required: [type]`;

    const serviceCallNode: ChainGraphNode = {
      ...mockNode,
      data: {
        ...mockNode.data,
        elementType: "service-call",
        typeTitle: "Service Call",
        properties: {
          integrationOperationId: "op-42",
          integrationOperationProtocolType: "http",
        } as unknown as typeof mockNode.data.properties,
      },
    };

    beforeEach(() => {
      schemaModulesOverride = {
        "service-call": mockServiceCallSchema,
      };
      mockGetOperationInfo.mockResolvedValue({
        id: "op-42",
        specification: {
          parameters: [{ in: "query", name: "q", required: false }],
        },
        requestSchema: { "application/json": { type: "object" } },
        responseSchemas: { "200": { "application/json": { type: "object" } } },
      });
    });

    it("fetches OperationInfo when integrationOperationId is set on mount", async () => {
      render(
        <UserPermissionsContext.Provider value={{ chain: ["update"] }}>
          <ChainElementModification {...defaultProps} node={serviceCallNode} />
        </UserPermissionsContext.Provider>,
      );

      await waitFor(() => {
        expect(mockGetOperationInfo).toHaveBeenCalledWith("op-42");
      });
    });

    it("does not call getOperationInfo when no operationId is set", async () => {
      const noOpNode: ChainGraphNode = {
        ...serviceCallNode,
        data: {
          ...serviceCallNode.data,
          properties: {} as unknown as typeof mockNode.data.properties,
        },
      };
      render(
        <UserPermissionsContext.Provider value={{ chain: ["update"] }}>
          <ChainElementModification {...defaultProps} node={noOpNode} />
        </UserPermissionsContext.Provider>,
      );

      // Wait for form mount + a microtask tick.
      await act(async () => {
        await new Promise((resolve) => setTimeout(resolve, 10));
      });

      expect(mockGetOperationInfo).not.toHaveBeenCalled();
    });

    it("shows notification when OperationInfo fetch fails", async () => {
      mockGetOperationInfo.mockRejectedValueOnce(new Error("boom"));

      render(
        <UserPermissionsContext.Provider value={{ chain: ["update"] }}>
          <ChainElementModification {...defaultProps} node={serviceCallNode} />
        </UserPermissionsContext.Provider>,
      );

      await waitFor(() => {
        expect(mockNotificationService.requestFailed).toHaveBeenCalledWith(
          "Failed to load operation info",
          expect.any(Error),
        );
      });
    });
  });

  describe("Inline validation schema normalization", () => {
    const minimalSchema = (title: string) =>
      `type: object\ntitle: ${title}\nproperties:\n  type:\n    type: string\n  properties:\n    type: object\nrequired: [type]`;

    it("does not mutate object-valued async-api-trigger schemas on Cancel", async () => {
      schemaModulesOverride = {
        "async-api-trigger": minimalSchema("AsyncAPI Trigger"),
      };
      const originalEntry = {
        code: "OrderCreated",
        label: "OrderCreated",
        schema: { type: "object", properties: { orderId: { type: "string" } } },
      };
      const asyncNode: ChainGraphNode = {
        ...mockNode,
        data: {
          ...mockNode.data,
          elementType: "async-api-trigger",
          typeTitle: "AsyncAPI Trigger",
          properties: {
            after: [originalEntry],
          } as unknown as typeof mockNode.data.properties,
        },
      };

      render(
        <UserPermissionsContext.Provider value={{ chain: ["update"] }}>
          <ChainElementModification {...defaultProps} node={asyncNode} />
        </UserPermissionsContext.Provider>,
      );

      await waitFor(() => {
        expect(screen.getByRole("button", { name: "Cancel" })).toBeEnabled();
      });

      fireEvent.click(screen.getByRole("button", { name: "Cancel" }));
      expect(originalEntry.schema).toEqual({
        type: "object",
        properties: { orderId: { type: "string" } },
      });
      expect(mockUpdateElement).not.toHaveBeenCalled();
    });

    it.each([
      {
        elementType: "http-trigger",
        typeTitle: "HTTP Trigger",
        makeProperties: () => ({
          validationSchema: {
            type: "object",
            properties: { nullable: { const: null } },
          },
        }),
        expectedProperties: {
          validationSchema:
            '{\n  "type": "object",\n  "properties": {\n    "nullable": {\n      "const": null\n    }\n  }\n}',
        },
        originalSnapshot: {
          validationSchema: {
            type: "object",
            properties: { nullable: { const: null } },
          },
        },
      },
      {
        elementType: "async-api-trigger",
        typeTitle: "AsyncAPI Trigger",
        makeProperties: () => ({
          after: [
            {
              code: "OrderCreated",
              label: "OrderCreated",
              schema: {
                type: "object",
                properties: { orderId: { type: "string" } },
              },
            },
          ],
        }),
        expectedProperties: {
          after: [
            expect.objectContaining({
              code: "OrderCreated",
              label: "OrderCreated",
              schema:
                '{\n  "type": "object",\n  "properties": {\n    "orderId": {\n      "type": "string"\n    }\n  }\n}',
            }),
          ],
        },
        originalSnapshot: {
          after: [
            {
              code: "OrderCreated",
              label: "OrderCreated",
              schema: {
                type: "object",
                properties: { orderId: { type: "string" } },
              },
            },
          ],
        },
      },
      {
        elementType: "service-call",
        typeTitle: "Service Call",
        makeProperties: () => ({
          integrationOperationProtocolType: "http",
          afterValidation: [
            {
              id: "200-application/json",
              code: "200",
              label: "200-application/json",
              contentType: "application/json",
              type: "responseValidation",
              schema: {
                type: "object",
                properties: { status: { type: "string" } },
              },
            },
          ],
        }),
        expectedProperties: {
          afterValidation: [
            expect.objectContaining({
              id: "200-application/json",
              schema:
                '{\n  "type": "object",\n  "properties": {\n    "status": {\n      "type": "string"\n    }\n  }\n}',
            }),
          ],
        },
        originalSnapshot: {
          integrationOperationProtocolType: "http",
          afterValidation: [
            {
              id: "200-application/json",
              code: "200",
              label: "200-application/json",
              contentType: "application/json",
              type: "responseValidation",
              schema: {
                type: "object",
                properties: { status: { type: "string" } },
              },
            },
          ],
        },
      },
    ])(
      "normalizes object-valued $elementType schemas for Save without mutating node properties",
      async ({
        elementType,
        typeTitle,
        makeProperties,
        expectedProperties,
        originalSnapshot,
      }) => {
        schemaModulesOverride = {
          [elementType]: minimalSchema(typeTitle),
        };
        const originalProperties = makeProperties();
        const node: ChainGraphNode = {
          ...mockNode,
          data: {
            ...mockNode.data,
            elementType,
            typeTitle,
            properties:
              originalProperties as unknown as typeof mockNode.data.properties,
          },
        };

        render(
          <UserPermissionsContext.Provider value={{ chain: ["update"] }}>
            <ChainElementModification {...defaultProps} node={node} />
          </UserPermissionsContext.Provider>,
        );

        await waitFor(() => {
          expect(screen.getByRole("button", { name: "Save" })).toBeEnabled();
        });
        fireEvent.click(screen.getByRole("button", { name: "Save" }));

        await waitFor(() => {
          expect(mockUpdateElement).toHaveBeenCalledWith(
            "chain-1",
            "el-1",
            expect.objectContaining({
              type: elementType,
              properties: expect.objectContaining(expectedProperties),
            }),
          );
        });
        expect(originalProperties).toEqual(originalSnapshot);
      },
    );
  });
});
