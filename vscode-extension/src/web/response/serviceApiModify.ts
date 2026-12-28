import { removeEnvironment } from "./serviceDetails";

import type {
  ContextSystem,
  EntityLabel,
  Environment,
  EnvironmentRequest,
  EnvironmentSourceType,
  IntegrationSystem,
  MCPSystem,
  Specification,
  SpecificationGroup,
  SystemRequest,
} from "@netcracker/qip-ui";
import * as vscode from "vscode";
import { Uri, type ExtensionContext } from "vscode";
import { LabelUtils } from "../api-services/LabelUtils";
import { IntegrationSystemType } from "../api-services/servicesTypes";
import { refreshCipExplorer } from "../extension";
import { getCipDocumentSchemaType } from "../services/cipSchemas";
import { fileApi } from "./file/fileApiProvider";
import { extractFilename, FILE_EXTENSIONS } from "./file/fileExtensions";
import {
  findApiInService,
  getServiceType,
  readServiceGroups,
  requireGroup,
  serviceDirectory,
  serviceSchema,
  type ServiceDocument,
} from "./file/serviceFiles";
import { withServiceChange, writeYamlChanges } from "./file/writeYamlChanges";
import { getContextService, getMainService, getMcpService, getService } from "./serviceApiRead";
import { validateAllowedSystemProtocol } from "./serviceApiUtils";

export { deleteService,deleteSpecificationByUri,deleteSpecificationGroup,deleteSpecificationGroupByUri,deleteSpecificationModel } from "./serviceApiDelete";

function applyCommonServiceMetadata(
  service: any,
  serviceRequest: { name?: string; description?: string; labels?: EntityLabel[] },
): void {
  if (!service.content) {
    service.content = {};
  }
  if (serviceRequest.name !== undefined) {
    service.name = serviceRequest.name;
  }
  if (serviceRequest.description !== undefined && serviceRequest.description !== (service.content.description ?? "")) {
    service.content.description = serviceRequest.description;
  }
  if (serviceRequest.labels !== undefined && (serviceRequest.labels.length || service.content.labels?.length)) {
    service.content.labels = LabelUtils.fromEntityLabels(serviceRequest.labels);
  }
}

export async function updateContextService(
  serviceFileUri: Uri,
  serviceId: string,
  serviceRequest: Partial<ContextSystem>,
): Promise<ContextSystem> {
  return await withServiceChange(serviceFileUri, async () => {
    const service = await fileApi.getContextService(serviceFileUri, serviceId);
    applyCommonServiceMetadata(service, serviceRequest);

    await fileApi.writeMainService(serviceFileUri, service);
    return await getContextService(serviceFileUri, serviceId);
  });
}

export async function updateMcpService(
  serviceFileUri: Uri,
  serviceId: string,
  serviceRequest: Partial<MCPSystem>,
): Promise<MCPSystem> {
  return await withServiceChange(serviceFileUri, async () => {
    const service = await fileApi.getContextService(serviceFileUri, serviceId);
    applyCommonServiceMetadata(service, serviceRequest);

    if (serviceRequest.instructions !== undefined) {
      service.content.instructions = serviceRequest.instructions;
    }

    if (serviceRequest.identifier !== undefined) {
      service.content.identifier = serviceRequest.identifier;
    }

    await fileApi.writeMainService(serviceFileUri, service);
    return await getMcpService(serviceFileUri, serviceId);
  });
}

