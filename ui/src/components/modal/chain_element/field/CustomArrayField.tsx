import { type FC, useEffect, useMemo, useRef, useState } from "react";
import { AutoComplete, Button, Checkbox, Select, List } from "antd";
import type { FieldProps, RJSFSchema } from "@rjsf/utils";
import type { MappingDescription } from "../../../../mapper/model/model.ts";
import { MappingUtil } from "../../../../mapper/util/mapping.ts";
import { Mapping } from "../../../mapper/Mapping.tsx";
import {
  isGraphqlProtocol,
  isHttpProtocol,
} from "../../../../misc/protocol-utils.ts";
import { Script } from "../../../Script.tsx";
import type { FormContext } from "../ChainElementModificationContext.ts";
import { formatValidationSchemaForDisplay } from "../validationSchemaUtils.ts";
import styles from "./CustomArrayField.module.css";
import { OverridableIcon } from "../../../../icons/IconProvider.tsx";
import { useVSCodeTheme } from "../../../../hooks/useVSCodeTheme.ts";
import {
  applySchemaToMapping,
  hasExistingBodyForDirection,
  pickPrimaryResponseSchema,
  tryBuildDataTypeFromSchema,
} from "../../../../mapper/util/auto-schema.ts";

type BaseItem = {
  code: string;
  label: string;
};

// Async Api Trigger "after" element
export type RequestValidation = BaseItem & {
  schema: string;
};

// Service Call "afterValidation" element (Validations tab for http)
export type ResponseValidation = BaseItem & {
  contentType: string;
  id: string;
  schema: string;
  type: string;
};

// Service Call "after" element (Handle Response tab)
export type ResponseHandler = BaseItem & {
  id: string;
  wildcard?: boolean;
  type: string;
  script?: string;
  mappingDescription?: MappingDescription;
  throwException?: boolean;
};

type ArrayItem = RequestValidation | ResponseValidation | ResponseHandler;

type ValidationItem = RequestValidation | ResponseValidation;

const hasSchema = (item: ArrayItem): item is ValidationItem => "schema" in item;

const actionOptions = [
  { value: "none", label: "None" },
  { value: "script", label: "Scripting" },
  { value: "mapper-2", label: "Mapper" },
];

const changeActionType = (
  handler: ResponseHandler,
  type: string,
): ResponseHandler => {
  const base = {
    code: handler.code,
    id: handler.id,
    label: handler.label,
    wildcard: handler.wildcard,
    type,
  };
  switch (type) {
    case "script":
      return { ...base, script: handler.script };
    case "mapper-2":
      return {
        ...base,
        mappingDescription: handler.mappingDescription,
        throwException: handler.throwException,
      };
    default:
      return base;
  }
};

const WILDCARD_1XX_CODE = "100..199";
const WILDCARD_2XX_CODE = "200..299";
const WILDCARD_3XX_CODE = "300..399";
const WILDCARD_4XX_CODE = "400..499";
const WILDCARD_5XX_CODE = "500..599";
const DEFAULT_CODE = "default";

const WILDCARD_CODES = new Set<string>([
  WILDCARD_1XX_CODE,
  WILDCARD_2XX_CODE,
  WILDCARD_3XX_CODE,
  WILDCARD_4XX_CODE,
  WILDCARD_5XX_CODE,
]);

const CAMEL_LABEL_TO_CODE: Record<string, string> = {
  ["1xx"]: WILDCARD_1XX_CODE,
  ["2xx"]: WILDCARD_2XX_CODE,
  ["3xx"]: WILDCARD_3XX_CODE,
  ["4xx"]: WILDCARD_4XX_CODE,
  ["5xx"]: WILDCARD_5XX_CODE,
  ["Default"]: DEFAULT_CODE,
};

const defaultCodeOptions = Object.keys(CAMEL_LABEL_TO_CODE).map((label) => ({
  value: label,
}));

const CustomArrayField: FC<
  FieldProps<ArrayItem[], RJSFSchema, FormContext>
