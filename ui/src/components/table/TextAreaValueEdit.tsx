import { useContext } from "react";
import { Form, Input, type GetProps } from "antd";
import { InlineEditContext } from "../InlineEdit.tsx";
import type { Rule } from "antd/lib/form/index";

export type TextAreaValueEditorProps = {
  name: string;
  rules?: Rule[];
  inputProps?: Omit<GetProps<typeof Input.TextArea>, "onBlur" | "onPressEnter">;
};

export function TextAreaValueEdit({
  name,
  rules,
  inputProps,
}: Readonly<TextAreaValueEditorProps>) {
  const form = Form.useFormInstance();
  const inlineEditContext = useContext(InlineEditContext);

  return (
    <Form.Item name={name} rules={rules} style={{ marginBottom: 0 }}>
      <Input.TextArea
        autoFocus
        autoSize
        {...inputProps}
        onKeyDown={(event) => {
          if (event.key === "Escape") {
            event.preventDefault();
            event.stopPropagation();
            inlineEditContext?.toggle();
          } else {
            inputProps?.onKeyDown?.(event);
          }
        }}
        onPressEnter={(event) => {
          if (!event.shiftKey) {
            event.preventDefault();
            form.submit();
          }
        }}
      />
    </Form.Item>
  );
}
