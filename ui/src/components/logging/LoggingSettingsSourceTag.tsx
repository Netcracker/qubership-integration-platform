import { Tag, Tooltip } from "antd";
import React, { useCallback } from "react";

type LoggingSettingsSourceTagProps = {
  isCustom?: boolean;
  isConsulDefault?: boolean;
};
export const LoggingSettingsSourceTag: React.FC<
  LoggingSettingsSourceTagProps
> = ({ isCustom, isConsulDefault }) => {
  const loggingSettingsSourceLabel = useCallback((): string => {
    if (isCustom) {
      return "Custom";
    } else if (isConsulDefault) {
      return "Default (Consul)";
    }

    return "Default (Fallback)";
  }, [isCustom, isConsulDefault]);

  const getColor = useCallback((): string => {
    if (isCustom) {
      return "blue";
    } else if (isConsulDefault) {
      return "green";
    } else {
      return "orange";
    }
  }, [isCustom, isConsulDefault]);

  return (
    <Tooltip
      placement="right"
      title='No logging settings found in the Consul, therefore standard CIP parameters are used for chain deployments.
                To adjust them, toggle "Override default properties" switch, specify desired options and save them via [Apply] button.'
      disabled={isCustom || isConsulDefault}
    >
      <Tag
        style={{ fontSize: "13px", padding: "3px 8px" }}
        color={getColor()}
        variant={"outlined"}
      >
        {loggingSettingsSourceLabel()}
      </Tag>
    </Tooltip>
  );
};