export async function updateService(
  serviceFileUri: Uri,
  serviceId: string,
  serviceRequest: Partial<IntegrationSystem>,
): Promise<IntegrationSystem> {
  return await withServiceChange(serviceFileUri, async () => {
    await fileApi.writeMainService(serviceFileUri, (service) => {
      if (service.id !== serviceId) {
        console.error(
          `ServiceId mismatch: expected ${serviceId}, got ${service.id}`,
        );
        throw Error("ServiceId mismatch");
      }

      applyCommonServiceMetadata(service, serviceRequest);
      if (serviceRequest.type !== undefined && serviceRequest.type !== getServiceType(service, serviceFileUri)) {
        validateAllowedSystemProtocol(serviceRequest.type, service.content.protocol);
        if (getCipDocumentSchemaType(service.$schema ?? "")?.endsWith("_SERVICE")) {
          service.$schema = serviceSchema(serviceRequest.type);
        } else {
          service.content.integrationSystemType = serviceRequest.type;
        }
      }
      // Specification import owns the stored protocol. Reads can expose a transport such as HTTP for SOAP.
      for (const field of ["extendedProtocol", "specification", "activeEnvironmentId"] as const) {
        if (serviceRequest[field] !== undefined && serviceRequest[field] !== (service.content[field] ?? "")) {
          service.content[field] = serviceRequest[field];
        }
      }
    });
    return await getService(serviceFileUri, serviceId);
  });
}

export async function createService(
  context: ExtensionContext,
  mainFolderUri: Uri,
  serviceRequest: SystemRequest,
): Promise<IntegrationSystem> {
  try {
    const serviceId = crypto.randomUUID();

    const type = serviceRequest.type || "EXTERNAL";
    const service = {
      $schema: serviceSchema(type),
      id: serviceId,
      name: serviceRequest.name,
      content: {
        description: serviceRequest.description || "",
        activeEnvironmentId: "",
        extendedProtocol: "",
        specification: "",
        environments: [],
        labels: LabelUtils.fromEntityLabels(serviceRequest.labels || []),
      },
    };

    const serviceFolderUri = await serviceDirectory(mainFolderUri, serviceId);
    const ext = FILE_EXTENSIONS;
    const serviceFileUri = vscode.Uri.joinPath(
      serviceFolderUri,
      `${serviceId}${ext.service}`,
    );
    await fileApi.writeServiceFile(serviceFileUri, service);

    return {
      id: service.id,
      name: service.name,
      description: service.content.description || "",
      activeEnvironmentId: service.content.activeEnvironmentId || "",
      type,
      internalServiceName: "",
      protocol: "",
      extendedProtocol: service.content.extendedProtocol || "",
      specification: service.content.specification || "",
      labels: LabelUtils.toEntityLabels(service.content.labels || []),
    };
  } catch (error) {
    console.error("createService: Error creating service:", error);
    throw new Error(
      `Failed to create service: ${error instanceof Error ? error.message : "Unknown error"}`,
    );
  }
}

export async function updateEnvironment(
  serviceFileUri: Uri,
  serviceId: string,
  environmentId: string,
  environmentRequest: EnvironmentRequest,
): Promise<Environment> {
  return await withServiceChange(serviceFileUri, async () => {
    let updated!: Environment;
    await fileApi.writeMainService(serviceFileUri, (service) => {
      const environments = serviceEnvironments(service, serviceId);
      const environment = environments[findEnvironmentIndex(environments, environmentId)];
      if (environmentRequest.name !== undefined) {
        environment.name = environmentRequest.name;
      }
      if (environmentRequest.address !== undefined) {
        environment.address = environmentRequest.address;
      }
      if (environmentRequest.sourceType !== undefined) {
        environment.sourceType = environmentRequest.sourceType;
      }
      if (environmentRequest.properties !== undefined) {
        environment.properties = environmentRequest.properties;
      }
      if (environmentRequest.labels !== undefined) {
        environment.labels = LabelUtils.fromEntityLabels(environmentRequest.labels);
      }
      updated = { ...environment, systemId: serviceId, labels: LabelUtils.toEntityLabels(environment.labels ?? []) };
    });
    return updated;
  });
}

export async function createEnvironment(
  serviceFileUri: Uri,
  serviceId: string,
  environmentRequest: EnvironmentRequest,
): Promise<Environment> {
  return await withServiceChange(serviceFileUri, async () => {
    const environmentId = crypto.randomUUID();
    const environment = {
      id: environmentId,
      name: environmentRequest.name,
      description: "",
      address: environmentRequest.address,
      sourceType:
        environmentRequest.sourceType || ("MANUAL" as EnvironmentSourceType),
      properties: environmentRequest.properties || {},
      labels: LabelUtils.fromEntityLabels(environmentRequest.labels || []),
    };

    await fileApi.writeMainService(serviceFileUri, (service) => {
      serviceEnvironments(service, serviceId).push(environment);
    });

    return {
      ...environment,
      systemId: serviceId,
      labels: LabelUtils.toEntityLabels(environment.labels),
    };
  });
}

