/// <reference types="vite/client" />
import React, {
  useContext,
  useEffect,
  useLayoutEffect,
  useState,
  useMemo,
  useCallback,
  useRef,
} from "react";
import { Button, Tabs, Flex, Alert, Typography, ConfigProvider } from "antd";
import type { ThemeConfig } from "antd";
import { useModalContext } from "../../../ModalContextProvider.tsx";
import styles from "./ChainElementModification.module.css";
import {
  Element,
  OperationInfo,
  PatchElementRequest,
  RestApiError,
} from "../../../api/apiTypes.ts";
import { useLibraryElement } from "../../../hooks/useLibraryElement.tsx";
import Form from "@rjsf/antd";
import yaml from "js-yaml";
import { api } from "../../../api/api.ts";
import { useElement } from "../../../hooks/useElement.tsx";
import {
  isHttpProtocol,
  normalizeProtocol,
} from "../../../misc/protocol-utils.ts";
import { useNotificationService } from "../../../hooks/useNotificationService.tsx";
import {
  ObjectFieldTemplateProps,
  RegistryWidgetsType,
  type RJSFValidationError,
  UiSchema,
} from "@rjsf/utils";
import type { JSONSchema7 } from "json-schema";
import validator from "@rjsf/validator-ajv8";
import StringAsMultipleSelectWidget from "./widget/StringAsMultipleSelectWidget.tsx";
import MultipleSelectWidget from "./widget/MultipleSelectWidget.tsx";
import SingleColumnTableWidget from "./widget/SingleColumnTableWidget.tsx";
import { DebouncedTextareaWidget } from "./widget/DebouncedTextareaWidget.tsx";
import OneOfAsSingleInputField from "./field/OneOfAsSingleInputField.tsx";
import PatternPropertiesField from "./field/PatternPropertiesField.tsx";
import {
  INITIAL_UI_SCHEMA,
  conditionalTabs,
  desiredTabOrder,
  getTabForPath,
  getStaleProtocolProperties,
} from "./ChainElementModificationConstants.ts";
import { ChainGraphNode } from "../../graph/nodes/ChainGraphNodeTypes.ts";
import { ChainContext } from "../../../pages/ChainPage.tsx";
import MappingField from "./field/MappingField.tsx";
import CustomArrayField from "./field/CustomArrayField.tsx";
import ScriptField from "./field/ScriptField.tsx";
import JsonField from "./field/JsonField.tsx";
import ServiceField from "./field/select/ServiceField.tsx";
import SpecificationField from "./field/select/SpecificationField.tsx";
import SystemOperationField from "./field/select/SystemOperationField.tsx";
import EnhancedPatternPropertiesField from "./field/EnhancedPatternPropertiesField.tsx";
import BodyMimeTypeField from "./field/BodyMimeTypeField.tsx";
import { useModalsContext } from "../../../Modals.tsx";
import { UnsavedChangesModal } from "../UnsavedChangesModal.tsx";
import CustomOneOfField from "./field/CustomOneOfField.tsx";
import SingleSelectField from "./field/select/SingleSelectField.tsx";
import ContextServiceField from "./field/select/ContextServiceField.tsx";
import { useDocumentation } from "../../../hooks/useDocumentation.ts";
import { OverridableIcon } from "../../../icons/IconProvider.tsx";
import ChainTriggerElementIdField from "./field/ChainTriggerElementIdField.tsx";
import {
  type FormContext,
  buildFormContextFromProperties,
  enrichProperties as enrichPropertiesUtil,
} from "./ChainElementModificationContext.ts";
import {
  validateKafkaGroupId,
  transformValidationErrors,
  hasCriticalErrors,
} from "./formValidationHelpers.ts";
import { normalizeInlineValidationSchemas } from "./validationSchemaUtils.ts";
import BasePathField from "./field/BasePathField.tsx";
import ExternalRouteCheckbox from "./field/ExternalRouteCheckbox.tsx";
import CorrelationIdSwitchField from "./field/CorrelationIdSwitchField.tsx";
import ContextPathWithPrefixField from "./field/ContextPathWithPrefixField.tsx";
import CopyableTextWidget from "./widget/CopyableTextWidget.tsx";
import DescriptionTooltipFieldTemplate from "./DescriptionTooltipFieldTemplate.tsx";
import { getSchemaModules } from "./chainElementSchemaModules.ts";
import {
  ElementNameInlineEdit,
  type ElementNameInlineEditRef,
} from "./ElementNameInlineEdit.tsx";
import { usePermissions } from "../../../permissions/usePermissions.tsx";
import { hasPermissions } from "../../../permissions/funcs.ts";
import { isVsCode } from "../../../api/rest/vscodeExtensionApi.ts";
import { ModalWithFullscreenToggle } from "../ModalWithFullscreenToggle.tsx";
import { useCatalogRefresh } from "../../../hooks/useCatalogRefresh.ts";
import { getDataFromElement } from "../../../misc/chain-graph-utils.ts";
import { confirmAndRun } from "../../../misc/confirm-utils.tsx";
import { traverseElementsDepthFirst } from "../../../misc/tree-utils.ts";
import { JsonAsStringField } from "./field/JsonAsStringField.tsx";
import { MCPServiceField } from "./field/select/MCPServiceField.tsx";
import {
  getElementTypeTitle,
  isUnsupportedCanvasElementType,
} from "../../../misc/chain-graph-utils.ts";

