import { isVsCode } from "../../../api/rest/vscodeExtensionApi";
import { resolveOperationTabTitle } from "../../../misc/browserTabTitle";
import React from "react";
import { Alert, Tabs, Spin } from "antd";
import { api } from "../../../api/api";
import { getErrorMessage } from "../../../misc/error-utils";
import { useAsyncRequest } from "../useAsyncRequest";
import { Prism as SyntaxHighlighter } from "react-syntax-highlighter";
import { useSyntaxHighlighterTheme } from "../../../hooks/useSyntaxHighlighterTheme";
import { ModalWithFullscreenToggle } from "../../modal/ModalWithFullscreenToggle.tsx";
import styles from "./OperationInfoModal.module.css";

function JsonContent({ data }: { data: unknown }) {
  const syntaxTheme = useSyntaxHighlighterTheme();
  return (
    <SyntaxHighlighter
      language="json"
      style={syntaxTheme}
      className={styles.codeBlock}
      customStyle={{
        margin: 0,
        height: "100%",
        boxSizing: "border-box",
      }}
      PreTag="pre"
      CodeTag="code"
    >
      {JSON.stringify(data ?? {}, null, 2)}
    </SyntaxHighlighter>
  );
}
interface OperationInfoModalProps {
  operationId: string;
  routeOperationName?: string;
  onClose: () => void;
}

export const OperationInfoModal: React.FC<OperationInfoModalProps> = ({
  operationId,
  routeOperationName,
  onClose,
}) => {
  const {
    value: operationInfo,
    errorObject,
    loading,
  } = useAsyncRequest(() => api.getOperationInfo(operationId), {
    immediate: true,
  });
  React.useEffect(() => {
    if (!isVsCode && routeOperationName && operationInfo) {
      document.title = resolveOperationTabTitle(
        routeOperationName,
        operationInfo.specification,
      );
    }
  }, [routeOperationName, operationInfo]);

  return (
    <ModalWithFullscreenToggle
      open
      onCancel={onClose}
      title="Operation info"
      footer={null}
      destroyOnHidden
    >
      {errorObject ? (
        <Alert
          type="error"
          showIcon
          title={getErrorMessage(errorObject, "Unable to read the operation")}
        />
      ) : loading ? (
        <Spin />
      ) : (
        <Tabs
          className={styles.tabs}
          defaultActiveKey="specification"
          items={[
            {
              key: "specification",
              label: "Operation definition",
              children: <JsonContent data={operationInfo?.specification} />,
            },
            {
              key: "request",
              label: "Request schema",
              children: <JsonContent data={operationInfo?.requestSchema} />,
            },
            {
              key: "response",
              label: "Response schemas",
              children: <JsonContent data={operationInfo?.responseSchemas} />,
            },
          ]}
        />
      )}
    </ModalWithFullscreenToggle>
  );
};
