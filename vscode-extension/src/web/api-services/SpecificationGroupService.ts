import { Uri, workspace } from "vscode";
import { stringify } from "yaml";
import type { IntegrationSystem, SpecificationGroup } from "@netcracker/qip-ui";
import { fileApi, getAtomicFileWriter } from "../response/file/fileApiProvider";
import {
  findServiceGroupInDirectory,
  groupServiceId,
  isApiFile,
  isFileNotFound,
  isMissingService,
  readServiceFiles,
  readServiceGroups,
  serviceOperationFiles,
  type ServiceFile,
} from "../response/file/serviceFiles";
import { writeYamlChanges } from "../response/file/writeYamlChanges";
import { readBytesIfPresent, recordFileReplacement, removeCreatedFile } from "../response/file/fileRollback";
import { LabelUtils } from "./LabelUtils";
import {
  extractFilename,
  FILE_EXTENSIONS,
  hasFileExtension,
} from "../response/file/fileExtensions";
import { CIP_DOCUMENT_SCHEMA_URLS, getCipDocumentSchemaType } from "../services/cipSchemas";

export type ApiFormat = "legacy" | "api";

function isLegacyGroup(group: ServiceFile): boolean {
  return getCipDocumentSchemaType(group.document.$schema ?? "") !== "API_GROUP"
    && !hasFileExtension(group.uri, FILE_EXTENSIONS.apiGroup);
}

function configuredFormat(resource: Uri): ApiFormat | undefined {
  const setting = workspace.getConfiguration("cipExtension", resource).get<string>("apiFormat", "auto");
  return setting === "legacy" || setting === "api" ? setting : undefined;
}

function automaticFormat(owned: ServiceFile[], groupId?: string): ApiFormat {
  if (groupId !== undefined) {
    const group = owned.find(({ document }) => document.id === groupId);
    return group && isLegacyGroup(group) ? "legacy" : "api";
  }
  const legacyOnly = owned.length > 0
    && owned.every((group) => isLegacyGroup(group) && !group.document.content.apis?.length);
  return legacyOnly ? "legacy" : "api";
}

async function existingApiLinks(resource: Uri, group: SpecificationGroup): Promise<string[]> {
  const service = hasFileExtension(resource, FILE_EXTENSIONS.service)
    ? resource
    : Uri.joinPath(resource, `service${FILE_EXTENSIONS.service}`);
  const links = new Set(group.specifications.map(({ id }) => id));
  // Legacy versions already point to their group. API files need a link from the group.
  for await (const version of serviceOperationFiles(service)) {
    if (!isApiFile(version) && groupServiceId(version.document) === group.id) {
      links.delete(version.document.id);
    }
  }
  return [...links];
}

export function versionExtension(format: ApiFormat) {
  return format === "legacy" ? FILE_EXTENSIONS.specification : FILE_EXTENSIONS.api;
}

function prepareGroupWrite(uri: Uri, document: object) {
  const writer = getAtomicFileWriter();
  const bytes = writer ? new TextEncoder().encode(stringify(document)) : undefined;
  return {
    bytes,
    write: () => writer && bytes ? writer(uri, bytes, false) : fileApi.writeServiceFile(uri, document),
  };
}

function groupExtension(format: ApiFormat) {
  return format === "legacy" ? FILE_EXTENSIONS.specificationGroup : FILE_EXTENSIONS.apiGroup;
}

export class SpecificationGroupService {
  constructor(private readonly serviceFile?: Uri) {}

  private async serviceFileFor(systemId: string): Promise<Uri> {
    if (this.serviceFile) {
      if (hasFileExtension(this.serviceFile, FILE_EXTENSIONS.service)) {
        if ((await fileApi.parseFile(this.serviceFile))?.id === systemId) {
          return this.serviceFile;
        }
      } else {
        const service = await fileApi.findServiceFileInDirectory?.(
          this.serviceFile,
          systemId,
        );
        if (service) {
          return service;
        }
      }
    }
    return await fileApi.findFileById(systemId, FILE_EXTENSIONS.service);
  }