type ElementModificationProps = {
  node: ChainGraphNode;
  chainId: string;
  elementId: string;
  onSubmit?: (changedElement: Element, node: ChainGraphNode) => void;
  onClose?: () => void;
};

type TabField = {
  tab: string;
  path: string[];
  schema: JSONSchema7;
};

type CollectTabFieldsFn = (
  schema: JSONSchema7,
  path: string[],
  acc: TabField[],
  elementType?: string,
) => void;

function collectFromProperties(
  schema: JSONSchema7,
  path: string[],
  acc: TabField[],
  elementType: string | undefined,
  collect: CollectTabFieldsFn,
): void {
  if (!schema.properties || typeof schema.properties !== "object") return;
  for (const [key, subSchema] of Object.entries(schema.properties)) {
    collect(subSchema as JSONSchema7, [...path, key], acc, elementType);
  }
}

function collectFromCombinators(
  schema: JSONSchema7,
  path: string[],
  acc: TabField[],
  elementType: string | undefined,
  collect: CollectTabFieldsFn,
): void {
  const combinators = ["allOf", "anyOf", "oneOf"] as const;
  for (const keyword of combinators) {
    const arr = schema[keyword];
    if (!Array.isArray(arr)) continue;
    for (const subSchema of arr) {
      if (typeof subSchema === "object" && subSchema !== null) {
        collect(subSchema, path, acc, elementType);
      }
    }
  }
}

function collectFromArrayItems(
  schema: JSONSchema7,
  path: string[],
  acc: TabField[],
  elementType: string | undefined,
  collect: CollectTabFieldsFn,
): void {
  if (schema.type !== "array" || !schema.items) return;
  if (Array.isArray(schema.items)) {
    schema.items.forEach((item, i) =>
      collect(item as JSONSchema7, [...path, `${i}`], acc, elementType),
    );
  } else {
    collect(schema.items as JSONSchema7, [...path, "items"], acc, elementType);
  }
}

function collectFromConditional(
  schema: JSONSchema7,
  path: string[],
  acc: TabField[],
  elementType: string | undefined,
  collect: CollectTabFieldsFn,
): void {
  if (!schema.if) return;
  if (schema.then) collect(schema.then as JSONSchema7, path, acc, elementType);
  if (schema.else) collect(schema.else as JSONSchema7, path, acc, elementType);
}

// WA to hide array properties
function CustomObjectFieldTemplate({ properties }: ObjectFieldTemplateProps) {
  return <div>{properties.filter((p) => !p.hidden).map((p) => p.content)}</div>;
}

function extractAutoFillQueryParams(
  info: OperationInfo,
  protocolType: string | undefined,
  currentQueryParams: Record<string, string> | undefined,
): Record<string, string> | undefined {
  const normalized = normalizeProtocol(protocolType ?? "");
  const shouldFill =
    isHttpProtocol(normalized) &&
    (!currentQueryParams || Object.keys(currentQueryParams).length === 0);
  if (!shouldFill) return undefined;

  const parameters = (info.specification as { parameters?: unknown })
    ?.parameters;
  if (!Array.isArray(parameters)) return undefined;

  const extracted: Record<string, string> = {};
  for (const p of parameters as Array<{ in?: string; name?: string }>) {
    if (p.in === "query" && typeof p.name === "string") {
      extracted[p.name] = "";
    }
  }
  return Object.keys(extracted).length > 0 ? extracted : undefined;
}

// Static RJSF registries — defined outside the component so references are stable
// across renders and RJSF doesn't rebuild its internal registry on every re-render.
const WIDGETS: RegistryWidgetsType = {
  stringAsMultipleSelectWidget: StringAsMultipleSelectWidget,
  multipleSelectWidget: MultipleSelectWidget,
  singleColumnTableWidget: SingleColumnTableWidget,
  debouncedTextareaWidget: DebouncedTextareaWidget,
  textarea: DebouncedTextareaWidget,
  copyableTextWidget: CopyableTextWidget,
};

