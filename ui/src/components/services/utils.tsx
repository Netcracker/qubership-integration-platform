import React from "react";
import { Tag } from "antd";
import { isSpecification, ServiceEntity } from "./ServicesTreeTable";
import {
  ContextSystem,
  IntegrationSystem,
  Specification,
} from "../../api/apiTypes.ts";
import { SOLID_TAG_TONES } from "../../theme/semanticColors";
import { ChainUsageWarning } from "./ui/ChainColumn";

export type UsageStatus = "Deprecated" | "In use" | "New" | "Usage incomplete";

export function getUsageStatus(element: Specification): UsageStatus {
  if (element.deprecated) return "Deprecated";
  if (element.chains && element.chains.length > 0) return "In use";
  return element.chainsIncomplete ? "Usage incomplete" : "New";
}

const STATUS_COLORS: Record<
  Exclude<UsageStatus, "Usage incomplete">,
  string
> = {
  New: SOLID_TAG_TONES.blue,
  "In use": SOLID_TAG_TONES.green,
  Deprecated: SOLID_TAG_TONES.red,
};

export const UsageStatusTag: React.FC<{ element: ServiceEntity }> = ({
  element,
}) => {
  if (!isSpecification(element)) return null;
  const status = getUsageStatus(element);
  if (status === "Usage incomplete") return <ChainUsageWarning />;
  return (
    <Tag
      className="cip-solid-tag"
      style={{
        background: STATUS_COLORS[status],
        color: "#fff",
        border: "none",
      }}
    >
      {status}
    </Tag>
  );
};

export function prepareFile(file: File) {
  const now = new Date();
  const pad = (n: number) => n.toString().padStart(2, "0");
  const fileName = `export-${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())}T${pad(now.getHours())}_${pad(now.getMinutes())}_${pad(now.getSeconds())}.zip`;
  return new File([file], fileName, { type: file.type });
}

export function validateFiles(
  fileList: File[],
  supportedExtensions: string[],
): { valid: boolean; message?: string } {
  if (fileList.length === 0) {
    return { valid: false, message: "Choose at least one file" };
  }

  const maxSize = 25 * 1024 * 1024; // 25MB in bytes
  const oversizedFiles = fileList.filter((file) => file.size > maxSize);
  if (oversizedFiles.length > 0) {
    return {
      valid: false,
      message: `File(s) too large: ${oversizedFiles.map((f) => f.name).join(", ")}. Maximum size is 25MB per file.`,
    };
  }

  const invalidFiles = fileList.filter((file) => {
    const extension = file.name
      .toLowerCase()
      .substring(file.name.lastIndexOf("."));
    return !supportedExtensions.includes(extension);
  });

  if (invalidFiles.length > 0) {
    return {
      valid: false,
      message: `Unsupported file type(s): ${invalidFiles.map((f) => f.name).join(", ")}. Supported: ${supportedExtensions.join(", ")}`,
    };
  }

  return { valid: true };
}

export const environmentLabels = {
  DEVELOPMENT: "Development",
  DEVELOPMENT1: "Development1",
  DEVELOPMENT2: "Development2",
  QA: "QA",
  QA1: "QA1",
  QA2: "QA2",
  PRODUCTION: "Production",
  PRODUCTION1: "Production1",
  PRODUCTION2: "Production2",
  STAGING: "Staging",
  STAGING1: "Staging1",
  STAGING2: "Staging2",
  SVT: "SVT",
  SVT1: "SVT1",
  SVT2: "SVT2",
};

export const environmentLabelOptions = Object.entries(environmentLabels).map(
  ([key, value]) => ({ label: value, value: key }),
);

export const serviceCache: { [key: string]: IntegrationSystem } = {};

export const invalidateServiceCache = (systemId: string) => {
  delete serviceCache[systemId];
  console.log(`Service cache invalidated for: ${systemId}`);
};

export const contextServiceCache: { [key: string]: ContextSystem } = {};
