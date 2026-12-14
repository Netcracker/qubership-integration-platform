import React from "react";
import { Button, ButtonProps } from "antd";

type ApplyFormButtonProps = {
  formId: string;
  loading?: boolean;
  disabled?: boolean;
} & Omit<ButtonProps, "loading" | "disabled">;

export const ApplyFormButton: React.FC<ApplyFormButtonProps> = ({
  formId,
  loading,
  disabled,
  children,
  ...rest
}) => (
  <Button
    type="primary"
    htmlType="submit"
    form={formId}
    loading={loading}
    disabled={disabled}
    {...rest}
  >
    {children ?? "Apply" }
  </Button>
);
