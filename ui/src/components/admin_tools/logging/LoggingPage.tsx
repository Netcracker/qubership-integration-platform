import React, { useCallback, useState } from "react";
import { Flex } from "antd";
import commonStyles from "../CommonStyle.module.css";
import { AdminToolsHeader } from "../AdminToolsHeader.tsx";
import { ProtectedButton } from "../../../permissions/ProtectedButton.tsx";
import { useNotificationService } from "../../../hooks/useNotificationService.tsx";
import { api } from "../../../api/api.ts";
import { downloadFile } from "../../../misc/download-utils.ts";
import { useModalsContext } from "../../../Modals.tsx";
import {
  LoggingSettingsExportDialog,
  LoggingSettingsExportProps,
} from "./LoggingSettingsExportDialog.tsx";

export const LoggingPage: React.FC = (): React.ReactNode => {
  const [processing, setProcessing] = useState<boolean>(false);
  const notificationService = useNotificationService();
  const { showModal } = useModalsContext();

  const exportLoggingSettings = useCallback(
    async (properties: LoggingSettingsExportProps) => {
      setProcessing(true);
      try {
        const file = await api.exportRuntimeConfiguration(
          properties.resourceName,
        );
        downloadFile(file, "logging-settings.yaml");
      } catch (error) {
        notificationService.requestFailed(
          "Failed to export logging settings",
          error,
        );
      } finally {
        setProcessing(false);
      }
    },
    [notificationService],
  );

  return (
    <Flex vertical className={commonStyles["container"]}>
      <AdminToolsHeader
        title="Logging"
        toolbar={
          <ProtectedButton
            require={{ loggingSettings: ["export"] }}
            tooltipProps={{ title: "Export" }}
            buttonProps={{
              loading: processing,
              type: "primary",
              children: "Export",
              onClick: () =>
                showModal({
                  component: (
                    <LoggingSettingsExportDialog
                      onSubmit={exportLoggingSettings}
                    />
                  ),
                }),
              "data-testid": "export-logging-settings",
            }}
          />
        }
      />
    </Flex>
  );
};
