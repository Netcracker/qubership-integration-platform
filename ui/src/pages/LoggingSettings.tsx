import React, { useCallback, useEffect, useState } from "react";
import {
  Checkbox,
  Col,
  Flex,
  Form,
  Row,
  Select,
  SelectProps,
  Space,
  Spin,
  Switch,
  Typography,
} from "antd";
import { useParams } from "react-router";
import {
  ChainRuntimeConfiguration,
  ChainRuntimeConfigurations,
  LogLoggingLevel,
  LogPayload,
  SessionLogDetails,
  SessionsLoggingLevel,
} from "../api/apiTypes.ts";
import { capitalize } from "../misc/format-utils.ts";

import { api } from "../api/api.ts";
import { useNotificationService } from "../hooks/useNotificationService.tsx";
import styles from "./Chain.module.css";
import { LoggingSettingsSourceTag } from "../components/logging/LoggingSettingsSourceTag.tsx";
import { hasPermissions } from "../permissions/funcs.ts";
import { usePermissions } from "../permissions/usePermissions.tsx";
import {
  createMaskedFieldRow,
  type MaskedFieldRow,
  MaskedFields,
} from "./MaskedFields.tsx";
import { ApplyFormButton } from "../components/ApplyFormButton.tsx";
import { Require } from "../permissions/Require.tsx";
import { ChainHeaderActions } from "./ChainHeaderActionsContext.tsx";
import { pickChainRuntimeConfiguration } from "../misc/logging-utils.ts";

const { useForm } = Form;

type ChainRuntimeConfigurationFormState = Omit<
  ChainRuntimeConfiguration,
  "maskedFields"
> & {
  maskedFields?: MaskedFieldRow[];
  custom: boolean;
};

function validateMaskedFieldNames(_: unknown, fields: MaskedFieldRow[] = []) {
  const names = new Set<string>();
  for (const { name } of fields) {
    if (names.has(name)) {
      return Promise.reject(
        new Error(`Masked field "${name}" already exists.`),
      );
    }
    names.add(name);
  }
  return Promise.resolve();
}

