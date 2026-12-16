import * as vscode from "vscode";
import { Uri } from "vscode";
import { ContentParser } from "../api-services/parsers/ContentParser";
import { getCipDocumentSchemaType } from "../services/cipSchemas";
import { fileApi, getAtomicFileWriter, getFileByteReader } from "./file/fileApiProvider";
import { extractFilename, FILE_EXTENSIONS, hasFileExtension } from "./file/fileExtensions";
import { readBytesIfPresent, recordFileReplacement } from "./file/fileRollback";
import {
  apiParentMismatch,
  apiSources,
  findServiceFileBeside,
  groupServiceId,
  isApiFile,
  isFileNotFound,
  readServiceFiles,
  readServiceGroups,
  requireGroup,
  resourceUri,
  type ServiceDocument,
  type ServiceFile,
} from "./file/serviceFiles";
import { withServiceChange, writeYamlChanges } from "./file/writeYamlChanges";
import { findChainsReferencingApi, getMainService } from "./serviceApiRead";
import { CipFileType } from "./serviceApiUtils";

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

function unusedSourceUris(versions: ServiceFile[], retained: ReadonlySet<string> | undefined): Uri[] {
  if (!retained) {
    return [];
  }
  const sources = new Set(versions.flatMap((version) => apiSources(version).map(({ path }) => path)));
  return [...sources]
    .filter((path) => path && !retained.has(path))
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
  return new Set(
    files.apis
      .filter(({ uri }) => !removed.has(extractFilename(uri)))
      .flatMap((api) => apiSources(api).map(({ path }) => path)),
  );
}

/**
 * @public
 * Public API re-exported via `src/web/index.ts` for use in custom actions in apps based on this extension.
 * Intentionally not called by `apiRouter.ts`. Do not remove.
 */
