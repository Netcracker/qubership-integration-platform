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
import { extractFilename, FILE_EXTENSIONS, hasFileExtension } from "./file/fileExtensions";
import { fileApi, getAtomicFileWriter, getFileByteReader } from "./file/fileApiProvider";
import { refreshCipExplorer } from "../extension";
import { LabelUtils } from "../api-services/LabelUtils";
import { apiSources, findApiInService, getServiceType, isApiFile, isFileNotFound, readServiceFiles, resourceUri, serviceDirectory, serviceSchema, type ServiceDocument, type ServiceFile } from "./file/serviceFiles";
import { withServiceChange, writeYamlChanges } from "./file/writeYamlChanges";
import { getCipDocumentSchemaType } from "../services/cipSchemas";
import { CipFileType, validateAllowedSystemProtocol } from "./serviceApiUtils";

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
      const environments = serviceEnvironments(service, serviceId);
      environments.splice(findEnvironmentIndex(environments, environmentId), 1);

      if (service.content.activeEnvironmentId === environmentId) {
        service.content.activeEnvironmentId = "";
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

async function getSpecificationFilesByGroup(
  serviceFileUri: Uri,
  groupId: string,
  groupUri?: Uri,
): Promise<{
  groupFile: string;
  groupInfo: any;
  specificationFiles: string[];
  files: Awaited<ReturnType<typeof readServiceFiles>>;
}> {
  const service = await getMainService(serviceFileUri);
  if (!service) {
    throw new Error("Service not found");
  }
  const files = await readServiceFiles(serviceFileUri);
  const group = files.groups.find(({ uri, document }) =>
    document.id === groupId && (!groupUri || uri.toString() === groupUri.toString()));
  if (!group) {
    throw new Error(`API group with id ${groupId} not found`);
  }
  if (groupUri && (group.document.content.parentId ?? group.document.parentId) !== service.id) {
    throw new Error(`API group "${groupId}" no longer belongs to service "${service.id}".`);
  }
  return {
    files,
    groupFile: extractFilename(group.uri),
    groupInfo: group.document,
    specificationFiles: files.apis.filter((api) => {
      const owners = files.owners(api);
      return owners.length === 1 && owners[0].uri.toString() === group.uri.toString();
    }).map(({ uri }) => extractFilename(uri)),
  };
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

async function deleteSourceFilesFromSpecificationSources(
  serviceFileUri: Uri,
  specificationInfo: any,
  retainedPaths: ReadonlySet<string> | undefined,
): Promise<void> {
  if (!retainedPaths) {
    return;
  }
  const files = unusedSourceUris([{ uri: serviceFileUri, document: specificationInfo }], retainedPaths);
  for (const uri of files) {
    try {
      await removeSource(serviceFileUri, uri, (file) => fileApi.deleteFile(file));
    } catch (error) {
      console.error(`Cannot delete source file "${uri.path}"`, error);
    }
  }
  await pruneSourceDirectories(serviceFileUri, files);
}

function unusedSourceUris(
  versions: ServiceFile[],
  retained: ReadonlySet<string> | undefined,
): Uri[] {
  if (!retained) {
    return [];
  }
  const sources = new Set(versions.flatMap((version) => apiSources(version).map(({ path }) => path)));
  return [...sources].filter((path) => path && !retained.has(path))
    .map((path) => resourceUri(versions[0].uri, path));
}

async function removeSource(service: Uri, uri: Uri, remove: (uri: Uri) => Promise<void>): Promise<void> {
  try {
    await fileApi.validateServiceResource?.(service, uri, "file");
    await remove(uri);
  } catch (error) {
    if (!isFileNotFound(error)) {
      throw error;
    }
  }
}

async function pruneSourceDirectories(service: Uri, files: Uri[]): Promise<void> {
  const root = Uri.joinPath(service, "..", "resources");
  const directories = new Map<string, Uri>();
  for (const file of files) {
    if (!file.path.startsWith(root.path + "/")) {
      continue;
    }
    const parts = file.path.slice(root.path.length + 1).split("/");
    for (let count = 1; count < parts.length; count++) {
      const directory = Uri.joinPath(root, ...parts.slice(0, count));
      directories.set(directory.path, directory);
    }
  }
  for (const [path, directory] of [...directories].sort(([a], [b]) => b.length - a.length)) {
    try {
      await fileApi.validateServiceResource?.(service, directory, "directory");
      await fileApi.deleteFile(directory);
    } catch (error) {
      if (!(isFileNotFound(error) || (error instanceof Error && error.message.includes("not empty")))) {
        console.error(`Cannot remove source directory "${path}"`, error);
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
    const isTypedApiUri = hasFileExtension(specificationFileUri, FILE_EXTENSIONS.api);
    let specificationInfo: any = null;
    try {
      specificationInfo =
        await ContentParser.parseContentFromFile(specificationFileUri);
    } catch (error) {
      if (isTypedApiUri) {
        const detail = error instanceof Error ? error.message : String(error);
        throw new Error(
          `Cannot delete API version. Cannot read API file ${specificationFileUri.path}. ${detail}`,
        );
      }
      console.error(
        `Error reading specification file ${specificationFileUri.path}:`,
        error,
      );
    }

    if (isTypedApiUri && !specificationInfo?.id) {
      throw new Error(
        `Cannot delete API version. API file ${specificationFileUri.path} has no id.`,
      );
    }

    if (specificationInfo?.id) {
      if (isApiFile({ uri: specificationFileUri, document: specificationInfo })) {
        await deleteSpecificationModel(specificationFileUri, specificationInfo.id, true);
        return;
      }
      let serviceFileUri: Uri | undefined;
      try {
        const extensions = FILE_EXTENSIONS;
        const groupId = specificationInfo.content?.parentId;

        if (!groupId) {
          throw new Error(
            `API version ${specificationInfo.id} does not contain a parent group id`,
          );
        }

        let groupFileUri: Uri;
        try {
          groupFileUri = await fileApi.findFileById(
            groupId,
            extensions.specificationGroup,
          );
        } catch {
          groupFileUri = await fileApi.findFileById(
            groupId,
            extensions.apiGroup,
          );
        }
        const groupInfo =
          await ContentParser.parseContentFromFile(groupFileUri);
        const serviceId = groupInfo?.content?.parentId;

        if (!serviceId) {
          throw new Error(
            `API group ${groupId} does not contain a parent service id`,
          );
        }

        serviceFileUri = await fileApi.findFileById(
          serviceId,
          extensions.service,
        );
      } catch (error) {
        console.error(
          `Error deleting specification by id ${specificationInfo.id}:`,
          error,
        );
      }

      if (serviceFileUri) {
        await deleteSpecificationModel(
          serviceFileUri,
          specificationInfo.id,
          true,
        );
        return;
      }
    }

    await withServiceChange(specificationFileUri, async () => {
      if (specificationInfo) {
        await requireUnusedApi(undefined, undefined, [specificationInfo]);
        const files = await readServiceFiles(specificationFileUri);
        const removedName = extractFilename(specificationFileUri);
        requireReadableOwnership(
          {
            ...files,
            unreadableApis: files.unreadableApis.filter(
              (uri) => extractFilename(uri) !== removedName,
            ),
          },
          `delete specification "${specificationInfo.id ?? removedName}"`,
        );
        await deleteSourceFilesFromSpecificationSources(
          specificationFileUri,
          specificationInfo,
          retainedSourcePaths(files, [removedName]),
        );
      }

      await fileApi.deleteFile(specificationFileUri);
    });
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
  await withServiceChange(serviceFileUri, () => deleteSpecificationGroupInService(serviceFileUri, groupId, silent));
}

async function deleteSpecificationGroupInService(
  serviceFileUri: Uri,
  groupId: string,
  silent = false,
  selectedGroupUri?: Uri,
): Promise<void> {
  try {
    const { groupFile, groupInfo, specificationFiles, files } =
      await getSpecificationFilesByGroup(serviceFileUri, groupId, selectedGroupUri);

    const checkAllGroups = hasFileExtension(groupFile, FILE_EXTENSIONS.apiGroup) || files.apis.some(isApiFile);
    requireReadableOwnership(files, `delete API group "${groupInfo.name}"`, checkAllGroups);
    const names = new Set(specificationFiles);
    const members = files.apis.filter(({ uri }) => names.has(extractFilename(uri)));
    const groupFileUri = Uri.joinPath(serviceFileUri, "..", groupFile);
    await requireUnusedApi(groupInfo.content?.parentId ?? groupInfo.parentId, groupId, members.map(({ document }) => document));
    const sources = unusedSourceUris(members, retainedSourcePaths(files, specificationFiles));
    const typed = hasFileExtension(groupFile, FILE_EXTENSIONS.apiGroup) ||
      getCipDocumentSchemaType(groupInfo.$schema ?? "") === "API_GROUP" ||
      members.some(isApiFile);
    await deleteWithRollback(`delete API group "${groupInfo.name}"`, sources, async (remove) => {
      for (const { uri } of members) {
        await remove(uri);
      }
      await remove(groupFileUri);
      for (const uri of sources) {
        await removeSource(serviceFileUri, uri, remove);
      }
    }, !typed);
    await pruneSourceDirectories(serviceFileUri, sources);

    if (!silent) {
      vscode.window.showInformationMessage(
        `API group "${groupInfo.name}" has been deleted successfully!`,
      );
    }
  } catch (error) {
    console.error("deleteSpecificationGroup: Error:", error);
    if (!silent) {
      vscode.window.showErrorMessage(
        `Failed to delete API group: ${error}`,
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
        `API group file ${specificationGroupFileUri.path} does not contain an id`,
      );
    }

    const serviceId = groupInfo?.content?.parentId ?? groupInfo?.parentId;

    if (!serviceId) {
      throw new Error(
        `API group file ${specificationGroupFileUri.path} does not contain a parent service id`,
      );
    }

    const directory = Uri.joinPath(specificationGroupFileUri, "..");
    let serviceFileUri: Uri | undefined;
    if (fileApi.findServiceFileInDirectory) {
      serviceFileUri = await fileApi.findServiceFileInDirectory(directory, serviceId);
    } else {
      let lookupError: unknown;
      try {
        serviceFileUri = await fileApi.findFileById(serviceId, FILE_EXTENSIONS.service);
      } catch (error) {
        lookupError = error;
      }
      if (!serviceFileUri || Uri.joinPath(serviceFileUri, "..").toString() !== directory.toString()) {
        serviceFileUri = (await fileApi.findFiles(FILE_EXTENSIONS.service, (document) => document?.id === serviceId, true))
          .find((uri) => Uri.joinPath(uri, "..").toString() === directory.toString());
        if (!serviceFileUri && lookupError) {
          throw lookupError;
        }
      }
    }
    if (!serviceFileUri || Uri.joinPath(serviceFileUri, "..").toString() !== directory.toString()) {
      throw new Error(`Cannot find service "${serviceId}" beside API group "${extractFilename(specificationGroupFileUri)}".`);
    }
    const owner = serviceFileUri;
    await withServiceChange(owner, () => deleteSpecificationGroupInService(owner, groupInfo.id, true, specificationGroupFileUri));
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
  await withServiceChange(serviceFileUri, () => deleteSpecificationModelInService(serviceFileUri, modelId, silent));
}

async function deleteSpecificationModelInService(
  serviceFileUri: Uri,
  modelId: string,
  silent = false,
): Promise<void> {
  try {
    const files = await readServiceFiles(serviceFileUri);
    requireReadableOwnership(files, `delete API version "${modelId}"`);
    const match = files.apis.find(({ document }) => document.id === modelId);
    if (!match) {
      throw new Error(`API version with id ${modelId} not found`);
    }
    const { document: specificationInfo, uri: specificationFileUri } = match;
    const retained = retainedSourcePaths(files, [extractFilename(specificationFileUri)]);
    const api = match;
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
        `API version "${specificationInfo.name}" has been deleted successfully!`,
      );
    }
  } catch (error) {
    if (!silent) {
      console.error("[deleteSpecificationModel] Error:", error);
      vscode.window.showErrorMessage(
        `Failed to delete API version: ${error}`,
      );
    }
    throw error;
  }
}

function requireReadableOwnership(
  files: Awaited<ReturnType<typeof readServiceFiles>>,
  action: string,
  checkGroups = true,
) {
  const group = checkGroups ? files.unreadableGroups[0] : undefined;
  const uri = group ?? files.unreadableApis[0];
  if (uri) {
    const kind = group ? "group" : "version";
    const cause = files.readErrors.get(uri.toString());
    const detail = cause instanceof Error ? cause.message : String(cause);
    throw new Error(`Cannot ${action}. Cannot read API ${kind} file ${uri.path}. ${detail}`);
  }
}

async function requireUnusedApi(
  serviceId: string | undefined,
  groupId: string | undefined,
  versions: ServiceDocument[],
): Promise<void> {
  const chains = await findChainsReferencingApi(
    serviceId, groupId ? [groupId] : [], versions.map(({ id }) => id), operationIdsOf(versions),
  );
  if (chains.length) {
    const target = groupId ? `API group "${groupId}"` : `API version "${versions[0].id}"`;
    throw new Error(`${target} is used by chain "${chains[0].name}" (ID ${chains[0].id}). Remove that reference from the chain before deleting the API.`);
  }
}

function operationIdsOf(versions: ServiceDocument[]): string[] {
  return versions.flatMap(({ content }) =>
    (content?.operations ?? []).map(({ id }: { id: string }) => id));
}

async function deleteApiVersion(
  api: Uri,
  document: ServiceDocument,
  files: Awaited<ReturnType<typeof readServiceFiles>>,
  retained: ReadonlySet<string> | undefined,
): Promise<void> {
  const owners = files.owners({ uri: api, document });
  const sources = unusedSourceUris([{ uri: api, document }], retained);
  await deleteWithRollback(`delete API version "${document.id}"`, sources, async (remove, undo) => {
    await remove(api);
    for (const uri of sources) {
      await removeSource(api, uri, remove);
    }
    const writer = getAtomicFileWriter();
    for (const { uri } of owners) {
      let position = -1;
      const replace = writer ?? fileApi.writeFile;
      const restoreMembership = async () => {
        await writeYamlChanges(uri, (group) => {
          if (!group.content.apis.includes(document.id)) {
            group.content.apis.splice(position, 0, document.id);
          }
        }, { readFileContent: fileApi.readFileContent, readFileBytes: fileApi.readFileBytes, writeFile: replace });
      };
      await writeYamlChanges(uri, (group) => {
        position = group.content.apis.indexOf(document.id);
        group.content.apis = group.content.apis.filter((id: string) => id !== document.id);
      }, {
        readFileContent: fileApi.readFileContent,
        readFileBytes: fileApi.readFileBytes,
        writeFile: async (target, updated) => {
          const original = await fileApi.readFileBytes(target);
          let written = false;
          undo.push({ uri, restore: async () => {
            const current = await fileApi.readFileBytes(target);
            if (sameBytes(current, original)) {
              return;
            }
            if (sameBytes(current, updated) || (!writer && !written)) {
              await replace(target, original);
            } else {
              await restoreMembership();
            }
          } });
          await replace(target, updated);
          written = true;
        },
      });
    }
  });
  await pruneSourceDirectories(api, sources);
}

function sameBytes(first: Uint8Array, second: Uint8Array): boolean {
  return first.length === second.length && first.every((byte, index) => byte === second[index]);
}

type DeletedFile = { uri: Uri; restore: () => Promise<void> };

async function deleteWithRollback(
  action: string,
  sources: Uri[],
  apply: (remove: (uri: Uri) => Promise<void>, undo: DeletedFile[]) => Promise<void>,
  historical = false,
): Promise<void> {
  const readBytes = getFileByteReader();
  if (sources.length > 0 && !readBytes) {
    if (historical) {
      await apply(fileApi.deleteFile, []);
      return;
    }
    throw new Error(
      `Cannot ${action} because this file provider cannot back up "${extractFilename(sources[0])}". Use a provider that supports reading the original file bytes.`,
    );
  }
  const undo: DeletedFile[] = [];
  const remove = async (uri: Uri) => {
    const content = await (readBytes ?? fileApi.readFileBytes)(uri);
    await fileApi.deleteFile(uri);
    undo.push({ uri, restore: () => fileApi.writeFile(uri, content) });
  };
  try {
    await apply(remove, undo);
  } catch (error) {
    const unrestored: string[] = [];
    for (const { uri, restore } of undo.reverse()) {
      try {
        await restore();
      } catch (rollbackError) {
        unrestored.push(uri.path);
        console.error(`Cannot restore "${uri.path}" after deletion failed`, rollbackError);
      }
    }
    if (unrestored.length) {
      const reason = error instanceof Error ? error.message : String(error);
      throw new Error(`${reason}. Restore ${unrestored.join(", ")} from source control or a backup before retrying.`);
    }
    throw error;
  }
}

export async function deleteService(serviceFileUri: Uri): Promise<void> {
  await withServiceChange(serviceFileUri, () => deleteServiceInService(serviceFileUri));
}

async function deleteServiceInService(serviceFileUri: Uri): Promise<void> {
  const fileType = await fileApi.getFileType(serviceFileUri);
  const regularService = fileType === CipFileType.SERVICE ||
    (fileType === CipFileType.UNKNOWN && hasFileExtension(serviceFileUri, FILE_EXTENSIONS.service));
  if (!regularService && fileType !== CipFileType.CONTEXT_SERVICE && fileType !== CipFileType.MCP_SERVICE) {
    throw new Error(`Cannot identify the service file "${serviceFileUri.path}". Check that the file is available and retry.`);
  }
  const directoriesToRemove = await fileApi.getDirectoriesToRemove(serviceFileUri);
  if (regularService) {
    const service = await getMainService(serviceFileUri);
    const files = await readServiceFiles(serviceFileUri);
    requireReadableOwnership(files, `delete service "${service.name}"`);
    const groups = files.groups.filter(({ document }) =>
      (document.content.parentId ?? document.parentId) === service.id);
    const groupIds = new Set(groups.map(({ document }) => document.id));
    const versions = files.apis.filter((api) => {
      const owners = files.owners(api);
      return owners.length > 0 && owners.every(({ document }) => groupIds.has(document.id));
    });
    const documents = versions.map(({ document }) => document);
    const chains = await findChainsReferencingApi(
      service.id, groupIds, documents.map(({ id }) => id), operationIdsOf(documents), true,
    );
    if (chains.length) {
      throw new Error(`Service "${service.name}" is used by chain "${chains[0].name}" (ID ${chains[0].id}). Remove that reference before deleting the service.`);
    }
    const sources = unusedSourceUris(versions, retainedSourcePaths(files, versions.map(({ uri }) => extractFilename(uri))));
    await deleteWithRollback(`delete service "${service.name}"`, sources, async (remove) => {
      for (const { uri } of [...versions, ...groups]) {
        await remove(uri);
      }
      for (const uri of sources) {
        await removeSource(serviceFileUri, uri, remove);
      }
      await remove(serviceFileUri);
    }, !versions.some(isApiFile) && groups.every(({ uri, document }) =>
      !hasFileExtension(uri, FILE_EXTENSIONS.apiGroup) && getCipDocumentSchemaType(document.$schema ?? "") !== "API_GROUP"));
    await pruneSourceDirectories(serviceFileUri, sources);
  } else {
    await fileApi.deleteFile(serviceFileUri);
  }
  for (const directory of directoriesToRemove) {
    try {
      await fileApi.deleteFile(directory);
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