export const LoggingSettings: React.FC = () => {
  const { chainId } = useParams<{ chainId: string }>();
  const [isLoading, setIsLoading] = useState<boolean>(false);
  const [isUpdating, setIsUpdating] = useState<boolean>(false);
  const [isCustom, setIsCustom] = useState<boolean>(false);
  const [configurations, setConfigurations] =
    useState<ChainRuntimeConfigurations | null>(null);
  const [form] = useForm();
  const notificationService = useNotificationService();
  const permissions = usePermissions();
  const [disabled, setDisabled] = useState<boolean>(false);

  useEffect(() => {
    setDisabled(!hasPermissions(permissions, { loggingSettings: ["update"] }));
  }, [permissions]);

  const getChainRuntimeConfigurations = useCallback(async () => {
    if (!chainId) {
      return null;
    }
    setIsLoading(true);
    try {
      return await api.getRuntimeConfigurations(chainId);
    } catch (error) {
      notificationService.requestFailed(
        "Failed to get chain runtime configuration",
        error,
      );
      return null;
    } finally {
      setIsLoading(false);
    }
  }, [chainId, notificationService]);

  const updateChainRuntimeConfiguration = useCallback(
    async ({
      custom,
      maskedFields,
      ...configuration
    }: ChainRuntimeConfigurationFormState) => {
      if (!chainId) {
        return;
      }
      setIsUpdating(true);
      try {
        await api.updateRuntimeConfiguration(
          chainId,
          custom
            ? {
                ...configuration,
                maskedFields: maskedFields?.map(({ name }) => ({ name })),
              }
            : {},
        );
        if (!custom) {
          setConfigurations((previous) => ({ ...previous, custom: undefined }));
        }
      } catch (error) {
        notificationService.requestFailed(
          "Failed to update chain runtime configuration",
          error,
        );
      } finally {
        setIsUpdating(false);
      }
    },
    [chainId, notificationService],
  );

  const updateFormState = useCallback(
    (configurations: ChainRuntimeConfigurations | null) => {
      const configuration = pickChainRuntimeConfiguration(configurations);
      const custom = !!configurations?.custom;
      const newState = {
        ...configuration,
        custom,
        maskedFields: configuration?.maskedFields?.map(createMaskedFieldRow),
      };
      setIsCustom(custom);
      form.resetFields();
      form.setFieldsValue(newState);
    },
    [form],
  );

  useEffect(() => {
    void getChainRuntimeConfigurations().then(setConfigurations);
  }, [chainId, getChainRuntimeConfigurations]);

  useEffect(() => {
    updateFormState(configurations);
  }, [configurations, updateFormState]);

  const sessionLevelOptions: SelectProps<SessionsLoggingLevel>["options"] =
    Object.values(SessionsLoggingLevel).map((value) => {
      return {
        value: value,
        label: capitalize(value),
      };
    });

  const sessionLogDetailsOptions: SelectProps<SessionLogDetails>["options"] =
    Object.values(SessionLogDetails).map((value) => {
      return {
        value: value,
        label: capitalize(value),
      };
    });

  const logLoggingLevelOptions: SelectProps<LogLoggingLevel>["options"] =
    Object.entries(LogLoggingLevel).map(([key, value]) => ({
      value: value,
      label: capitalize(key),
    }));

  const logPayloadOptions: SelectProps<LogPayload>["options"] = Object.values(
    LogPayload,
  ).map((value) => ({
    value: value,
    label: capitalize(value),
  }));

  const formDisabled = isLoading || disabled;

  return (
    <div
      style={{
        height: "100%",
        width: "100%",
        display: "flex",
        flexDirection: "column",
        overflow: "hidden",
      }}
    >
      <ChainHeaderActions>
        <Require permissions={{ loggingSettings: ["update"] }}>
          <ApplyFormButton
            style={{ order: 1 }}
            formId="logging-settings-form"
            loading={isLoading || isUpdating}
          >
            Save
          </ApplyFormButton>
        </Require>
      </ChainHeaderActions>
      <Form<ChainRuntimeConfigurationFormState>
        id="logging-settings-form"
        layout="vertical"
        disabled={formDisabled}
        form={form}
        onValuesChange={(
          changedValues: Partial<ChainRuntimeConfigurationFormState>,
        ) => {
          if (changedValues.custom !== undefined) {
            setIsCustom(changedValues.custom);
          }
        }}
        onFinish={(values) => void updateChainRuntimeConfiguration(values)}
        style={{ flexGrow: 1 }}
      >
        <Flex
          vertical
          className={styles.pageContainer}
          style={{ height: "100%" }}
          gap={16}
        >
          <Flex vertical={false} justify={"space-between"}>
            <Space>
              <Form.Item
                layout={"horizontal"}
                label={null}
                name="custom"
                valuePropName="checked"
                style={{ marginBottom: 0 }}
              >
                <Switch aria-label="Use custom settings" />
              </Form.Item>
              <Typography.Text>Use custom settings</Typography.Text>
            </Space>
            <Space>
              <Typography.Text>Settings source</Typography.Text>
              <LoggingSettingsSourceTag
                isCustom={isCustom}
                isConsulDefault={configurations?.consulDefault !== undefined}
              />
            </Space>
          </Flex>
          <Row gutter={16} style={{ height: "100%" }}>
            <Col span={6} style={{ display: "flex", flexDirection: "column" }}>
              <Flex
                vertical
                style={{
                  height: 0,
                  flexShrink: 1,
                  flexGrow: 1,
                  minHeight: 0,
                  overflowY: "auto",
                  scrollbarGutter: "stable",
                  display: "flex",
                  flexDirection: "column",
                }}
              >
                {isLoading && (
                  <Spin
                    size="large"
                    style={{
                      position: "absolute",
                      left: "calc(50% - 16px)",
                      top: "calc(50% - 16px)",
                    }}
                  />
                )}
                <Form.Item label="Session level" name="sessionsLoggingLevel">
                  <Select<SessionsLoggingLevel>
                    disabled={formDisabled || !isCustom}
                    options={sessionLevelOptions}
                  ></Select>
                </Form.Item>
                <Form.Item label="Session log details" name="sessionLogDetails">
                  <Select<SessionLogDetails>
                    disabled={formDisabled || !isCustom}
                    options={sessionLogDetailsOptions}
                  ></Select>
                </Form.Item>
                <Form.Item label="Log level" name="logLoggingLevel">
                  <Select<LogLoggingLevel>
                    disabled={formDisabled || !isCustom}
                    options={logLoggingLevelOptions}
                  ></Select>
                </Form.Item>
                <Form.Item label="Log payload" name="logPayload">
                  <Select<LogPayload[]>
                    disabled={formDisabled || !isCustom}
                    mode="multiple"
                    allowClear
                    options={logPayloadOptions}
                  ></Select>
                </Form.Item>
                <Form.Item
                  label={null}
                  name="dptEventsEnabled"
                  valuePropName="checked"
                >
                  <Checkbox disabled={formDisabled || !isCustom}>
                    Produce DPT Events
                  </Checkbox>
                </Form.Item>
                <Form.Item
                  label={null}
                  name="maskingEnabled"
                  valuePropName="checked"
                >
                  <Checkbox disabled={formDisabled || !isCustom}>
                    Enable logging masking
                  </Checkbox>
                </Form.Item>
              </Flex>
            </Col>
            <Col span={18} style={{ display: "flex", flexDirection: "column" }}>
              <Form.Item
                name={"maskedFields"}
                dependencies={["custom"]}
                rules={
                  isCustom ? [{ validator: validateMaskedFieldNames }] : []
                }
                className={"flex-form-item flex-form-item-h100"}
                style={{ height: "0" }}
              >
                <MaskedFields
                  disabled={formDisabled || !isCustom}
                  loading={isLoading}
                />
              </Form.Item>
            </Col>
          </Row>
        </Flex>
      </Form>
    </div>
  );
};