  async getSpecificationGroupById(
    groupId: string,
    systemId: string,
  ): Promise<SpecificationGroup | null> {
    const group = await this.locateGroup(systemId, groupId)
      .then(({ group }) => group)
      .catch((error: unknown) => {
        if (!isMissingService(error)) {
          throw error;
        }
        return undefined;
      });
    return group
      ? {
          id: group.document.id,
          name: group.document.name,
          systemId,
          specifications: [],
          synchronization: group.document.content.synchronization ?? false,
        }
      : null;
  }

  async createSpecificationGroup(
    system: IntegrationSystem,
    name: string,
    protocol?: string,
  ): Promise<SpecificationGroup> {
    if (protocol) {
      system.protocol = protocol;
    }
    return {
      id: `${system.id}-${name}`,
      name,
      systemId: system.id,
      specifications: [],
      synchronization: false,
    };
  }

  private newImportGroup(
    systemId: string,
    name: string,
    groups: ServiceFile[],
    format: ApiFormat,
  ): SpecificationGroup {
    if (groups.some(({ document }) => groupServiceId(document) === systemId && document.name === name)) {
      throw new Error(`API group "${name}" already exists. Open that group and choose Add API Version.`);
    }
    const ids = new Set(groups.map(({ document }) => document.id));
    const names = new Set(groups.map(({ uri }) => extractFilename(uri)));
    return {
      id: availableId(
        `${systemId}-${name}`,
        (id) => ids.has(id) || names.has(`${fileSafeId(id)}${groupExtension(format)}`),
      ),
      name,
      systemId,
      specifications: [],
      synchronization: false,
    };
  }

  async readImportTarget(systemId: string, target: SpecificationGroup | string) {
    const files = await readServiceFiles(await this.serviceFileFor(systemId));
    const owned = files.groups.filter(({ document }) => groupServiceId(document) === systemId);
    const format = configuredFormat(files.serviceFile)
      ?? automaticFormat(owned, typeof target === "string" ? undefined : target.id);
    const group = typeof target === "string"
      ? this.newImportGroup(systemId, target, files.groups, format)
      : target;
    return { group, files, format };
  }

  prepareVersionImport(
    group: SpecificationGroup,
    files: Awaited<ReturnType<typeof readServiceFiles>>,
    format: ApiFormat = "api",
  ): {
    nextAutomaticVersion: () => string;
    resolveApiId: (version: string, candidateId: string) => string;
    resolveOperationId: (candidateId: string) => string;
  } {
    if (files.unreadableGroups.length) {
      throw unreadableImportFileError("group", files.unreadableGroups[0], files.readErrors);
    }
    if (files.unreadableApis.length) {
      throw unreadableImportFileError("version", files.unreadableApis[0], files.readErrors);
    }
    const versions = new Set(
      files.apis
        .filter((api) =>
          files.owners(api).some(({ document }) => document.id === group.id),
        )
        .map(({ version, document }) => version?.trim() ? version : document.name),
    );
    const usedIds = new Set(files.apis.map(({ document }) => document.id));
    for (const { document } of files.groups) {
      for (const id of document.content.apis ?? []) {
        usedIds.add(id);
      }
    }
    const extension = versionExtension(format);
    const usedNames = new Set(files.apis.map(({ uri }) => extractFilename(uri)));

    const operationIds = new Set<string>();
    for (const { document } of files.apis) {
      if (Array.isArray(document.content.operations)) {
        for (const operation of document.content.operations) {
          if (typeof operation?.id === "string") {
            operationIds.add(operation.id);
          }
        }
      }
    }

    return {
      nextAutomaticVersion: () => {
        let sequence = versions.size + 1;
        while (versions.has(`${sequence}.0.0`)) {
          sequence++;
        }
        return `${sequence}.0.0`;
      },
      resolveApiId: (version, candidateId) => {
        if (versions.has(version)) {
          throw new Error(
            `Version "${version}" already exists in API group "${group.name}"`,
          );
        }
        versions.add(version);
        const fileId = fileSafeId(candidateId);
        const id = availableId(fileId,
          (id) => usedIds.has(id) || usedNames.has(`${id}${extension}`));
        usedIds.add(id);
        return id;
      },
      resolveOperationId: (candidateId) => {
        const id = availableId(candidateId, (id) => operationIds.has(id));
        operationIds.add(id);
        return id;
      },
    };
  }

