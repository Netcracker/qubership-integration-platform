import React, { useState } from "react";
import { Form, Select, SelectProps } from "antd";
import { EntityLabel } from "../../api/apiTypes.ts";
import { EntityLabels } from "../labels/EntityLabels.tsx";
import { InlineEdit } from "../InlineEdit.tsx";
import { useNotificationService } from "../../hooks/useNotificationService.tsx";

export type LabelsEditorProps = {
  labels: EntityLabel[];
  onSave: (labels: string[]) => Promise<void>;
};

const LabelsInput: React.FC = () => {
  const [options, setOptions] = useState<SelectProps["options"]>([]);
  const form = Form.useFormInstance();

  return (
    <Form.Item name="labels" style={{ marginBottom: 0 }}>
      <Select
        autoFocus
        mode="tags"
        style={{ width: "100%" }}
        onChange={(_, opts) => {
          setOptions(opts as SelectProps["options"]);
        }}
        onKeyDown={(event) => {
          if (event.key === "Enter") {
            form.submit();
          }
        }}
        tokenSeparators={[" "]}
        options={options}
        classNames={{ popup: { root: "not-displayed" } }}
        suffixIcon={<></>}
      />
    </Form.Item>
  );
};

export const LabelsEdit: React.FC<LabelsEditorProps> = ({ labels, onSave }) => {
  const notificationService = useNotificationService();
  const editableLabels = labels.filter((label) => !label.technical);

  return (
    <InlineEdit<{ labels: string[] }>
      values={{ labels: editableLabels.map((label) => label.name) }}
      editor={<LabelsInput />}
      viewer={<EntityLabels labels={labels} />}
      onSubmit={async ({ labels: names }) => {
        try {
          await onSave(names);
        } catch (error) {
          notificationService.requestFailed(
            "Failed to save labels",
            error,
          );
          throw error;
        }
      }}
    />
  );
};
