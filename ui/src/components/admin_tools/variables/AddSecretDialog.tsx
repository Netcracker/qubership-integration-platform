import React, { useState } from "react";
import { useModalContext } from "../../../ModalContextProvider.tsx";
import { Button, Form, Input, Modal } from "antd";

export type AddSecretDialogProps = {
  onSubmit?: (name: string) => Promise<void>;
};

export const AddSecretDialog: React.FC<AddSecretDialogProps> = ({
  onSubmit,
}): React.ReactNode => {
  const { closeContainingModal } = useModalContext();
  const [confirmLoading, setConfirmLoading] = useState(false);
  return (
    <Modal
      title="Add Secret"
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
          form="addSecretForm"
        >
          Add
        </Button>,
      ]}
    >
      <Form<{ name: string }>
        id="addSecretForm"
        layout="vertical"
        onFinish={({ name }) => {
          setConfirmLoading(true);
          try {
            const result = onSubmit?.(name);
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
          name="name"
          label="Name"
          rules={[
            {
              required: true,
              pattern: /^[a-z][-a-z0-9]*$/,
              message:
                "Secret's name must be specified in lower case, start with a letter and contain no special symbols besides «-», which could be used as a delimiter.",
            },
          ]}
        >
          <Input placeholder="Add name" />
        </Form.Item>
      </Form>
    </Modal>
  );
};
