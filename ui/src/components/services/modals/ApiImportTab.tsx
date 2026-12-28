import { useEffect, useState } from "react";
import { api } from "../../../api/api";
import { getErrorMessage } from "../../../misc/error-utils";
import { useNotificationService } from "../../../hooks/useNotificationService";
import styles from "../Services.module.css";
import { Form, Select, Spin, Typography } from "antd";
import type { SpecApiFile } from "../../../api/apiTypes";
import { SourceFlagTag } from "../ui/SourceFlagTag";

interface Props {
  selected?: SpecApiFile;
  onSelect: (file?: SpecApiFile) => void;
}

export function ApiImportTab({ selected, onSelect }: Props) {
  const notify = useNotificationService();
  const [specApiFiles, setSpecApiFiles] = useState<SpecApiFile[]>();
  useEffect(() => {
    void api
      .getSpecApiFiles()
      .then(setSpecApiFiles)
      .catch((error: unknown) => {
        setSpecApiFiles([]);
        notify.requestFailed(
          getErrorMessage(error, "Failed to load API contract files"),
          error,
        );
      });
  }, [notify]);
  if (!specApiFiles) return <Spin className={styles.spinCenter} />;
  if (!specApiFiles.length)
    return (
      <Typography.Text type="secondary">
        No API contract files found
      </Typography.Text>
    );
  return (
    <Form.Item label="API Contract" className={styles.formItemMargin}>
      <Select
        showSearch
        placeholder="Select API contract"
        optionFilterProp="label"
        filterOption={(input, option) =>
          typeof option?.label === "string" &&
          option.label.toLowerCase().startsWith(input.toLowerCase())
        }
        value={selected?.id}
        onChange={(id) => onSelect(specApiFiles.find((file) => file.id === id))}
        allowClear
      >
        {specApiFiles.map((file) => (
          <Select.Option key={file.id} value={file.id} label={file.name}>
            <div
              style={{
                display: "flex",
                alignItems: "center",
                gap: 8,
              }}
            >
              <span>{file.name}</span>
              <SourceFlagTag source={file.protocol} kind="protocol" />
            </div>
          </Select.Option>
        ))}
      </Select>
    </Form.Item>
  );
}
