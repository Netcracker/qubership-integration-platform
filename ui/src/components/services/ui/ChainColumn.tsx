import React, { useState } from "react";
import { Dropdown, Button, Tooltip, Typography } from "antd";
import type { MenuProps } from "antd";
import {
  isVsCode,
  VSCodeExtensionApi,
} from "../../../api/rest/vscodeExtensionApi";
import { api } from "../../../api/api";
import { OverridableIcon } from "../../../icons/IconProvider.tsx";

export interface Chain {
  id: string;
  name: string;
}

interface ChainColumnProps {
  chains: Chain[];
  incomplete?: boolean;
}

export const ChainColumn: React.FC<ChainColumnProps> = ({
  chains,
  incomplete,
}) => {
  const [open, setOpen] = useState(false);

  const warning = incomplete && (
    <Tooltip title="Some chain references could not be checked. Restore access to the chain files and refresh API Groups.">
      <Typography.Text type="warning" tabIndex={0}>
        Usage incomplete
      </Typography.Text>
    </Tooltip>
  );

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

  const handleMenuClick = (chainId: string) => {
    if (isVsCode) {
      if (api instanceof VSCodeExtensionApi) {
        void api.openChainInNewTab(chainId);
      }
    } else {
      window.open(`/chains/${chainId}/graph`, "_blank");
      setOpen(false);
    }
  };

  const items: MenuProps["items"] = chains.map((chain) => ({
    key: chain.id,
    label: chain.name,
    onClick: () => handleMenuClick(chain.id),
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