const FIELDS = {
  OneOfField: CustomOneOfField,
  oneOfAsSingleInputField: OneOfAsSingleInputField,
  patternPropertiesField: PatternPropertiesField,
  enhancedPatternPropertiesField: EnhancedPatternPropertiesField,
  mappingField: MappingField,
  customArrayField: CustomArrayField,
  scriptField: ScriptField,
  jsonField: JsonField,
  jsonAsStringField: JsonAsStringField,
  serviceField: ServiceField,
  mcpServiceField: MCPServiceField,
  specificationField: SpecificationField,
  systemOperationField: SystemOperationField,
  bodyMimeTypeField: BodyMimeTypeField,
  singleSelectField: SingleSelectField,
  contextServiceField: ContextServiceField,
  chainTriggerElementIdField: ChainTriggerElementIdField,
  basePathField: BasePathField,
  externalRouteCheckbox: ExternalRouteCheckbox,
  correlationIdSwitchField: CorrelationIdSwitchField,
  contextPathWithPrefixField: ContextPathWithPrefixField,
};

const TEMPLATES = {
  ObjectFieldTemplate: CustomObjectFieldTemplate,
  FieldTemplate: DescriptionTooltipFieldTemplate,
};

// RJSF sets labelCol/wrapperCol to span 24, so Ant Design treats each field as a
// horizontal item and the label box keeps its 32px height for ~20px of text.
const FORM_THEME: ThemeConfig = {
  components: {
    Form: {
      labelHeight: "auto",
      verticalLabelPadding: "0 0 2px",
      itemMarginBottom: 10,
    },
  },
};

const FORM_DEFAULT_STATE_BEHAVIOR = {
  allOf: "populateDefaults" as const,
  arrayMinItems: {
    populate: "never" as const,
  },
};