export async function deleteEnvironment(
  serviceFileUri: Uri,
  serviceId: string,
  environmentId: string,
): Promise<void> {
  await withServiceChange(serviceFileUri, async () => {
    await fileApi.writeMainService(serviceFileUri, (service) => {
      if (service.id !== serviceId) {
        throw new Error("ServiceId mismatch");
      }
      if (!removeEnvironment(service.content ?? {}, environmentId, false)) {
        throw new Error("EnvironmentId not found");
      }
    });
  });
}

type StoredEnvironment = Omit<Environment, "labels" | "systemId"> & { labels?: string[] };

function serviceEnvironments(service: ServiceDocument, serviceId: string): StoredEnvironment[] {
  if (service.id !== serviceId) {
    throw new Error("ServiceId mismatch");
  }
  service.content ??= {};
  service.content.environments ??= [];
  return service.content.environments;
}

function findEnvironmentIndex(environments: StoredEnvironment[], id: string): number {
  const index = environments.findIndex((environment) => environment.id === id);
  if (index === -1) {
    throw new Error("EnvironmentId not found");
  }
  return index;
}

export async function updateApiSpecificationGroup(
  serviceFileUri: Uri,
  groupId: string,
  groupRequest: Partial<SpecificationGroup>,
): Promise<SpecificationGroup> {
  try {
    return await withServiceChange(serviceFileUri, async () => {
      const service = await getMainService(serviceFileUri);
      if (!service) {
        throw new Error("Service not found");
      }
      const groups = await readServiceGroups(serviceFileUri);
      const { uri: groupFileUri } = requireGroup(groups.files, groupId, service.id);
      let groupInfo: any;
      await writeYamlChanges(groupFileUri, (document) => {
        if (groupRequest.name !== undefined) {
          document.name = groupRequest.name;
        }
        if (groupRequest.labels !== undefined &&
            (groupRequest.labels.length || document.content?.labels?.length)) {
          document.content ??= {};
          document.content.labels = LabelUtils.fromEntityLabels(groupRequest.labels);
        }
        groupInfo = document;
      });

      return {
        ...groupInfo,
        labels: LabelUtils.toEntityLabels(groupInfo.content?.labels || []),
      } as SpecificationGroup;
    });
  } catch (error) {
    console.error("updateApiSpecificationGroup: Error:", error);
    vscode.window.showErrorMessage(
      `Failed to update API group: ${error}`,
    );
    throw error;
  }
}

export async function updateSpecificationModel(
  serviceFileUri: Uri,
  modelId: string,
  modelRequest: Partial<Specification>,
): Promise<Specification> {
  try {
    return await withServiceChange(serviceFileUri, async () => {
      const { specificationFile, version } = await findSpecificationFileById(serviceFileUri, modelId);
      const specificationFileUri = Uri.joinPath(serviceFileUri, "..", specificationFile);
      let specificationInfo: ServiceDocument | undefined;
      await writeYamlChanges(specificationFileUri, (document: ServiceDocument) => {
        if (modelRequest.name !== undefined) {
          document.name = modelRequest.name;
        }
        const content = document.content ??= {};
        if (modelRequest.description !== undefined &&
            modelRequest.description !== (content.description ?? document.description ?? "")) {
          if (content.description === undefined && document.description !== undefined) {
            document.description = modelRequest.description;
          } else {
            content.description = modelRequest.description;
          }
        }
        if (modelRequest.labels !== undefined && (modelRequest.labels.length || content.labels?.length)) {
          content.labels = LabelUtils.fromEntityLabels(modelRequest.labels);
        }
        if (modelRequest.version !== undefined && modelRequest.version !== (version ?? "")) {
          content.version = modelRequest.version;
        }
        if (modelRequest.deprecated !== undefined && modelRequest.deprecated !== (content.deprecated ?? false)) {
          content.deprecated = modelRequest.deprecated;
        }
        specificationInfo = document;
      });

      return {
        ...specificationInfo,
        labels: LabelUtils.toEntityLabels(
          specificationInfo?.content?.labels || [],
        ),
      } as unknown as Specification;
    });
  } catch (error) {
    console.error("updateSpecificationModel: Error:", error);
    vscode.window.showErrorMessage(`Failed to update API version: ${error}`);
    throw error;
  }
}

