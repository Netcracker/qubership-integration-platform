import type {
  ContextSystem,
  Environment,
  EnvironmentRequest,
  EnvironmentSourceType,
  IntegrationSystem,
  MCPSystem,
  Specification,
  SpecificationGroup,
  SystemRequest,
} from "@netcracker/qip-ui";
import { IntegrationSystemType } from "../api-services/servicesTypes";
import {
  findChainsReferencingApi,
  getContextService,
  getMainService,
  getMcpService,
  getService,
} from "./serviceApiRead";
import * as vscode from "vscode";
import { type ExtensionContext, Uri } from "vscode";
import { ContentParser } from "../api-services/parsers/ContentParser";
import { extractFilename, FILE_EXTENSIONS } from "./file/fileExtensions";
import { fileApi } from "./file/fileApiProvider";
import { refreshCipExplorer } from "../extension";
import { LabelUtils } from "../api-services/LabelUtils";
import { apiSources, getServiceType, isApiFile, readServiceFiles, resourceUri, serviceDirectory, serviceSchema, type ServiceDocument } from "./file/serviceFiles";
import { writeYamlChanges } from "./file/writeYamlChanges";
import { getCipSchemaType } from "../services/cipSchemas";
import { CipFileType, validateAllowedSystemProtocol } from "./serviceApiUtils";

export async function updateContextService(
  serviceFileUri: Uri,
  serviceId: string,
  serviceRequest: Partial<ContextSystem>,
): Promise<ContextSystem> {
  const service = await fileApi.getContextService(serviceFileUri, serviceId);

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

  await writeMainService(serviceFileUri, service);
  const updatedService = await getContextService(serviceFileUri, serviceId);

  return updatedService;
}

export async function updateMcpService(
  serviceFileUri: Uri,
  serviceId: string,
  serviceRequest: Partial<MCPSystem>,
): Promise<MCPSystem> {
  const service = await fileApi.getContextService(serviceFileUri, serviceId);

  if (!service.content) {
    service.content = {};
  }

  if (serviceRequest.name !== undefined) {
    service.name = serviceRequest.name;
  }
  if (serviceRequest.description !== undefined && serviceRequest.description !== (service.content.description ?? "")) {
    service.content.description = serviceRequest.description;
  }

  if (serviceRequest.instructions !== undefined) {
    service.content.instructions = serviceRequest.instructions;
  }

  if (serviceRequest.identifier !== undefined) {
    service.content.identifier = serviceRequest.identifier;
  }

  if (serviceRequest.labels !== undefined && (serviceRequest.labels.length || service.content.labels?.length)) {
    service.content.labels = LabelUtils.fromEntityLabels(serviceRequest.labels);
  }

  await writeMainService(serviceFileUri, service);
  const updatedService = await getMcpService(serviceFileUri, serviceId);

  return updatedService;
}

