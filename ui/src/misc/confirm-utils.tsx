import type { ReactNode } from "react";
import type { ModalFuncProps } from "antd";
import { modal } from "./antd-app.ts";
import { ExclamationCircleFilled } from "@ant-design/icons";

type ConfirmAndRunOptions = Pick<
  ModalFuncProps,
  | "content"
  | "closable"
  | "okText"
  | "cancelText"
  | "okType"
  | "okButtonProps"
  | "cancelButtonProps"
  | "icon"
  | "width"
  | "centered"
> & {
  title: ReactNode;
  /** Runs on confirm. A returned promise keeps the dialog in its loading state. */
  onOk: () => void | Promise<void>;
};

export function confirmAndRun({ onOk, ...props }: ConfirmAndRunOptions) {
  modal.confirm({
    closable: true,
    centered: true,
    icon: (
      <ExclamationCircleFilled
        className="foo"
        style={{ color: "var(--ant-color-error)" }}
      />
    ),
    ...props,
    onOk: async () => onOk(),
  });
}