export async function deprecateModel(
  serviceFileUri: Uri,
  modelId: string,
): Promise<Specification> {
  try {
    const specificationInfo = await withServiceChange(serviceFileUri, async () => {
      const { specificationFile } = await findSpecificationFileById(serviceFileUri, modelId);
      const specificationFileUri = Uri.joinPath(serviceFileUri, "..", specificationFile);
      let updated: ServiceDocument | undefined;
      await writeYamlChanges(specificationFileUri, (document: ServiceDocument) => {
        document.content ??= {};
        document.content.deprecated = true;
        updated = document;
      });
      return updated;
    });

    vscode.window.showInformationMessage(
      `API version "${specificationInfo?.name}" has been deprecated successfully!`,
    );

    return specificationInfo as unknown as Specification;
  } catch (error) {
    console.error("[deprecateModel] Error:", error);
    vscode.window.showErrorMessage(
      `Failed to deprecate API version: ${error}`,
    );
    throw error;
  }
}

async function findSpecificationFileById(
  serviceFileUri: Uri,
  modelId: string,
): Promise<{ specificationFile: string; specificationInfo: any; version?: string }> {
  const api = await findApiInService(serviceFileUri, modelId);
  if (!api) {
    throw new Error(`API version with id ${modelId} not found`);
  }
  return { specificationFile: extractFilename(api.uri), specificationInfo: api.document, version: api.version };
}

export async function createEmptyService() {
  try {
    const workspaceFolders = vscode.workspace.workspaceFolders;
    if (!workspaceFolders) {
      vscode.window.showErrorMessage("Open a workspace folder first");
      return;
    }

    const serviceName = await vscode.window.showInputBox({
      prompt: "Enter new service name",
      placeHolder: "My Service",
      validateInput: (value) => {
        if (!value || value.trim().length === 0) {
          return "Service name cannot be empty";
        }
        if (value.trim().length > 128) {
          return "Service name cannot be longer than 128 characters";
        }
        return null;
      },
    });

    if (!serviceName) {
      return;
    }

    const serviceType = await vscode.window.showQuickPick(
      [
        {
          label: "External",
          value: IntegrationSystemType.EXTERNAL,
          description: "External service",
        },
        {
          label: "Internal",
          value: IntegrationSystemType.INTERNAL,
          description: "Internal service",
        },
        {
          label: "Implemented",
          value: IntegrationSystemType.IMPLEMENTED,
          description: "Implemented service",
        },
      ],
      {
        placeHolder: "Select service type",
        canPickMany: false,
      },
    );

    if (!serviceType) {
      return;
    }

    const serviceDescription = await vscode.window.showInputBox({
      prompt: "Enter service description (optional)",
      placeHolder: "Description of the service",
      validateInput: (value) => {
        if (value && value.trim().length > 512) {
          return "Description cannot be longer than 512 characters";
        }
        return null;
      },
    });

    const serviceRequest: SystemRequest = {
      name: serviceName.trim(),
      description: serviceDescription?.trim() || "",
      type: serviceType.value,
      labels: [],
    };

    const service = await createService(
      {} as ExtensionContext,
      workspaceFolders[0].uri,
      serviceRequest,
    );

    refreshCipExplorer();

    vscode.window.showInformationMessage(
      `Service "${serviceName}" created successfully with type ${serviceType.label} in folder ${service.id}`,
    );
    return service;
  } catch (err) {
    vscode.window.showErrorMessage(`Failed to create service: ${err}`);
    throw err;
  }
}