export async function deleteSpecificationByUri(specificationFileUri: Uri): Promise<void> {
  try {
    const isTypedApiUri = hasFileExtension(specificationFileUri, FILE_EXTENSIONS.api);
    let specificationInfo: any = null;
    try {
      specificationInfo = await ContentParser.parseContentFromFile(specificationFileUri);
    } catch (error) {
      if (isTypedApiUri) {
        const detail = error instanceof Error ? error.message : String(error);
        throw new Error(
          `Cannot delete API version. Cannot read API file ${specificationFileUri.path}. ${detail}`,
        );
      }
      console.error(`Error reading specification file ${specificationFileUri.path}:`, error);
    }

    if (isTypedApiUri && !specificationInfo?.id) {
      throw new Error(`Cannot delete API version. API file ${specificationFileUri.path} has no id.`);
    }

    if (specificationInfo?.id) {
      if (isApiFile({ uri: specificationFileUri, document: specificationInfo })) {
        await withServiceChange(specificationFileUri, () =>
          deleteSpecificationModelInService(
            specificationFileUri,
            specificationInfo.id,
            true,
            specificationFileUri,
          ),
        );
        return;
      }

      const groupId = specificationInfo.content?.parentId ?? specificationInfo.parentId;
      if (groupId) {
        const { files: groups } = await readServiceGroups(specificationFileUri);
        const owner = groups.find(({ document }) => document.id === groupId);
        const serviceId = owner && groupServiceId(owner.document);
        const service = serviceId ? await findServiceFileBeside(specificationFileUri, serviceId) : undefined;
        if (service) {
          await withServiceChange(service, () =>
            deleteSpecificationModelInService(
              service,
              specificationInfo.id,
              true,
              specificationFileUri,
              groupId,
            ),
          );
          return;
        }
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
            unreadableApis: files.unreadableApis.filter((uri) => extractFilename(uri) !== removedName),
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
  await withServiceChange(serviceFileUri, () =>
    deleteSpecificationGroupInService(serviceFileUri, groupId, silent),
  );
}

async function deleteSpecificationGroupInService(
  serviceFileUri: Uri,
  groupId: string,
  silent = false,
  selectedGroupUri?: Uri,
): Promise<void> {
  try {
    const service = await getMainService(serviceFileUri);
    if (!service) {
      throw new Error("Service not found");
    }
    const files = await readServiceFiles(serviceFileUri);
    const { uri: groupFileUri, document: groupInfo } = requireGroup(
      files.groups,
      groupId,
      service.id,
      selectedGroupUri,
    );
    const groupFile = extractFilename(groupFileUri);
    const checkAllGroups =
      hasFileExtension(groupFile, FILE_EXTENSIONS.apiGroup) || files.apis.some(isApiFile);
    requireReadableOwnership(files, `delete API group "${groupInfo.name}"`, checkAllGroups);
    const members = files.apis.filter((api) => {
      const owners = files.owners(api);
      return owners.length === 1 && owners[0].uri.toString() === groupFileUri.toString();
    });
    const specificationFiles = members.map(({ uri }) => extractFilename(uri));
    await requireUnusedApi(
      groupServiceId(groupInfo),
      groupId,
      members.map(({ document }) => document),
      serviceFileUri,
    );
    const sources = unusedSourceUris(members, retainedSourcePaths(files, specificationFiles));
    const typed =
      hasFileExtension(groupFile, FILE_EXTENSIONS.apiGroup) ||
      getCipDocumentSchemaType(groupInfo.$schema ?? "") === "API_GROUP" ||
      members.some(isApiFile);
    await deleteWithRollback(
      `delete API group "${groupInfo.name}"`,
      sources,
      async (remove) => {
        for (const { uri } of members) {
          await remove(uri);
        }
        await remove(groupFileUri);
        for (const uri of sources) {
          await removeSource(serviceFileUri, uri, remove);
        }
      },
      !typed,
    );
    await pruneSourceDirectories(serviceFileUri, sources);

    if (!silent) {
      vscode.window.showInformationMessage(`API group "${groupInfo.name}" has been deleted successfully!`);
    }
  } catch (error) {
    console.error("deleteSpecificationGroup: Error:", error);
    if (!silent) {
      vscode.window.showErrorMessage(`Failed to delete API group: ${error}`);
    }
    throw error;
  }
}

/**
 * @public
 * Public API re-exported via `src/web/index.ts` for use in custom actions in apps based on this extension.
 * Intentionally not called by `apiRouter.ts`. Do not remove.
 */
export async function deleteSpecificationGroupByUri(specificationGroupFileUri: Uri): Promise<void> {
  try {
    const groupInfo = await ContentParser.parseContentFromFile(specificationGroupFileUri);

    if (!groupInfo?.id) {
      throw new Error(`API group file ${specificationGroupFileUri.path} does not contain an id`);
    }

    const serviceId = groupInfo?.content?.parentId ?? groupInfo?.parentId;

    if (!serviceId) {
      throw new Error(
        `API group file ${specificationGroupFileUri.path} does not contain a parent service id`,
      );
    }

    const serviceFileUri = await findServiceFileBeside(specificationGroupFileUri, serviceId);
    if (!serviceFileUri) {
      throw new Error(
        `Cannot find service "${serviceId}" beside API group "${extractFilename(specificationGroupFileUri)}".`,
      );
    }
    const owner = serviceFileUri;
    await withServiceChange(owner, () =>
      deleteSpecificationGroupInService(owner, groupInfo.id, true, specificationGroupFileUri),
    );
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
  await withServiceChange(serviceFileUri, () =>
    deleteSpecificationModelInService(serviceFileUri, modelId, silent),
  );
}

async function deleteSpecificationModelInService(
  serviceFileUri: Uri,
  modelId: string,
  silent = false,
  selectedUri?: Uri,
  selectedGroupId?: string,
): Promise<void> {
  try {
    const files = await readServiceFiles(serviceFileUri);
    requireReadableOwnership(files, `delete API version "${modelId}"`);
    const match = files.apis.find(
      ({ uri, document }) =>
        document.id === modelId && (!selectedUri || uri.toString() === selectedUri.toString()),
    );
    if (!match) {
      throw new Error(`API version with id ${modelId} not found`);
    }
    const { document: specificationInfo, uri: specificationFileUri } = match;
    const retained = retainedSourcePaths(files, [extractFilename(specificationFileUri)]);
    const api = match;
    const owners = files.owners(api);
    const owner = owners[0]?.document;
    if (selectedGroupId && (owners.length !== 1 || owner?.id !== selectedGroupId)) {
      throw new Error(`API version "${modelId}" no longer belongs to group "${selectedGroupId}".`);
    }
    const serviceId = owner && groupServiceId(owner);
    if (owner && isApiFile(api)) {
      const problem = apiParentMismatch(specificationInfo, owner.id);
      if (problem) {
        throw new Error(problem);
      }
    }
    await requireUnusedApi(serviceId, undefined, [specificationInfo], serviceFileUri);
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
      vscode.window.showErrorMessage(`Failed to delete API version: ${error}`);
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
  serviceFile?: Uri,
): Promise<void> {
  const chains = await findChainsReferencingApi(
    serviceId,
    groupId ? [groupId] : [],
    versions.map(({ id }) => id),
    operationIdsOf(versions),
    false,
    serviceFile,
  );
  if (chains.length) {
    const target = groupId ? `API group "${groupId}"` : `API version "${versions[0].id}"`;
    throw new Error(
      `${target} is used by chain "${chains[0].name}" (ID ${chains[0].id}). Remove that reference from the chain before deleting the API.`,
    );
  }
}

function operationIdsOf(versions: ServiceDocument[]): string[] {
  return versions.flatMap(({ content }) => (content?.operations ?? []).map(({ id }: { id: string }) => id));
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
        await writeYamlChanges(
          uri,
          (group) => {
            if (!group.content.apis.includes(document.id)) {
              group.content.apis.splice(position, 0, document.id);
            }
          },
          {
            readFileContent: fileApi.readFileContent,
            readFileBytes: fileApi.readFileBytes,
            writeFile: replace,
          },
        );
      };
      await writeYamlChanges(
        uri,
        (group) => {
          position = group.content.apis.indexOf(document.id);
          group.content.apis = group.content.apis.filter((id: string) => id !== document.id);
        },
        {
          readFileContent: fileApi.readFileContent,
          readFileBytes: fileApi.readFileBytes,
          writeFile: recordFileReplacement((uri, restore) => undo.push({ uri, restore }), restoreMembership),
        },
      );
    }
  });
  await pruneSourceDirectories(api, sources);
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
    undo.push({
      uri,
      restore: async () => {
        if (!(await readBytesIfPresent(uri))) {
          const writer = getAtomicFileWriter();
          if (writer) {
            await writer(uri, content, false);
          } else {
            await fileApi.writeFile(uri, content);
          }
        }
      },
    });
    await fileApi.deleteFile(uri);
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
      throw new Error(
        `${reason}. Restore ${unrestored.join(", ")} from source control or a backup before retrying.`,
      );
    }
    throw error;
  }
}

