import { Form, Input, type GetProps } from "antd";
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

  return (
    <Form.Item name={name} rules={rules} style={{ marginBottom: 0 }}>
      <Input.TextArea
        autoFocus
        autoSize
        {...inputProps}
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
