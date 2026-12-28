import React, { useRef } from "react";
import { FieldProps } from "@rjsf/utils";
import { Script } from "../../../Script.tsx";
import { DescriptionTooltipIcon } from "../DescriptionTooltipFieldTemplate.tsx";
import { formatValidationSchemaForDisplay } from "../validationSchemaUtils.ts";
import styles from "../ChainElementModification.module.css";

const JsonField: React.FC<FieldProps> = ({
  formData,
  onChange,
  fieldPathId,
  readonly,
  disabled,
  uiSchema,
  id,
  required,
  schema,
}) => {
  const title = uiSchema?.["ui:title"] ?? schema?.title ?? "";
  const description = schema?.description;
  const lastEditedValueRef = useRef<string | undefined>(undefined);
  const value =
    typeof formData === "string" && formData === lastEditedValueRef.current
      ? formData
      : formatValidationSchemaForDisplay(formData);

  return (
    <div>
      <label htmlFor={id} className={styles["field-label"]}>
        {required ? <span className={styles["field-required"]}> *</span> : null}
        {title}
        {description && (
          <DescriptionTooltipIcon
            description={description}
            style={{ marginLeft: 6 }}
          />
        )}
      </label>
      <Script
        value={value}
        mode="json"
        readOnly={readonly || disabled}
        onChange={(nextValue) => {
          lastEditedValueRef.current = nextValue;
          onChange(nextValue, fieldPathId.path);
        }}
      />
    </div>
  );
};

export default JsonField;
