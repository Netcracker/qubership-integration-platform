import { isVsCode } from "../../../../../api/rest/vscodeExtensionApi.ts";
import { operationsPath } from "../../../../../misc/service-path.ts";
import React, { useCallback, useEffect, useState } from "react";
import { FieldProps } from "@rjsf/utils";
import { SelectProps } from "antd";
import { FormContext } from "../../ChainElementModificationContext.ts";
import { api } from "../../../../../api/api.ts";
import { useNotificationService } from "../../../../../hooks/useNotificationService.tsx";
import {
  Specification,
  SpecificationGroup,
} from "../../../../../api/apiTypes.ts";
import { JSONSchema7 } from "json-schema";
import { SelectAndNavigateField } from "./SelectAndNavigateField.tsx";
import { SelectTag } from "./SelectTag.tsx";
import styles from "./selectOptionValue.module.css";

function indexVersions(systemId: string, groups: SpecificationGroup[]) {
  const byId = new Map<string, string>();
  let latest: Specification | undefined;
  for (const group of groups) {
    for (const spec of group.specifications) {
      byId.set(spec.id, group.id);
      if (!latest || (spec.createdWhen ?? 0) > (latest.createdWhen ?? 0))
        latest = spec;
    }
  }
  return { systemId, groups: byId, latestId: latest?.id };
}

const SpecificationField: React.FC<
  FieldProps<string, JSONSchema7, FormContext>
> = (props) => {
  const notificationService = useNotificationService();
  const [options, setOptions] = useState<SelectProps["options"]>([]);
  const [versions, setVersions] = useState<ReturnType<typeof indexVersions>>();
  const [isLoading, setIsLoading] = useState<boolean>(false);
  const [specificationId, setSpecificationId] = useState<string | undefined>(
    props.formData,
  );
  const [specificationGroupId, setSpecificationGroupId] = useState<
    string | undefined
  >(props.registry.formContext?.integrationSpecificationGroupId);

  const systemId = props.registry.formContext?.integrationSystemId as string;
  const updateContext = props.registry.formContext.updateContext;

  const buildSpecificationOptions = (
    groupName: string,
    specifications: Specification[] | undefined,
  ): SelectProps["options"] => {
    return (
      specifications?.map((spec) => ({
        label: spec.name,
        selectedLabel: (
          <span className={styles.row}>
            <SelectTag value={groupName} />
            <span className={styles.text}>{spec.name}</span>
          </span>
        ),
        value: spec.id,
      })) ?? []
    );
  };

  const handleChange = useCallback(
    (newValue: string) => {
      const specGroupId = versions?.groups.get(newValue);
      setSpecificationId(newValue);
      setSpecificationGroupId(specGroupId);
      const context: Record<string, unknown> = {
        integrationSpecificationId: newValue,
        integrationSpecificationGroupId: specGroupId,
        integrationOperationId: "",
        integrationOperationPath: "",
        integrationOperationMethod: "",
        integrationOperationPathParameters: undefined,
        integrationOperationQueryParameters: undefined,
        after: undefined,
      };

      updateContext?.(context);
    },
    [updateContext, versions],
  );

  useEffect(() => {
    if (
      !systemId ||
      props.formData ||
      versions?.systemId !== systemId ||
      !versions.groups.size
    )
      return;
    if (isVsCode) {
      if (versions.latestId !== undefined) handleChange(versions.latestId);
      return;
    }

    let current = true;
    void api
      .getLatestApiSpecification(systemId)
      .then((latest) => {
        if (current) handleChange(latest.id);
      })
      .catch((error: unknown) => {
        if (current)
          notificationService.requestFailed(
            "Failed to load the latest API version",
            error,
          );
      });
    return () => {
      current = false;
    };
  }, [handleChange, systemId, props.formData, versions, notificationService]);

  useEffect(() => {
    let current = true;
    const loadSpecificationGroups = async () => {
      setIsLoading(true);
      try {
        if (systemId) {
          const groups = await api.getApiSpecifications(systemId);
          if (!current) return;

          const groupOptions: SelectProps["options"] =
            groups?.map((group) => ({
              label: <span className={styles.groupLabel}>{group.name}</span>,
              title: group.name,
              options: buildSpecificationOptions(
                group.name,
                group.specifications,
              ),
            })) ?? [];
          setVersions(indexVersions(systemId, groups));
          setOptions(groupOptions);
        } else {
          setVersions(undefined);
          setOptions([]);
        }
      } catch (error) {
        if (!current) return;
        setVersions(undefined);
        setOptions([]);
        notificationService.requestFailed("Failed to load API groups", error);
      } finally {
        if (current) setIsLoading(false);
      }
    };

    void loadSpecificationGroups();
    return () => {
      current = false;
    };
  }, [systemId, notificationService]);

  const title = props.uiSchema?.["ui:title"] ?? props.schema?.title ?? "";

  const navigationPath =
    specificationGroupId && specificationId
      ? operationsPath(systemId, specificationGroupId, specificationId)
      : "";

  return (
    <SelectAndNavigateField
      id={props.id}
      title={title}
      required={props.required}
      selectValue={props.formData}
      selectOptions={options}
      selectOnChange={handleChange}
      selectDisabled={isLoading}
      selectOptionLabelProp="selectedLabel"
      buttonTitle="Go to API version"
      buttonDisabled={!(specificationGroupId && specificationId)}
      buttonOnClick={navigationPath}
    />
  );
};

export default SpecificationField;