> = ({
  name,
  formData = [],
  onChange,
  disabled,
  readonly,
  registry,
  fieldPathId,
}) => {
  const [selectedIndex, setSelectedIndex] = useState<number | null>(
    formData.length > 0 ? 0 : null,
  );

  const formContext = registry.formContext;
  const elementType = formContext?.elementType;

  const readOnlyMode = useMemo(
    () => elementType === "async-api-trigger" || name === "afterValidation",
    [name, elementType],
  );

  const protocol = formContext?.integrationOperationProtocolType as string;
  const allowsCustomCode =
    !readOnlyMode && (isHttpProtocol(protocol) || isGraphqlProtocol(protocol));
  const [availableCodes, setAvailableCodes] = useState<{ value: string }[]>(
    allowsCustomCode ? defaultCodeOptions : [],
  );

  const [selectedCode, setSelectedCode] = useState<string | undefined>();
  const [validationSchemas, setValidationSchemas] = useState<
    Record<string, ValidationItem>
  >({});

  const { isDark, colors, palette } = useVSCodeTheme();

  const themeColors = useMemo(
    () => ({
      activeBackground:
        colors?.["list.activeSelectionBackground"] ??
        colors?.["list.hoverBackground"] ??
        palette?.listHover ??
        (isDark ? "#264f78" : "#f0f6ff"),
      activeBorder:
        colors?.["focusBorder"] ??
        palette?.buttonBg ??
        (isDark ? "#007acc" : "#0b66ff"),
    }),
    [isDark, colors, palette],
  );

  const operationId = formContext?.integrationOperationId;
  const responseSchemas = useMemo(
    () => formContext?.operationResponseSchemas ?? {},
    [formContext?.operationResponseSchemas],
  );

  useEffect(() => {
    if (!operationId) return;

    if (readOnlyMode) {
      const schemas: Record<string, ValidationItem> = {};

      for (const [code, schema] of Object.entries(responseSchemas)) {
        if (elementType === "async-api-trigger") {
          schemas[code] = {
            code,
            label: code,
            schema: JSON.stringify(schema, null, 2),
          };
        } else {
          // Legacy UI: successful responses and JSON content only.
          if (!code.startsWith("2") || schema == null) continue;
          for (const [contentType, validationSchema] of Object.entries(
            schema as Record<string, object>,
          )) {
            if (!contentType.includes("json") && contentType !== "*/*") {
              continue;
            }
            const id = `${code}-${contentType}`;
            schemas[id] = {
              id,
              code,
              type: "responseValidation",
              label: id,
              schema: JSON.stringify(validationSchema, null, 2),
              contentType,
            };
          }
        }
      }

      setValidationSchemas(schemas);

      const usedLabels = new Set(formData.map((f) => f.label));
      setAvailableCodes(
        Object.keys(schemas)
          .filter((id) => !usedLabels.has(id))
          .map((id) => ({ value: id })),
      );
    } else {
      const responseCodes = Object.keys(responseSchemas).map((c) => ({
        value: c,
      }));
      const usedCodes = new Set(formData.map((item) => item.code));
      const seen = new Set<string>();
      const freshCodes = [...availableCodes, ...responseCodes].filter(
        (entry) => {
          if (seen.has(entry.value) || usedCodes.has(entry.value)) return false;
          seen.add(entry.value);
          return true;
        },
      );

      setAvailableCodes(freshCodes);
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [operationId, readOnlyMode, responseSchemas]);

  const code = (allowsCustomCode ? selectedCode?.trim() : selectedCode) ?? "";
  const responseCodeValue = CAMEL_LABEL_TO_CODE[code] ?? code;
  const isCodePickerDisabled =
    disabled || readonly || (!allowsCustomCode && availableCodes.length === 0);
  const canAdd =
    !isCodePickerDisabled &&
    code !== "" &&
    (availableCodes.some((option) => option.value === code) ||
      (allowsCustomCode && /^[1-5]\d{2}$/.test(code))) &&
    !formData.some(
      (item) =>
        item.label === code ||
        (!readOnlyMode && item.code === responseCodeValue),
    );

  const handleAdd = () => {
    if (!canAdd) return;
    let newItem: ArrayItem;
    if (readOnlyMode) {
      const source = validationSchemas[code];
      if (elementType === "async-api-trigger") {
        newItem = {
          code: source.code,
          label: code,
          schema: source.schema,
        };
      } else {
        const vs = source as ResponseValidation;
        newItem = {
          code: vs.code,
          id: code,
          label: code,
          type: "responseValidation",
          contentType: vs.contentType,
          schema: vs.schema,
        };
      }
    } else {
      newItem = {
        code: responseCodeValue,
        id: responseCodeValue,
        label: code,
        type: "none",
        wildcard: WILDCARD_CODES.has(responseCodeValue),
      };
    }

    const newArray = [...formData, newItem];
    onChange(newArray, fieldPathId.path);
    setSelectedIndex(newArray.length - 1);
    setSelectedCode(undefined);
    setAvailableCodes(availableCodes.filter((c) => c.value !== code));
  };

  const handleDelete = (index: number) => {
    const item = formData[index];
    const returnValue = readOnlyMode ? item.label : item.code;
    setAvailableCodes([...availableCodes, { value: returnValue }]);

    // Let auto-fill run again if the same code is re-added later.
    if (!readOnlyMode) {
      const handler = item as ResponseHandler;
      autoFilledHandlerIdsRef.current.delete(`${handler.id}::${handler.code}`);
    }

    const newArray = [...formData];
    newArray.splice(index, 1);
    onChange(newArray, fieldPathId.path);

    if (selectedIndex === index) {
      setSelectedIndex(newArray.length > 0 ? 0 : null);
    } else if ((selectedIndex ?? 0) > index) {
      setSelectedIndex((prev) => (prev ?? 1) - 1);
    }
  };

  const selectedItem = selectedIndex != null ? formData[selectedIndex] : null;
  const handlerItem =
    selectedItem && !readOnlyMode ? (selectedItem as ResponseHandler) : null;

  // Tracks handlers we've auto-filled for (keyed by id+code) so we don't
  // re-fill after the user edits the body — also reset when operation
  // changes to bound memory and pick up new response schemas.
  const autoFilledHandlerIdsRef = useRef<Set<string>>(new Set());
  useEffect(() => {
    autoFilledHandlerIdsRef.current.clear();
  }, [operationId]);

  useEffect(() => {
    if (!handlerItem) return;
    if (handlerItem.type !== "mapper-2") return;
    if (!handlerItem.id) return;

    const handlerKey = `${handlerItem.id}::${handlerItem.code}`;
    if (autoFilledHandlerIdsRef.current.has(handlerKey)) return;

    const currentMapping = handlerItem.mappingDescription;
    if (hasExistingBodyForDirection(currentMapping, "response")) {
      // Body already filled; user refreshes via LoadSchemaDialog.
      autoFilledHandlerIdsRef.current.add(handlerKey);
      return;
    }

    const schema = pickPrimaryResponseSchema(responseSchemas, handlerItem.code);
    const dataType = tryBuildDataTypeFromSchema(schema);
    if (!dataType) {
      // No usable schema (e.g. gRPC/GraphQL not parseable) — skip silently.
      autoFilledHandlerIdsRef.current.add(handlerKey);
      return;
    }

    const baseMapping = currentMapping ?? MappingUtil.emptyMapping();
    const next = applySchemaToMapping(baseMapping, "response", dataType);
    autoFilledHandlerIdsRef.current.add(handlerKey);
    onChange(
      formData.map((item, i) =>
        i === selectedIndex ? { ...item, mappingDescription: next } : item,
      ),
      fieldPathId.path,
    );
  }, [
    handlerItem,
    responseSchemas,
    formData,
    selectedIndex,
    onChange,
    fieldPathId.path,
  ]);

  return (
    <div className={styles.container}>
      <div className={styles.leftColumn}>
        <div className={styles.leftToolbar}>
          {allowsCustomCode ? (
            <AutoComplete<string>
              aria-label="Response code"
              value={selectedCode ?? ""}
              onChange={setSelectedCode}
              onKeyDown={(event) => {
                if (
                  event.key === "Enter" &&
                  !event.defaultPrevented &&
                  !event.nativeEvent.isComposing
                ) {
                  event.preventDefault();
                  handleAdd();
                }
              }}
              disabled={isCodePickerDisabled}
              placeholder="Select or enter code"
              options={availableCodes}
              showSearch={{ filterOption: true }}
              suffixIcon={<OverridableIcon name="down" />}
              style={{ flex: 1 }}
            />
          ) : (
            <Select
              value={selectedCode}
              onChange={setSelectedCode}
              disabled={isCodePickerDisabled}
              placeholder="Select code"
              options={availableCodes}
            />
          )}
          <Button
            type="primary"
            icon={<OverridableIcon name="plus" />}
            onClick={handleAdd}
            disabled={!canAdd}
          >
            Add
          </Button>
        </div>

        <List
          dataSource={formData}
          renderItem={(item, idx) => {
            const active = selectedIndex === idx;
            return (
              <List.Item
                onClick={() => setSelectedIndex(idx)}
                style={{
                  cursor: "pointer",
                  padding: "6px 8px",
                  borderLeft: active
                    ? `3px solid ${themeColors.activeBorder}`
                    : "3px solid transparent",
                  marginBottom: 6,
                  display: "flex",
                  justifyContent: "space-between",
                  background: active ? themeColors.activeBackground : undefined,
                }}
              >
                <span>{item.label}</span>
                <Button
                  size="small"
                  type="text"
                  danger
                  icon={<OverridableIcon name="delete" />}
                  onClick={(e) => {
                    e.stopPropagation();
                    handleDelete(idx);
                  }}
                  disabled={disabled || readonly}
                />
              </List.Item>
            );
          }}
        />
      </div>

      <div className={styles.rightColumn}>
        {handlerItem && (
          <>
            <div className={styles.sectionTitle}>Action</div>
            <Select
              style={{ marginBottom: 8 }}
              value={handlerItem.type}
              onChange={(value) => {
                // Clear auto-fill guard so re-selecting Mapper re-populates body.
                if (handlerItem.id) {
                  autoFilledHandlerIdsRef.current.delete(
                    `${handlerItem.id}::${handlerItem.code}`,
                  );
                }
                onChange(
                  formData.map((item, i) =>
                    i === selectedIndex
                      ? changeActionType(item as ResponseHandler, value)
                      : item,
                  ),
                  fieldPathId.path,
                );
              }}
              options={actionOptions}
            />
            {handlerItem.type === "script" && (
              <div>
                <Script
                  value={handlerItem.script ?? ""}
                  onChange={(value) => {
                    onChange(
                      formData.map((item, i) =>
                        i === selectedIndex ? { ...item, script: value } : item,
                      ),
                      fieldPathId.path,
                    );
                  }}
                />
              </div>
            )}
            {handlerItem.type === "mapper-2" && (
              <div>
                <Checkbox
                  checked={handlerItem.throwException ?? true}
                  onChange={(e) => {
                    onChange(
                      formData.map((item, i) =>
                        i === selectedIndex
                          ? { ...item, throwException: e.target.checked }
                          : item,
                      ),
                      fieldPathId.path,
                    );
                  }}
                  style={{ marginBottom: 8 }}
                >
                  Throw exception on transformation failure
                </Checkbox>
                <Mapping
                  elementId="mapping"
                  mapping={
                    handlerItem.mappingDescription &&
                    typeof handlerItem.mappingDescription === "object"
                      ? handlerItem.mappingDescription
                      : MappingUtil.emptyMapping()
                  }
                  onChange={(value) => {
                    onChange(
                      formData.map((item, i) =>
                        i === selectedIndex
                          ? { ...item, mappingDescription: value }
                          : item,
                      ) as ArrayItem[],
                      fieldPathId.path,
                    );
                  }}
                />
              </div>
            )}
          </>
        )}
        {selectedItem && readOnlyMode && hasSchema(selectedItem) && (
          <div>
            <div className={styles.sectionTitle}>Schema</div>
            <Script
              value={formatValidationSchemaForDisplay(selectedItem.schema)}
              readOnly
              mode="json"
            />
          </div>
        )}
      </div>
    </div>
  );
};

export default CustomArrayField;