export async function updateService(
  serviceFileUri: Uri,
  serviceId: string,
  serviceRequest: Partial<IntegrationSystem>,
): Promise<IntegrationSystem> {
  await fileApi.writeMainService(serviceFileUri, (service) => {
    if (service.id !== serviceId) {
      console.error(
        `ServiceId mismatch: expected ${serviceId}, got ${service.id}`,
      );
      throw Error("ServiceId mismatch");
    }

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
    if (serviceRequest.type !== undefined && serviceRequest.type !== getServiceType(service, serviceFileUri)) {
      validateAllowedSystemProtocol(serviceRequest.type, service.content.protocol);
      if (getCipSchemaType(service.$schema ?? "")?.endsWith("_SERVICE")) {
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
  const updatedService = await getService(serviceFileUri, serviceId);

  return updatedService;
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
}

export async function createEnvironment(
  serviceFileUri: Uri,
  serviceId: string,
  environmentRequest: EnvironmentRequest,
): Promise<Environment> {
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
}

export async function deleteEnvironment(
  serviceFileUri: Uri,
  serviceId: string,
  environmentId: string,
): Promise<void> {
  await fileApi.writeMainService(serviceFileUri, (service) => {
    const environments = serviceEnvironments(service, serviceId);
    environments.splice(findEnvironmentIndex(environments, environmentId), 1);

    if (service.content.activeEnvironmentId === environmentId) {
      service.content.activeEnvironmentId = "";
    }
  });
}

type StoredEnvironment = Omit<Environment, "labels" | "systemId"> & { labels?: string[] };

function serviceEnvironments(service: ServiceDocument, serviceId: string): StoredEnvironment[] {
  if (service.id !== serviceId) {
    throw new Error("ServiceId mismatch");
  }
  service.content ??= {};
  return service.content.environments ??= [];
}

function findEnvironmentIndex(environments: StoredEnvironment[], id: string): number {
  const index = environments.findIndex((environment) => environment.id === id);
  if (index === -1) {
    throw new Error("EnvironmentId not found");
  }
  return index;
}

async function writeMainService(serviceFileUri: Uri, service: any) {
  await fileApi.writeMainService(serviceFileUri, service);
}

export async function updateApiSpecificationGroup(
  serviceFileUri: Uri,
  groupId: string,
  groupRequest: Partial<SpecificationGroup>,
): Promise<SpecificationGroup> {
  try {
    const { groupFile } = await getSpecificationFilesByGroup(
      serviceFileUri,
      groupId,
    );

    const serviceFolderUri = vscode.Uri.joinPath(serviceFileUri, "..");
    const groupFileUri = vscode.Uri.joinPath(serviceFolderUri, groupFile);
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
  } catch (error) {
    console.error("updateApiSpecificationGroup: Error:", error);
    vscode.window.showErrorMessage(
      `Failed to update specification group: ${error}`,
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
  } catch (error) {
    console.error("updateSpecificationModel: Error:", error);
    vscode.window.showErrorMessage(`Failed to update specification: ${error}`);
    throw error;
  }
}

export async function deprecateModel(
  serviceFileUri: Uri,
  modelId: string,
): Promise<Specification> {
  try {
    const { specificationFile } = await findSpecificationFileById(serviceFileUri, modelId);
    const specificationFileUri = Uri.joinPath(serviceFileUri, "..", specificationFile);
    let specificationInfo: ServiceDocument | undefined;
    await writeYamlChanges(specificationFileUri, (document: ServiceDocument) => {
      document.content ??= {};
      document.content.deprecated = true;
      specificationInfo = document;
    });

    vscode.window.showInformationMessage(
      `Specification "${specificationInfo?.name}" has been deprecated successfully!`,
    );

    return specificationInfo as unknown as Specification;
  } catch (error) {
    console.error("[deprecateModel] Error:", error);
    vscode.window.showErrorMessage(
      `Failed to deprecate specification: ${error}`,
    );
    throw error;
  }
}

async function getSpecificationFilesByGroup(
  serviceFileUri: Uri,
  groupId: string,
): Promise<{
  groupFile: string;
  groupInfo: any;
  specificationFiles: string[];
  files: Awaited<ReturnType<typeof readServiceFiles>>;
}> {
  if (!(await getMainService(serviceFileUri))) {
    throw new Error("Service not found");
  }
  const files = await readServiceFiles(serviceFileUri);
  const group = files.groups.find(({ document }) => document.id === groupId);
  if (!group) {
    throw new Error(`Specification group with id ${groupId} not found`);
  }
  return {
    files,
    groupFile: extractFilename(group.uri),
    groupInfo: group.document,
    specificationFiles: files.apis.filter((api) => {
      const owners = files.owners(api);
      return owners.length === 1 && owners[0].document.id === groupId;
    }).map(({ uri }) => extractFilename(uri)),
  };
}

async function findSpecificationFileById(
  serviceFileUri: Uri,
  modelId: string,
): Promise<{ specificationFile: string; specificationInfo: any; version?: string }> {
  const files = await readServiceFiles(serviceFileUri);
  const api = files.apis.find(({ document }) => document.id === modelId);
  if (!api) {
    throw new Error(`Specification with id ${modelId} not found`);
  }
  return { specificationFile: extractFilename(api.uri), specificationInfo: api.document, version: api.version };
}

async function deleteSourceFilesFromSpecificationSources(
  serviceFileUri: Uri,
  specificationInfo: any,
  retainedPaths: ReadonlySet<string> | undefined,
): Promise<void> {
  if (!retainedPaths) {
    return;
  }
  const foldersToCheck: string[] = [];
  const sources = apiSources({ uri: serviceFileUri, document: specificationInfo });
  for (const source of sources) {
    try {
      const filePath = source.path;
      if (filePath && !retainedPaths.has(filePath)) {
        const sourceFileUri = resourceUri(serviceFileUri, filePath);

        try {
          await fileApi.validateServiceResource?.(serviceFileUri, sourceFileUri, "file");
          await fileApi.deleteFile(sourceFileUri);
          const folderPath = filePath.split("/")[0];
          if (folderPath && !foldersToCheck.includes(folderPath)) {
            foldersToCheck.push(folderPath);
          }
        } catch (error) {
          if (
            !(error instanceof Error && error.message.includes("not empty"))
          ) {
            console.error(`Error deleting source file ${source.path}:`, error);
          }
        }
      }
    } catch (error) {
      console.error(`Error processing source file ${source.path}:`, error);
    }
  }

  for (const folderName of foldersToCheck) {
    try {
      const serviceFolderUri = vscode.Uri.joinPath(serviceFileUri, "..");
      const folderUri = vscode.Uri.joinPath(
        serviceFolderUri,
        "resources",
        folderName,
      );
      await fileApi.validateServiceResource?.(serviceFileUri, folderUri, "directory");
      await fileApi.deleteFile(folderUri);
    } catch (error) {
      if (!(error instanceof Error && error.message.includes("not empty"))) {
        console.error(`Error checking folder ${folderName}:`, error);
      }
    }
  }
}

function retainedSourcePaths(
  files: Awaited<ReturnType<typeof readServiceFiles>>,
  removedFiles: string[],
): Set<string> | undefined {
  const removed = new Set(removedFiles);
  if (files.unreadableApis.some((uri) => !removed.has(extractFilename(uri)))) {
    return undefined;
  }
  return new Set(files.apis
    .filter(({ uri }) => !removed.has(extractFilename(uri)))
    .flatMap((api) => apiSources(api).map(({ path }) => path)));
}

/**
 * @public
 * Public API re-exported via `src/web/index.ts` for use in custom actions in apps based on this extension.
 * Intentionally not called by `apiRouter.ts`. Do not remove.
 */
export async function deleteSpecificationByUri(
  specificationFileUri: Uri,
): Promise<void> {
  try {
    let specificationInfo: any = null;
    try {
      specificationInfo =
        await ContentParser.parseContentFromFile(specificationFileUri);
    } catch (error) {
      console.error(
        `Error reading specification file ${specificationFileUri.path}:`,
        error,
      );
    }

    if (specificationInfo?.id) {
      if (isApiFile({ uri: specificationFileUri, document: specificationInfo })) {
        await deleteSpecificationModel(specificationFileUri, specificationInfo.id, true);
        return;
      }
      try {
        const extensions = FILE_EXTENSIONS;
        const groupId = specificationInfo.content?.parentId;

        if (!groupId) {
          throw new Error(
            `Specification ${specificationInfo.id} does not contain a parent group id`,
          );
        }

        const groupFileUri = await fileApi.findFileById(
          groupId,
          extensions.specificationGroup,
        );
        const groupInfo =
          await ContentParser.parseContentFromFile(groupFileUri);
        const serviceId = groupInfo?.content?.parentId;

        if (!serviceId) {
          throw new Error(
            `Specification group ${groupId} does not contain a parent service id`,
          );
        }

        const serviceFileUri = await fileApi.findFileById(
          serviceId,
          extensions.service,
        );
        await deleteSpecificationModel(
          serviceFileUri,
          specificationInfo.id,
          true,
        );
        return;
      } catch (error) {
        console.error(
          `Error deleting specification by id ${specificationInfo.id}:`,
          error,
        );
      }
    }

    if (specificationInfo) {
      await requireUnusedApi(undefined, undefined, [specificationInfo]);
      const files = await readServiceFiles(specificationFileUri);
      await deleteSourceFilesFromSpecificationSources(specificationFileUri, specificationInfo,
        retainedSourcePaths(files, [extractFilename(specificationFileUri)]));
    }

    await fileApi.deleteFile(specificationFileUri);
  } catch (error) {
    console.error("[deleteSpecificationByUri] Error:", error);
    throw error;
  }
}

export async function deleteSpecificationGroup(
  serviceFileUri: Uri,
  groupId: string,
  silent = false,
): Promise<void> {
  try {
    const { groupFile, groupInfo, specificationFiles, files } =
      await getSpecificationFilesByGroup(serviceFileUri, groupId);

    if (files.unreadableApis.length) {
      throw new Error(`Cannot read API version file ${files.unreadableApis[0].path}`);
    }
    const names = new Set(specificationFiles);
    const members = files.apis.filter(({ uri }) => names.has(extractFilename(uri)));
    const groupFileUri = Uri.joinPath(serviceFileUri, "..", groupFile);
    await requireUnusedApi(groupInfo.content?.parentId ?? groupInfo.parentId, groupId, members.map(({ document }) => document));
    await deleteWithRollback(groupInfo.id, async (remove) => {
      for (const { uri } of members) {
        await remove(uri);
      }
      await remove(groupFileUri);
    });

    const retainedPaths = retainedSourcePaths(files, specificationFiles);
    for (const { uri, document } of members) {
      await deleteSourceFilesFromSpecificationSources(uri, document, retainedPaths);
    }

    if (!silent) {
      vscode.window.showInformationMessage(
        `Specification group "${groupInfo.name}" has been deleted successfully!`,
      );
    }
  } catch (error) {
    console.error("deleteSpecificationGroup: Error:", error);
    if (!silent) {
      vscode.window.showErrorMessage(
        `Failed to delete specification group: ${error}`,
      );
    }
    throw error;
  }
}

/**
 * @public
 * Public API re-exported via `src/web/index.ts` for use in custom actions in apps based on this extension.
 * Intentionally not called by `apiRouter.ts`. Do not remove.
 */
export async function deleteSpecificationGroupByUri(
  specificationGroupFileUri: Uri,
): Promise<void> {
  try {
    const groupInfo =
      await ContentParser.parseContentFromFile(specificationGroupFileUri);

    if (!groupInfo?.id) {
      throw new Error(
        `Specification group file ${specificationGroupFileUri.path} does not contain an id`,
      );
    }

    const extensions = FILE_EXTENSIONS;
    const serviceId = groupInfo?.content?.parentId;

    if (!serviceId) {
      throw new Error(
        `Specification group file ${specificationGroupFileUri.path} does not contain a parent service id`,
      );
    }

    const serviceFileUri = await fileApi.findFileById(
      serviceId,
      extensions.service,
    );
    await deleteSpecificationGroup(serviceFileUri, groupInfo.id, true);
  } catch (error) {
    console.error("deleteSpecificationGroup: Error:", error);
    throw error;
  }
}

export async function deleteSpecificationModel(
  serviceFileUri: Uri,
  modelId: string,
  silent = false,
): Promise<void> {
  try {
    const { specificationFile, specificationInfo } =
      await findSpecificationFileById(serviceFileUri, modelId);

    const specificationFileUri = Uri.joinPath(serviceFileUri, "..", specificationFile);
    const files = await readServiceFiles(serviceFileUri);
    const retained = retainedSourcePaths(files, [specificationFile]);
    const api = { uri: specificationFileUri, document: specificationInfo };
    const owners = files.owners(api);
    const owner = owners[0]?.document;
    await requireUnusedApi(owner?.content.parentId ?? owner?.parentId, undefined, [specificationInfo]);
    if (!isApiFile({ uri: specificationFileUri, document: specificationInfo })) {
      await fileApi.deleteFile(specificationFileUri);
      await deleteSourceFilesFromSpecificationSources(specificationFileUri, specificationInfo, retained);
    } else {
      await deleteApiVersion(specificationFileUri, specificationInfo, files, retained);
    }

    if (!silent) {
      vscode.window.showInformationMessage(
        `Specification "${specificationInfo.name}" has been deleted successfully!`,
      );
    }
  } catch (error) {
    console.error("[deleteSpecificationModel] Error:", error);
    if (!silent) {
      vscode.window.showErrorMessage(
        `Failed to delete specification: ${error}`,
      );
    }
    throw error;
  }
}

async function requireUnusedApi(
  serviceId: string | undefined,
  groupId: string | undefined,
  versions: ServiceDocument[],
): Promise<void> {
  const operations = versions.flatMap(({ content }) =>
    (content?.operations ?? []).map(({ id }: { id: string }) => id));
  const chains = await findChainsReferencingApi(serviceId, groupId, versions.map(({ id }) => id), operations);
  if (chains.length) {
    const target = groupId ? `API group "${groupId}"` : `API version "${versions[0].id}"`;
    throw new Error(`${target} is used by chain "${chains[0].name}". Remove the chain reference before deleting it.`);
  }
}

async function deleteApiVersion(
  api: Uri,
  document: ServiceDocument,
  files: Awaited<ReturnType<typeof readServiceFiles>>,
  retained: ReadonlySet<string> | undefined,
): Promise<void> {
  const owners = files.owners({ uri: api, document });
  await deleteWithRollback(document.id, async (remove, undo) => {
    await remove(api);
    for (const { uri } of owners) {
      const original = await fileApi.readFileBytes(uri);
      if (await writeYamlChanges(uri, (group) => {
        group.content.apis = group.content.apis.filter((id: string) => id !== document.id);
      })) {
        undo.push(() => fileApi.writeFile(uri, original));
      }
    }
    if (retained) {
      const sources = new Set(apiSources({ uri: api, document }).map(({ path }) => path));
      for (const path of sources) {
        if (!retained.has(path)) {
          const resource = resourceUri(api, path);
          try {
            await fileApi.validateServiceResource?.(api, resource, "file");
            await remove(resource);
          } catch (error) {
            if (!(error instanceof Error && "code" in error && error.code === "FileNotFound")) {
              throw error;
            }
          }
        }
      }
    }
  });
}

async function deleteWithRollback(
  id: string,
  apply: (
    remove: (uri: Uri) => Promise<void>,
    undo: Array<() => Promise<void>>,
  ) => Promise<void>,
): Promise<void> {
  const undo: Array<() => Promise<void>> = [];
  const remove = async (uri: Uri) => {
    const content = await fileApi.readFileBytes(uri);
    await fileApi.deleteFile(uri);
    undo.push(() => fileApi.writeFile(uri, content));
  };
  try {
    await apply(remove, undo);
  } catch (error) {
    for (const restore of undo.reverse()) {
      try {
        await restore();
      } catch (rollbackError) {
        console.error(`Cannot restore API files for "${id}" after deletion failed`, rollbackError);
      }
    }
    throw error;
  }
}

export async function deleteService(serviceFileUri: Uri): Promise<void> {
  try {
    const fileType = await fileApi.getFileType(serviceFileUri).catch(() => CipFileType.UNKNOWN);
    if ((fileType as unknown as CipFileType) === CipFileType.SERVICE) {
      const groupFiles = await fileApi.getSpecificationGroupFiles(serviceFileUri).catch(() => [] as string[]);
      for (const groupFile of groupFiles) {
        try {
          const serviceFolderUri = vscode.Uri.joinPath(serviceFileUri, "..");
          const groupFileUri = vscode.Uri.joinPath(serviceFolderUri, groupFile);
          const groupFileContent = await ContentParser.parseContentFromFile(groupFileUri).catch(() => null);
          if (groupFileContent?.id) {
            await deleteSpecificationGroup(serviceFileUri, groupFileContent.id, true);
          }
        } catch {}
      }
    }
  } catch (e) {
    console.error("Failed to cleanup resources before deleting service", e);
  }
  const directoriesToRemove = await fileApi.getDirectoriesToRemove(serviceFileUri);
  await fileApi.deleteFile(serviceFileUri);
  for (const dirToRemove of directoriesToRemove) {
    try {
      await fileApi.deleteFile(dirToRemove);
    } catch {}
  }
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
