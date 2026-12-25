import React, { useState } from "react";
import { useModalContext } from "../../../ModalContextProvider.tsx";
import { Button, Form, Input, Modal } from "antd";
import { KeyValuePair } from "../../../misc/key-value-text-util.ts";
import TextArea from "antd/es/input/TextArea";

export type AddVariableDialogProps = {
  onSubmit?: (props: KeyValuePair) => Promise<void>;
};

export const AddVariableDialog: React.FC<AddVariableDialogProps> = ({
  onSubmit,
}): React.ReactNode => {
  const { closeContainingModal } = useModalContext();
  const [confirmLoading, setConfirmLoading] = useState(false);
  return (
    <Modal
      title="Add Variable"
      centered
      open={true}
      onCancel={closeContainingModal}
      footer={[
        <Button key={"cancel"} size="middle" onClick={closeContainingModal}>
          Cancel
        </Button>,
        <Button
          key={"create"}
          type="primary"
          size="middle"
          loading={confirmLoading}
          htmlType="submit"
          form="addVariableForm"
        >
          Add
        </Button>,
      ]}
    >
      <Form<KeyValuePair>
        id="addVariableForm"
        layout="vertical"
        onFinish={(values) => {
          setConfirmLoading(true);
          try {
            const result = onSubmit?.({
              key: values.key,
              value: values.value ?? "",
            });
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
            // eslint-disable-next-line @typescript-eslint/no-unused-vars
          } catch (error) {
            setConfirmLoading(false);
          }
        }}
      >
        <Form.Item
          name="key"
          label="Name"
          rules={[
            {
              required: true,
              pattern: /^[a-z][-a-z0-9]*$/,
              message:
                "Variable's name must be specified in lower case, start with a letter and contain no special symbols besides «-», which could be used as a delimiter.",
            },
          ]}
        >
          <Input placeholder="Enter key" />
        </Form.Item>
        <Form.Item name="value" label="Value">
          <TextArea
            placeholder="Enter value"
            rows={1}
            autoSize={{ maxRows: 3 }}
          />
        </Form.Item>
      </Form>
    </Modal>
  );
};