  private async locateGroup(systemId: string, groupId: string) {
    if (this.serviceFile && !hasFileExtension(this.serviceFile, FILE_EXTENSIONS.service)) {
      const folder = this.serviceFile;
      return { folder, resource: folder, ...await findServiceGroupInDirectory(folder, groupId, systemId) };
    }
    const serviceFile = await this.serviceFileFor(systemId).catch((error: unknown) => {
      if (this.serviceFile || !isMissingService(error)) {
        throw error;
      }
      return undefined;
    });
    const folder = serviceFile ? Uri.joinPath(serviceFile, "..") : fileApi.getRootDirectory();
    const root = !this.serviceFile && serviceFile ? fileApi.getRootDirectory() : undefined;
    let { group, groups } = await findServiceGroupInDirectory(folder, groupId, systemId);
    if (!group && root && root.toString() !== folder.toString()) {
      group = (await findServiceGroupInDirectory(root, groupId, systemId)).group;
    }
    return { folder, group, groups, resource: serviceFile ?? folder };
  }

  async saveSpecificationGroupFile(systemId: string, group: SpecificationGroup): Promise<void> {
    const { folder, group: existing, groups, resource } = await this.locateGroup(systemId, group.id);
    if (existing) {
      await writeYamlChanges(existing.uri, (document) => {
        document.name = group.name;
        document.content ??= {};
        document.content.synchronization = group.synchronization ?? false;
        document.content.labels = LabelUtils.fromEntityLabels(group.labels ?? []);
      });
    } else {
      const format = configuredFormat(resource) ?? automaticFormat(groups);
      const uri = newGroupUri(folder, group.id, format);
      if (await readBytesIfPresent(uri)) {
        throw new Error(`The group file "${uri.path}" already exists. Choose a different group ID.`);
      }
      const document = this.groupDocument(systemId, group, format);
      if (format === "legacy" && group.specifications.length) {
        const links = await existingApiLinks(resource, group);
        if (links.length) {
          document.content.apis = links;
        }
      }
      await prepareGroupWrite(uri, document).write();
    }
  }

  async appendImportedVersions(
    systemId: string,
    group: SpecificationGroup,
    saveProtocol: () => Promise<void>,
    format: ApiFormat = "api",
  ): Promise<void> {
    const serviceFile = await this.serviceFileFor(systemId);
    const { files: groups, unreadable, errors } = await readServiceGroups(serviceFile);
    if (unreadable.length) {
      throw unreadableImportFileError("group", unreadable[0], errors);
    }
    const existing = groups.find(({ document }) => document.id === group.id);
    if (!existing) {
      const uri = newGroupUri(Uri.joinPath(serviceFile, ".."), group.id, format);
      const { write, bytes } = prepareGroupWrite(uri, this.groupDocument(systemId, group, format));
      await rollbackGroupOnFailure(async () => {
        await write();
        await saveProtocol();
      }, uri, () => removeCreatedFile(uri, bytes), true);
      return;
    }

    if (format === "legacy") {
      return saveProtocol();
    }

    let added: string[] = [];
    let hadMemberships = false;
    let restore: (() => Promise<void>) | undefined;
    const revertMembership = async () => {
      await writeYamlChanges(existing.uri, (document) => {
        const keep = (document.content.apis ?? []).filter((id: string) => !added.includes(id));
        if (keep.length || hadMemberships) {
          document.content.apis = keep;
        } else {
          delete document.content.apis;
        }
      }, {
        readFileContent: fileApi.readFileContent,
        readFileBytes: fileApi.readFileBytes,
        writeFile: getAtomicFileWriter() ?? fileApi.writeFile,
      });
    };
    await rollbackGroupOnFailure(async () => {
      await writeYamlChanges(existing.uri, (document) => {
        document.content ??= {};
        const current: string[] = document.content.apis ?? [];
        hadMemberships = Object.prototype.hasOwnProperty.call(document.content, "apis");
        added = group.specifications.map(({ id }) => id).filter((id) => !current.includes(id));
        document.content.apis = [...current, ...added];
      }, {
        readFileContent: fileApi.readFileContent,
        readFileBytes: fileApi.readFileBytes,
        writeFile: recordFileReplacement((_uri, undo) => { restore = undo; }, revertMembership),
      });
      await saveProtocol();
    }, existing.uri, async () => { await restore?.(); }, false);
  }