export async function deleteService(serviceFileUri: Uri): Promise<void> {
  await withServiceChange(serviceFileUri, () => deleteServiceInService(serviceFileUri));
}

async function deleteServiceInService(serviceFileUri: Uri): Promise<void> {
  const fileType = await fileApi.getFileType(serviceFileUri);
  const regularService =
    fileType === CipFileType.SERVICE ||
    (fileType === CipFileType.UNKNOWN && hasFileExtension(serviceFileUri, FILE_EXTENSIONS.service));
  if (!regularService && fileType !== CipFileType.CONTEXT_SERVICE && fileType !== CipFileType.MCP_SERVICE) {
    throw new Error(
      `Cannot identify the service file "${serviceFileUri.path}". Check that the file is available and retry.`,
    );
  }
  const directoriesToRemove = await fileApi.getDirectoriesToRemove(serviceFileUri);
  if (regularService) {
    const service = await getMainService(serviceFileUri);
    const files = await readServiceFiles(serviceFileUri);
    requireReadableOwnership(files, `delete service "${service.name}"`);
    const groups = files.groups.filter(
      ({ document }) => (document.content.parentId ?? document.parentId) === service.id,
    );
    const groupIds = new Set(groups.map(({ document }) => document.id));
    const versions = files.apis.filter((api) => {
      const owners = files.owners(api);
      return owners.length > 0 && owners.every(({ document }) => groupIds.has(document.id));
    });
    const documents = versions.map(({ document }) => document);
    const chains = await findChainsReferencingApi(
      service.id,
      groupIds,
      documents.map(({ id }) => id),
      operationIdsOf(documents),
      true,
      serviceFileUri,
    );
    if (chains.length) {
      throw new Error(
        `Service "${service.name}" is used by chain "${chains[0].name}" (ID ${chains[0].id}). Remove that reference before deleting the service.`,
      );
    }
    const sources = unusedSourceUris(
      versions,
      retainedSourcePaths(
        files,
        versions.map(({ uri }) => extractFilename(uri)),
      ),
    );
    await deleteWithRollback(
      `delete service "${service.name}"`,
      sources,
      async (remove) => {
        for (const { uri } of [...versions, ...groups]) {
          await remove(uri);
        }
        for (const uri of sources) {
          await removeSource(serviceFileUri, uri, remove);
        }
        await remove(serviceFileUri);
      },
      !versions.some(isApiFile) &&
        groups.every(
          ({ uri, document }) =>
            !hasFileExtension(uri, FILE_EXTENSIONS.apiGroup) &&
            getCipDocumentSchemaType(document.$schema ?? "") !== "API_GROUP",
        ),
    );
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