export const ChainElementModification: React.FC<ElementModificationProps> = ({
  node: initialNode,
  chainId,
  elementId,
  onSubmit,
  onClose,
}) => {
  const [node, setNode] = useState(initialNode);
  const chainContext = useContext(ChainContext);
  const { isLoading: libraryElementIsLoading, libraryElement } =
    useLibraryElement(node.data.elementType);
  const [isLoading, setIsLoading] = useState(false);
  const { closeContainingModal } = useModalContext();
  const { updateElement } = useElement();
  const notificationService = useNotificationService();
  const { openElementDoc } = useDocumentation();
  const [schema, setSchema] = useState<JSONSchema7>({});
  const [formData, setFormData] = useState<Record<string, unknown>>({});
  const [formContext, setFormContext] = useState<FormContext>({});

  const [activeKey, setActiveKey] = useState<string>();
  const { showModal } = useModalsContext();
  const [hasChanges, setHasChanges] = useState<boolean>(false);
  const hasChangesRef = useRef(hasChanges);
  hasChangesRef.current = hasChanges;
  const [catalogNode, setCatalogNode] = useState<ChainGraphNode | null>(null);
  const [deletedInCatalog, setDeletedInCatalog] = useState(false);
  const initialNodeRef = useRef(initialNode);
  useEffect(() => {
    if (initialNodeRef.current === initialNode) return;
    initialNodeRef.current = initialNode;
    if (
      (hasChanges || elementNameRef.current?.isEditing()) &&
      initialNode.id === node.id
    )
      setCatalogNode(initialNode);
    else setNode(initialNode);
  }, [initialNode, node.id, hasChanges]);
  const { refresh: refreshCatalogElement } = useCatalogRefresh(
    `${chainId}:${elementId}`,
    (change) => change.chainIds === null || change.chainIds.includes(chainId),
    async (isCurrent) => {
      try {
        const elements = await api.getElements(chainId);
        if (!isCurrent()) return;
        let element: Element | undefined;
        traverseElementsDepthFirst(elements, (item) => {
          if (item.id === elementId) element = item;
        });
        if (!element) {
          setDeletedInCatalog(true);
          return;
        }
        const data = {
          ...node.data,
          ...getDataFromElement(element, libraryElement),
        };
        const changed =
          JSON.stringify([
            data.label,
            data.description ?? "",
            data.properties,
          ]) !==
          JSON.stringify([
            node.data.label,
            node.data.description ?? "",
            node.data.properties,
          ]);
        setDeletedInCatalog(false);
        if (!changed) {
          setCatalogNode(null);
          return;
        }
        const updated = { ...node, data };
        if (hasChangesRef.current || elementNameRef.current?.isEditing())
          setCatalogNode(updated);
        else {
          setCatalogNode(null);
          setNode(updated);
        }
      } catch (error) {
        if (!isCurrent()) return;
        if (error instanceof RestApiError && error.responseCode === 404) {
          setDeletedInCatalog(true);
          return;
        }
        notificationService.requestFailed(
          "Failed to refresh the element; your form is preserved",
          error,
          () => void refreshCatalogElement().catch(() => undefined),
        );
        throw error;
      }
    },
  );
  const [elementDescription, setElementDescription] = useState<string>("");
  const [missingRequiredParamsMap, setMissingRequiredParamsMap] = useState<
    Record<string, string[]>
  >({});
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  const formRef = useRef<any>(null);
  const elementNameRef = useRef<ElementNameInlineEditRef>(null);
  const modalFocusRootRef = useRef<HTMLDivElement>(null);
  const isInitializingRef = useRef(true);
  const hasUserEditedFormRef = useRef(false);
  const hasUserInteractedRef = useRef(false);

  const permissions = usePermissions();
  const canEditChain = hasPermissions(permissions, { chain: ["update"] });
  const isUnsupported =
    node.data.unsupported ??
    isUnsupportedCanvasElementType(node.data.elementType);
  const isDeprecated = node.data.deprecated === true;
  const shouldShowDeprecatedWarning = isDeprecated && !isUnsupported;

  const reportMissingRequiredParams = useCallback(
    (key: string, params: string[]) => {
      setMissingRequiredParamsMap((prev) => {
        const prevParams = prev[key];
        if (
          prevParams?.length === params.length &&
          prevParams?.every((p, i) => p === params[i])
        ) {
          return prev;
        }
        return { ...prev, [key]: params };
      });
    },
    [],
  );

  const moveFocusIntoModal = useCallback(() => {
    globalThis.requestAnimationFrame(() => {
      const root = modalFocusRootRef.current;
      // A field the user focused before the form settled keeps focus and its open dropdown.
      if (
        !root ||
        root.contains(document.activeElement) ||
        elementNameRef.current?.isEditing()
      ) {
        return;
      }
      root.focus({ preventScroll: true });
    });
  }, []);

  useLayoutEffect(() => {
    if (!libraryElementIsLoading) {
      moveFocusIntoModal();
    }
  }, [libraryElementIsLoading, moveFocusIntoModal]);

  useEffect(() => {
    isInitializingRef.current = true;
    hasUserEditedFormRef.current = false;
    hasUserInteractedRef.current = false;
    const schemaModules = getSchemaModules();
    const raw = schemaModules[node.data.elementType];

    if (!raw) {
      notificationService.errorWithDetails(
        "Schema not found",
        `Schema for elementType "${node.data.elementType}" was not found.`,
        undefined,
      );
      return;
    }

    try {
      const parsed = yaml.load(raw) as JSONSchema7;

      // Extract description before setting schema to avoid mutating state
      if (parsed.description) {
        setElementDescription(parsed.description.trim());
      }
      const { description: _, ...schemaWithoutDescription } = parsed;
      setSchema(schemaWithoutDescription);

      const normalizedProperties = normalizeInlineValidationSchemas(
        node.data.elementType,
        node.data.properties,
      );
      const initialFormData = {
        ...node.data,
        properties: normalizedProperties,
        type: node.data.elementType,
        name: node.data.label,
        id: node.id,
      };
      setFormData(initialFormData);

      const formProperties = initialFormData.properties as Record<
        string,
        unknown
      >;

      const initialContext = buildFormContextFromProperties(
        formProperties,
        node.data.elementType,
        chainId,
        (updatedProperties: Record<string, unknown>) => {
          if (
            updatedProperties.integrationOperationProtocolType !== undefined
          ) {
            updatedProperties.integrationOperationProtocolType =
              normalizeProtocol(
                updatedProperties.integrationOperationProtocolType as string,
              );

            // Clean up properties that belong to other protocols
            const newProtocol =
              updatedProperties.integrationOperationProtocolType as string;
            for (const prop of getStaleProtocolProperties(
              newProtocol,
              updatedProperties,
            )) {
              updatedProperties[prop] = undefined;
            }
          }
          // For http-trigger, method is stored as httpMethodRestrict, not integrationOperationMethod
          if (
            node.data.elementType === "http-trigger" &&
            "integrationOperationMethod" in updatedProperties
          ) {
            updatedProperties.httpMethodRestrict =
              updatedProperties.integrationOperationMethod;
            delete updatedProperties.integrationOperationMethod;
          }
          setFormContext((prevContext) =>
            enrichPropertiesUtil(prevContext, updatedProperties),
          );

          // Directly clean formData.properties for keys not tracked in FormContext
          setFormData((prevFormData) => {
            const props = {
              ...(prevFormData.properties as Record<string, unknown>),
            };
            let changed = false;
            for (const [key, value] of Object.entries(updatedProperties)) {
              if (value === undefined && key in props) {
                delete props[key];
                changed = true;
              }
            }
            return changed
              ? { ...prevFormData, properties: props }
              : prevFormData;
          });

          if (
            !isInitializingRef.current &&
            (hasUserEditedFormRef.current || hasUserInteractedRef.current)
          ) {
            setHasChanges(true);
          }
        },
      );

      // Functional update so that operation schemas already loaded by the
      // centralized loader (see useEffect below) are preserved across
      // re-runs of this mount effect — otherwise a stale node reference
      // change would wipe out schemas and break auto-apply in MappingField.
      setFormContext((prev) => ({
        ...initialContext,
        reportMissingRequiredParams,
        operationSpecification: prev.operationSpecification,
        operationRequestSchema: prev.operationRequestSchema,
        operationResponseSchemas: prev.operationResponseSchemas,
      }));
    } catch (err) {
      console.error("Failed to parse schema:", err);
      notificationService.errorWithDetails(
        "Failed to load schema",
        `Error while parsing schema for "${node.data.elementType}"`,
        err,
      );
    }
  }, [
    node.data,
    node.id,
    notificationService,
    chainId,
    reportMissingRequiredParams,
  ]);

  useEffect(() => {
    if (!schema || Object.keys(schema).length === 0) return;
    if (!formData || Object.keys(formData).length === 0) return;

    const timer = globalThis.setTimeout(() => {
      isInitializingRef.current = false;
    }, 0);

    return () => {
      globalThis.clearTimeout(timer);
    };
  }, [schema, formData]);

  // WA Trigger initial validation after form mounts so required fields are highlighted
  useEffect(() => {
    if (schema && Object.keys(schema).length > 0) {
      setTimeout(() => {
        // eslint-disable-next-line @typescript-eslint/no-unsafe-call, @typescript-eslint/no-unsafe-member-access
        formRef.current?.validateForm?.();
      }, 50);
    }
  }, [schema]);

  const handleClose = useCallback(() => {
    closeContainingModal();
    onClose?.();
  }, [closeContainingModal, onClose]);

  const markUserInteracted = useCallback(() => {
    hasUserInteractedRef.current = true;
  }, []);

  /** RJSF logs `console.error('Form validation failed', …)` when `onError` is omitted. */
  const handleRjsfFormErrors = useCallback((_errors: RJSFValidationError[]) => {
    // Programmatic validateForm() after mount; errors are shown in the form UI.
  }, []);

  const handleFormChange = useCallback(
    (e: { formData?: Record<string, unknown> }) => {
      const nextFormData = e.formData;
      if (!nextFormData) return;
      setFormData(nextFormData);
      if (
        !isInitializingRef.current &&
        (hasUserEditedFormRef.current || hasUserInteractedRef.current)
      ) {
        hasUserEditedFormRef.current = true;
        setHasChanges(true);
      }
    },
    [],
  );

  /**
   * Centralized OperationInfo loader.
   *
   * Rationale: `SystemOperationField` is only mounted on the "Endpoint" tab
   * (in non-Endpoint tabs `ui:field: "hidden"` is applied by `uiSchemaForTab`),
   * so we can't rely on it to fetch schemas — otherwise custom fields on
   * "Prepare Request" / "Handle Response" would see empty request/response
   * schemas when the user opens those tabs first. This effect lives in the
   * parent, which is always mounted, and publishes schemas through `setFormContext`
   * on every real change of `integrationOperationId`.
   *
   * Query parameters are auto-filled (HTTP only) only when the form doesn't
   * have them yet — we don't want to overwrite values the user previously saved.
   */
  const loadedOperationIdRef = useRef<string | null>(null);
  // Snapshotted via refs (not deps) so protocol / query-param updates don't
  // re-trigger the loader — that would create a feedback loop via the
  // auto-fill for integrationOperationQueryParameters below.
  const protocolTypeRef = useRef<string | undefined>(undefined);
  const queryParamsRef = useRef<Record<string, string> | undefined>(undefined);
  protocolTypeRef.current = formContext.integrationOperationProtocolType;
  queryParamsRef.current = formContext.integrationOperationQueryParameters;

  useEffect(() => {
    const operationId = formContext.integrationOperationId;
    if (!operationId) {
      // Operation cleared — drop stale schemas so MappingField doesn't
      // auto-apply them to a freshly-selected different operation later.
      if (loadedOperationIdRef.current !== null) {
        loadedOperationIdRef.current = null;
        setFormContext((prev) => ({
          ...prev,
          operationSpecification: {},
          operationRequestSchema: {},
          operationResponseSchemas: {},
        }));
      }
      return;
    }
    if (loadedOperationIdRef.current === operationId) return;

    const controller = new AbortController();
    loadedOperationIdRef.current = operationId;

    void (async () => {
      try {
        const info = await api.getOperationInfo(operationId);
        if (controller.signal.aborted) return;

        const queryParamsUpdate = extractAutoFillQueryParams(
          info,
          protocolTypeRef.current,
          queryParamsRef.current,
        );

        setFormContext((prev) => ({
          ...prev,
          operationSpecification: info.specification ?? {},
          operationRequestSchema: info.requestSchema ?? {},
          operationResponseSchemas: info.responseSchemas ?? {},
          ...(queryParamsUpdate
            ? { integrationOperationQueryParameters: queryParamsUpdate }
            : {}),
        }));
      } catch (error) {
        if (controller.signal.aborted) return;
        notificationService.requestFailed(
          "Failed to load operation info",
          error,
        );
        setFormContext((prev) => ({
          ...prev,
          operationSpecification: {},
          operationRequestSchema: {},
          operationResponseSchemas: {},
        }));
      }
    })();

    return () => controller.abort();
  }, [formContext.integrationOperationId, notificationService]);

  // Sync formContext → formData.properties whenever context changes.
  // `enrichPropertiesUtil` also filters out metadata-only keys (see
  // METADATA_ONLY_CONTEXT_KEYS in Context.ts); we additionally null them here
  // so that the serialized-comparison below doesn't see stale references.
  useEffect(() => {
    setFormData((prevFormData) => {
      const contextProperties = {
        ...formContext,
        integrationOperationProtocolType: normalizeProtocol(
          formContext?.integrationOperationProtocolType as string,
        ),
        updateContext: undefined,
        elementType: undefined,
        chainId: undefined,
        reportMissingRequiredParams: undefined,
        operationSpecification: undefined,
        operationRequestSchema: undefined,
        operationResponseSchemas: undefined,
      };
      const enrichedProps = enrichPropertiesUtil(
        prevFormData.properties as Record<string, unknown>,
        contextProperties,
      );

      if (
        JSON.stringify(enrichedProps) ===
        JSON.stringify(prevFormData.properties)
      ) {
        return prevFormData;
      }

      return {
        ...prevFormData,
        properties: enrichedProps,
      };
    });
  }, [formContext]);

  // Memoized error transformer — only re-created when the protocol type changes,
  // not on every formContext update, to avoid triggering unnecessary AJV validation.
  const transformErrors = useMemo(
    () =>
      transformValidationErrors({
        integrationOperationProtocolType:
          formContext.integrationOperationProtocolType,
      }),
    [formContext.integrationOperationProtocolType],
  );

  const validationErrors = useMemo(() => {
    if (!schema || !formData || Object.keys(schema).length === 0) return [];
    const result = validator.validateFormData(formData, schema);
    return transformErrors(result.errors);
  }, [formData, schema, transformErrors]);

  const kafkaError = useMemo(
    () =>
      validateKafkaGroupId(
        formData?.properties as Record<string, unknown> | undefined,
        node.data.elementType,
      ),
    [formData?.properties, node.data.elementType],
  );

  const hasMissingRequiredParams = Object.values(missingRequiredParamsMap).some(
    (params) => params.length > 0,
  );

  const isSaveDisabled =
    isUnsupported ||
    hasCriticalErrors(validationErrors) ||
    !!kafkaError ||
    hasMissingRequiredParams;

  const formDataRef = useRef(formData);
  formDataRef.current = formData;

  const handleNameSave = useCallback((newName: string) => {
    if ((formDataRef.current.name as string) === newName) return;
    setFormData((prev) => ({ ...prev, name: newName }));
    setHasChanges(true);
  }, []);

  const handleOk = useCallback(async () => {
    if (isUnsupported || deletedInCatalog) {
      return;
    }

    const pendingName = elementNameRef.current?.syncIfEditing?.();
    const nameToUse =
      (pendingName?.trim()?.length ?? 0) > 0
        ? (pendingName as string).trim()
        : (formData.name as string);

    setIsLoading(true);
    try {
      const request: PatchElementRequest = {
        name: nameToUse,
        description: formData.description as string,
        type: node.data.elementType,
        parentElementId: node.parentId,
        properties: formData.properties as Record<string, unknown>,
      };
      const changedElement: Element | undefined = await updateElement(
        chainId,
        elementId,
        request,
      );
      if (changedElement) {
        // API response doesn't include properties, so preserve them from formData
        const elementWithProperties = {
          ...changedElement,
          properties: formData.properties,
        } as Element;
        onSubmit?.(elementWithProperties, node);
        // Saving marks the chain unsaved on the backend; refresh so the header banner reflects it.
        chainContext?.refresh?.()?.catch(() => {
          /* best-effort; refreshChain reports its own errors */
        });
        handleClose();
      }
    } catch (error) {
      notificationService.errorWithDetails(
        "Save element failed",
        "Failed to save element",
        error,
      );
    } finally {
      setIsLoading(false);
    }
  }, [
    formData,
    chainId,
    elementId,
    node,
    onSubmit,
    notificationService,
    updateElement,
    handleClose,
    isUnsupported,
    deletedInCatalog,
    chainContext,
  ]);

  const handleCheckUnsavedAndClose = useCallback(() => {
    if (hasChanges) {
      showModal({
        component: (
          <UnsavedChangesModal
            onYes={() => {
              void handleOk();
            }}
            onNo={() => {
              handleClose();
              setHasChanges(false);
            }}
          />
        ),
      });
    } else {
      handleClose();
    }
  }, [showModal, handleClose, handleOk, hasChanges]);

  const collectTabFields = useCallback(function collect(
    schema: JSONSchema7,
    path: string[] = [],
    acc: TabField[] = [],
    elementType?: string,
  ): TabField[] {
    const currentPath = path.join(".");
    collectFromProperties(schema, path, acc, elementType, collect);
    collectFromCombinators(schema, path, acc, elementType, collect);
    collectFromArrayItems(schema, path, acc, elementType, collect);
    collectFromConditional(schema, path, acc, elementType, collect);
    if (path.length > 0) {
      const tab = getTabForPath(currentPath, elementType) || "Parameters";
      acc.push({ tab, path, schema });
    }
    return acc;
  }, []);

  const tabFields = useMemo(() => {
    if (!schema) return [];
    return collectTabFields(schema, [], [], node.data.elementType);
  }, [schema, collectTabFields, node.data.elementType]);

  const uniqueTabs = useMemo(() => {
    const rawTabs = new Set(tabFields.map((f) => f.tab));
    // Pass only the protocol type that conditionalTabs.isVisible actually reads,
    // so tabs don't recalculate on unrelated formContext property changes.
    const ctx: Record<string, unknown> = {
      integrationOperationProtocolType:
        formContext.integrationOperationProtocolType,
    };
    return desiredTabOrder.filter(rawTabs.has.bind(rawTabs)).filter((tab) => {
      const condition = conditionalTabs.find((ct) => ct.tab === tab);
      return !condition || condition.isVisible(ctx);
    });
  }, [tabFields, formContext.integrationOperationProtocolType]);

  useEffect(() => {
    if (
      uniqueTabs.length > 0 &&
      (!activeKey || !uniqueTabs.includes(activeKey))
    ) {
      setActiveKey(uniqueTabs[0]);
    }
  }, [uniqueTabs, activeKey]);

  const applyHiddenUiSchema = useCallback(
    (target: UiSchema, hidden: UiSchema) => {
      for (const key in hidden) {
        if (
          hidden[key] &&
          typeof hidden[key] === "object" &&
          !Array.isArray(hidden[key])
        ) {
          if (!target[key]) target[key] = {};
          applyHiddenUiSchema(target[key] as UiSchema, hidden[key] as UiSchema);
        } else {
          target[key] = hidden[key] as UiSchema;
        }
      }
    },
    [],
  );

  const buildUiSchemaForTab = useCallback(
    (
      tabFields: TabField[],
      tab: string,
      initialUiSchema: UiSchema,
    ): UiSchema => {
      // Helper to set value at path in UI Schema
      function setPath(obj: UiSchema, path: string[], value: object) {
        let curr = obj;
        for (let i = 0; i < path.length - 1; i++) {
          curr[path[i]] = (curr[path[i]] as UiSchema) || {};
          curr = (curr[path[i]] as UiSchema) || {};
        }
        curr[path.at(-1) ?? ""] = value;
      }

      const visiblePathsSet = new Set(
        tabFields.filter((f) => f.tab === tab).map((f) => f.path.join(".")),
      );

      const allPaths = tabFields.map((f) => f.path);

      const finalUiSchema: UiSchema = structuredClone(initialUiSchema || {});

      for (const path of allPaths) {
        const pathKey = path.join(".");
        // Don't hide the "properties" object itself, only its children
        if (pathKey === "properties") continue;

        if (!visiblePathsSet.has(pathKey)) {
          setPath(finalUiSchema, path, { "ui:widget": "hidden" });
        }
      }

      return finalUiSchema;
    },
    [],
  );

  const uiSchemaForTab = useCallback(
    (initialUiSchema: UiSchema, activeKey?: string) => {
      const ui = structuredClone(initialUiSchema || {});

      if (!ui.properties || typeof ui.properties !== "object") {
        ui.properties = {};
      }

      const props = ui.properties as Record<string, unknown>;

      if (node.data.elementType === "checkpoint") {
        props["httpMethodRestrict"] = { "ui:widget": "hidden" };
        props["contextPath"] = { "ui:widget": "copyableTextWidget" };
      }

      if (node.data.elementType === "http-trigger") {
        props["contextPath"] = { "ui:field": "contextPathWithPrefixField" };
        props["integrationOperationPath"] = { "ui:field": "basePathField" };
        props["externalRoute"] = { "ui:field": "externalRouteCheckbox" };
      }

      if (activeKey && activeKey !== "Endpoint") {
        props["ui:fieldReplacesAnyOrOneOf"] = true;
        props["ui:field"] = "hidden";
      } else if (
        activeKey === "Endpoint" &&
        node.data.elementType === "service-call"
      ) {
        props["ui:fieldReplacesAnyOrOneOf"] = true;
        // eslint-disable-next-line react/prop-types
        delete props["ui:field"];
      } else {
        // eslint-disable-next-line react/prop-types
        delete props["ui:fieldReplacesAnyOrOneOf"];
        // eslint-disable-next-line react/prop-types
        delete props["ui:field"];
      }

      ui.properties = props;

      return ui;
    },
    [node.data.elementType],
  );

  const uiSchema = useMemo(() => {
    if (!schema) return undefined;

    const baseUi: UiSchema = uiSchemaForTab(INITIAL_UI_SCHEMA, activeKey);
    return buildUiSchemaForTab(tabFields, activeKey ?? "", baseUi);
  }, [tabFields, activeKey, schema, uiSchemaForTab, buildUiSchemaForTab]);

  const handleTabChange = (newTab: string) => {
    setActiveKey(newTab);
  };

  return (
    <ModalWithFullscreenToggle
      open
      afterOpenChange={(open) => {
        if (open) {
          moveFocusIntoModal();
        }
      }}
      title={
        <Flex
          align="center"
          gap={0}
          wrap={false}
          justify="space-between"
          style={{ width: "100%" }}
        >
          <div className={styles["modal-title"]}>
            <ElementNameInlineEdit
              ref={elementNameRef}
              value={(formData.name as string) ?? node.data.label ?? ""}
              typeLabel={getElementTypeTitle(
                node.data.elementType,
                libraryElement,
              )}
              onSave={handleNameSave}
              disabled={
                !canEditChain ||
                libraryElementIsLoading ||
                isUnsupported ||
                deletedInCatalog
              }
            />
          </div>
          <Flex
            align="center"
            gap={4}
            wrap={false}
            style={{ flexShrink: 0, marginLeft: "auto" }}
          >
            {!isVsCode && (
              <Button
                icon={<OverridableIcon name="questionCircle" />}
                onClick={() => openElementDoc(node.data.elementType)}
                style={{ marginRight: 4 }}
                type="text"
                title="Help"
                size="small"
              />
            )}
          </Flex>
        </Flex>
      }
      onCancel={handleCheckUnsavedAndClose}
      closable={false}
      maskClosable={false}
      loading={libraryElementIsLoading}
      footer={
        <Flex
          justify="space-between"
          align="center"
          gap={24}
          style={{ width: "100%" }}
        >
          <Typography.Text
            ellipsis={{ tooltip: elementDescription }}
            style={{ flex: 1, minWidth: 0, textAlign: "start" }}
          >
            {elementDescription}
          </Typography.Text>
          <Flex gap={8} style={{ flexShrink: 0 }}>
            <Button
              key="submit"
              type="primary"
              form="elementModificationForm"
              htmlType={"submit"}
              loading={isLoading}
              disabled={isSaveDisabled || !canEditChain || deletedInCatalog}
              onClick={() => void handleOk()}
            >
              Save
            </Button>
            <Button key="cancel" onClick={handleCheckUnsavedAndClose}>
              Cancel
            </Button>
          </Flex>
        </Flex>
      }
    >
      <div
        ref={modalFocusRootRef}
        tabIndex={-1}
        className={styles["modalFocusRoot"]}
      >
        {deletedInCatalog && (
          <Alert
            type="warning"
            showIcon
            title="This element was deleted from the catalog. Your form input is preserved."
          />
        )}
        {catalogNode && !deletedInCatalog && (
          <Alert
            type="warning"
            showIcon
            title="This element changed in the catalog. Your draft is preserved."
            action={
              <Button
                onClick={() =>
                  confirmAndRun({
                    title: "Discard unsaved changes and reload this element?",
                    okText: "Reload element",
                    onOk: () => {
                      setNode(catalogNode);
                      setCatalogNode(null);
                      setHasChanges(false);
                    },
                  })
                }
              >
                Reload element
              </Button>
            }
          />
        )}
        {isUnsupported && (
          <Alert
            type="error"
            showIcon
            title="Unsupported element"
            description={`Element type is not supported. Changes cannot be saved.`}
            style={{ marginBottom: 12 }}
          />
        )}
        {shouldShowDeprecatedWarning && (
          <Alert
            type="warning"
            showIcon
            title="Deprecated element"
            description="This element is deprecated and may be removed in a future release."
            style={{ marginBottom: 12 }}
          />
        )}
        {schema && activeKey && (
          <>
            <Tabs
              activeKey={activeKey}
              onChange={handleTabChange}
              items={uniqueTabs.map((tab) => ({ key: tab, label: tab }))}
            />
            <div
              className={styles["form-wrapper"]}
              onClickCapture={markUserInteracted}
              onKeyDownCapture={markUserInteracted}
              onMouseDownCapture={markUserInteracted}
            >
              <ConfigProvider theme={FORM_THEME}>
                <Form
                  ref={formRef}
                  className={styles["parameters-form"]}
                  schema={schema}
                  formData={formData}
                  disabled={isUnsupported}
                  validator={validator}
                  uiSchema={uiSchema}
                  transformErrors={transformErrors}
                  onError={handleRjsfFormErrors}
                  liveValidate={"onChange"}
                  showErrorList={false}
                  experimental_defaultFormStateBehavior={
                    FORM_DEFAULT_STATE_BEHAVIOR
                  }
                  formContext={formContext}
                  templates={TEMPLATES}
                  fields={FIELDS}
                  widgets={WIDGETS}
                  onChange={handleFormChange}
                />
              </ConfigProvider>
            </div>
          </>
        )}
      </div>
    </ModalWithFullscreenToggle>
  );
};