  private groupDocument(systemId: string, group: SpecificationGroup, format: ApiFormat) {
    return {
      id: group.id,
      $schema: format === "legacy" ? CIP_DOCUMENT_SCHEMA_URLS.SPECIFICATION_GROUP : CIP_DOCUMENT_SCHEMA_URLS.API_GROUP,
      name: group.name,
      content: {
        synchronization: group.synchronization,
        parentId: systemId,
        labels: LabelUtils.fromEntityLabels(group.labels ?? []),
        ...(format === "api" && { apis: group.specifications.map(({ id }) => id) }),
      },
    };
  }
}

function fileSafeId(value: string): string {
  return value.replace(/[%/\\:*?"<>|\x00-\x1f]/g,
    (character) => `%${character.codePointAt(0)!.toString(16).padStart(2, "0").toUpperCase()}`);
}

function newGroupUri(folder: Uri, groupId: string, format: ApiFormat): Uri {
  return Uri.joinPath(folder, `${fileSafeId(groupId)}${groupExtension(format)}`);
}

export class ImportGroupRollbackError extends Error {
  constructor(
    message: string,
    public readonly isNewGroup: boolean,
    public readonly groupPath: string,
    public readonly causeMessage: string,
  ) {
    super(message);
  }
}

async function rollbackGroupOnFailure(
  save: () => Promise<void>,
  path: Uri,
  rollback: () => Promise<void>,
  isNewGroup: boolean,
) {
  try {
    await save();
  } catch (error) {
    try {
      await rollback();
    } catch (rollbackError) {
      const reason = error instanceof Error ? error.message : String(error);
      if (isNewGroup) {
        console.error(`Cannot remove newly created API group "${path.path}" after import failed`, rollbackError);
        throw new ImportGroupRollbackError(
          `${reason}. Remove the newly created group file "${path.path}" before retrying.`,
          true,
          path.path,
          reason,
        );
      }
      console.error(`Cannot restore API group "${path.path}" after import failed`, rollbackError);
      throw new ImportGroupRollbackError(
        `${reason}. Restore the API group file "${path.path}" before retrying.`,
        false,
        path.path,
        reason,
      );
    }
    throw error;
  }
}

function unreadableImportFileError(
  kind: "group" | "version",
  uri: Uri,
  readErrors: Map<string, unknown>,
): Error {
  const cause = readErrors.get(uri.toString());
  const detail = cause instanceof Error ? cause.message : String(cause);
  if (
    detail.includes("not valid JSON or YAML") ||
    (cause instanceof Error && cause.name.startsWith("YAML"))
  ) {
    return new Error(
      `Cannot import this API version. The API ${kind} file "${uri.path}" is invalid YAML. Fix the file and retry.`,
    );
  }
  return new Error(
    `Cannot import this API version. Cannot read API ${kind} file "${uri.path}". ${detail}`,
  );
}

function availableId(candidate: string, isUsed: (id: string) => boolean): string {
  let id = candidate;
  let suffix = 2;
  while (isUsed(id)) {
    id = `${candidate}-${suffix}`;
    suffix++;
  }
  return id;
}
