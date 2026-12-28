import type { IntegrationSystem } from "@netcracker/qip-ui";
import { Uri } from "vscode";
import { LabelUtils } from "../api-services/LabelUtils";
import { IntegrationSystemType } from "../api-services/servicesTypes";
import { getServiceType, type ServiceDocument } from "./file/serviceFiles";
export function serviceDetails(service: ServiceDocument, uri: Uri): IntegrationSystem {
  return {
    id: service.id,
    name: service.name,
    description: service.content?.description || "",
    activeEnvironmentId: service.content?.activeEnvironmentId || "",
    type: getServiceType(service, uri) as IntegrationSystemType,
    internalServiceName: service.content?.internalServiceName || "",
    protocol: service.content?.protocol || "",
    extendedProtocol: service.content?.extendedProtocol || "",
    specification: service.content?.specification || "",
    labels: LabelUtils.toEntityLabels(service.content?.labels || []),
  };
}

export function removeEnvironment(
  content: ServiceDocument["content"],
  id: string,
  selectFirst: boolean,
): boolean {
  const environments: Array<{ id: string }> = content.environments ?? [];
  const index = environments.findIndex((environment) => environment.id === id);
  if (index === -1) {
    return false;
  }
  environments.splice(index, 1);
  if (content.activeEnvironmentId === id) {
    content.activeEnvironmentId = selectFirst ? (environments[0]?.id ?? "") : "";
  }
  return true;
}
