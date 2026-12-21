import { Button, Form, Input, Modal } from "antd";
import React, { useCallback, useState } from "react";
import { useModalContext } from "../../../ModalContextProvider.tsx";

export function isValidK8sResourceName(name: string): boolean {
  return (
    !!name &&
    /^[a-z0-9]([-a-z0-9]*[a-z0-9])?(\.[a-z0-9]([-a-z0-9]*[a-z0-9])?)*$/.test(
      name,
    ) &&
    name.length < 253
  );
}

export type LoggingSettingsExportProps = {
  resourceName: string;
};

export type LoggingSettingsExportDialogProps = {
  onSubmit: (properties: LoggingSettingsExportProps) => void | Promise<void>;
};

export const LoggingSettingsExportDialog: React.FC<
  LoggingSettingsExportDialogProps
> = ({ onSubmit }) => {
  const { closeContainingModal } = useModalContext();
  const [confirmLoading, setConfirmLoading] = useState(false);
  const formId = "logging-settings-export-dialog";

  const runSubmitResult = useCallback(
    (result: void | Promise<void>) => {
      if (result instanceof Promise) {
        result
          .then(() => {
            closeContainingModal();
            setConfirmLoading(false);
          })
          .catch(() => {
            setConfirmLoading(false);
          });
      } else {
        closeContainingModal();
        setConfirmLoading(false);
      }
    },
    [closeContainingModal],
  );

  const onFinish = useCallback(
    async (values: LoggingSettingsExportProps) => {
      setConfirmLoading(true);
      try {
        const result = onSubmit(values);
        runSubmitResult(result);
      } catch {
        setConfirmLoading(false);
      }
    },
    [onSubmit, runSubmitResult],
  );

  return (
    <Modal
      title="Export logging settings"
      centered
      open={true}
      onCancel={closeContainingModal}
      footer={[
        <Button
          key="cancel"
          disabled={confirmLoading}
          onClick={closeContainingModal}
        >
          Cancel
        </Button>,
        <Button
          key="submit"
          type="primary"
          form={formId}
          htmlType={"submit"}
          loading={confirmLoading}
        >
          Submit
        </Button>,
      ]}
    >
      <Form<LoggingSettingsExportProps>
        id={formId}
        disabled={confirmLoading}
        layout="vertical"
        onFinish={(values) => void onFinish(values)}
      >
        <Form.Item
          label="Resource name"
          name="resourceName"
          rules={[
            { required: true, message: "Resource name is required" },
            {
              validator: (_, value: string) => {
                return isValidK8sResourceName(value)
                  ? Promise.resolve()
                  : Promise.reject(
                      new Error("Should be valid K8s resource name"),
                    );
              },
            },
          ]}
        >
          <Input autoFocus={true} />
        </Form.Item>
      </Form>
    </Modal>
  );
};
