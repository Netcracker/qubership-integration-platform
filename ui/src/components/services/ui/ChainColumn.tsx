import React, { useState } from "react";
import { Dropdown, Button, Tooltip, Typography } from "antd";
import type { MenuProps } from "antd";
import {
  isVsCode,
  VSCodeExtensionApi,
} from "../../../api/rest/vscodeExtensionApi";
import { api } from "../../../api/api";
import type { ChainUsage } from "../../../api/apiTypes";
import { useNotificationService } from "../../../hooks/useNotificationService";
import { OverridableIcon } from "../../../icons/IconProvider.tsx";

export const ChainUsageWarning = () => (
  <Tooltip title="Some chain references could not be checked. Restore access to the chain files or fix invalid chain definitions, then refresh API Groups.">
    <Typography.Text type="warning" tabIndex={0}>
      Usage incomplete
    </Typography.Text>
  </Tooltip>
);

export type Chain = Pick<ChainUsage, "id" | "name" | "filePath">;

interface ChainColumnProps {
  chains: Chain[];
  incomplete?: boolean;
}

export const ChainColumn: React.FC<ChainColumnProps> = ({
  chains,
  incomplete,
}) => {
  const [open, setOpen] = useState(false);
  const notify = useNotificationService();

  const warning = incomplete && <ChainUsageWarning />;

  if (!chains || chains.length === 0) {
    return (
      warning || (
        <div
          style={{
            color: "var(--vscode-descriptionForeground, rgba(0, 0, 0, 0.45))",
          }}
        >
          No chains
        </div>
      )
    );
  }

  const handleMenuClick = ({ id, filePath }: Chain) => {
    if (isVsCode) {
      if (api instanceof VSCodeExtensionApi) {
        void api.openChainInNewTab(id, filePath).catch(() => {
          notify.error(
            "Cannot open the caller. Reopen API Groups to refresh the caller list, then try again.",
          );
        });
      }
    } else {
      window.open(`/chains/${id}/graph`, "_blank");
      setOpen(false);
    }
  };

  const items: MenuProps["items"] = chains.map((chain) => ({
    key: chain.filePath ?? chain.id,
    label: chain.name,
    onClick: () => handleMenuClick(chain),
  }));

  return (
    <div>
      <Dropdown
        menu={{ items }}
        trigger={["click"]}
        open={open}
        onOpenChange={setOpen}
      >
        <Button type="link">
          {chains.length} {chains.length === 1 ? "chain" : "chains"}{" "}
          <OverridableIcon name="down" />
        </Button>
      </Dropdown>
      {warning && <div>{warning}</div>}
    </div>
  );
};
