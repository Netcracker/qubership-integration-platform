import { Uri } from "vscode";
import { stringify } from "yaml";
import type { IntegrationSystem, SpecificationGroup } from "@netcracker/qip-ui";
import { fileApi, getAtomicFileWriter } from "../response/file/fileApiProvider";
import { findServiceGroupInDirectory, isFileNotFound, readServiceFiles, type ServiceFile } from "../response/file/serviceFiles";
import { writeYamlChanges, type YamlUpdate } from "../response/file/writeYamlChanges";
import { LabelUtils } from "./LabelUtils";
import {
  extractFilename,
  FILE_EXTENSIONS,
  hasFileExtension,
} from "../response/file/fileExtensions";
import { CIP_DOCUMENT_SCHEMA_URLS } from "../services/cipSchemas";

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

  async resolveSpecificationGroupForImport(
    systemId: string,
    name: string,
  ): Promise<SpecificationGroup> {
    const { groups } = await readServiceFiles(
      await this.serviceFileFor(systemId),
    );
    if (groups.some(({ document }) => document.name === name)) {
      throw new Error(`API group "${name}" already exists. Open that group and choose Add API Version.`);
    }
    const ids = new Set(groups.map(({ document }) => document.id));
    const names = new Set(groups.map(({ uri }) => extractFilename(uri)));
    return {
      id: availableId(
        `${systemId}-${name}`,
        (id) => ids.has(id) || names.has(`${id}${FILE_EXTENSIONS.apiGroup}`),
      ),
      name,
      systemId,
      specifications: [],
      synchronization: false,
    };
  }

  async prepareVersionImport(
    systemId: string,
    group: SpecificationGroup,
  ): Promise<{
    nextAutomaticVersion: () => string;
    resolveApiId: (version: string, candidateId: string) => string;
    resolveOperationId: (candidateId: string) => string;
  }> {
    const files = await readServiceFiles(await this.serviceFileFor(systemId));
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
        .map(({ version, document }) => version ?? document.name),
    );
    const usedIds = new Set(files.apis.map(({ document }) => document.id));
    for (const { document } of files.groups) {
      for (const id of document.content.apis ?? []) {
        usedIds.add(id);
      }
    }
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
        const fileId = candidateId.replace(/[%/\\:*?"<>|\x00-\x1f]/g,
          (character) => `%${character.codePointAt(0)!.toString(16).padStart(2, "0").toUpperCase()}`);
        const id = availableId(fileId,
          (id) => usedIds.has(id) || usedNames.has(`${id}${FILE_EXTENSIONS.api}`));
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

  private async locateGroup(systemId: string, groupId: string): Promise<{ folder: Uri; group?: ServiceFile }> {
    if (this.serviceFile && !hasFileExtension(this.serviceFile, FILE_EXTENSIONS.service)) {
      const folder = this.serviceFile;
      return { folder, group: await findServiceGroupInDirectory(folder, groupId, systemId) };
    }
    const serviceFile = await this.serviceFileFor(systemId).catch((error: unknown) => {
      if (this.serviceFile || !isMissingService(error)) {
        throw error;
      }
      return undefined;
    });
    const folder = serviceFile ? Uri.joinPath(serviceFile, "..") : fileApi.getRootDirectory();
    const root = !this.serviceFile && serviceFile ? fileApi.getRootDirectory() : undefined;
    let group = await findServiceGroupInDirectory(folder, groupId, systemId);
    if (!group && root && root.toString() !== folder.toString()) {
      group = await findServiceGroupInDirectory(root, groupId, systemId);
    }
    return { folder, group };
  }

  async saveSpecificationGroupFile(systemId: string, group: SpecificationGroup): Promise<void> {
    const { folder, group: existing } = await this.locateGroup(systemId, group.id);
    if (existing) {
      await writeYamlChanges(existing.uri, (document) => {
        document.name = group.name;
        document.content ??= {};
        document.content.synchronization = group.synchronization ?? false;
        document.content.labels = LabelUtils.fromEntityLabels(group.labels ?? []);
      });
    } else {
      await this.writeNewGroup(newGroupUri(folder, group.id), systemId, group);
    }
  }

  async appendImportedVersions(
    systemId: string,
    group: SpecificationGroup,
    saveProtocol: () => Promise<void>,
  ): Promise<void> {
    const serviceFile = await this.serviceFileFor(systemId);
    const { groups } = await readServiceFiles(serviceFile);
    const existing = groups.find(({ document }) => document.id === group.id);
    if (!existing) {
      const uri = newGroupUri(Uri.joinPath(serviceFile, ".."), group.id);
      const writer = getAtomicFileWriter();
      if (writer) {
        const bytes = new TextEncoder().encode(stringify(this.groupDocument(systemId, group)));
        await writer(uri, bytes, false);
      } else {
        await rollbackGroupOnFailure(
          () => this.writeNewGroup(uri, systemId, group), uri, () => removeIncompleteGroup(uri), true,
        );
      }
      await rollbackGroupOnFailure(saveProtocol, uri, () => removeIncompleteGroup(uri), true);
      return;
    }

    let added: string[] = [];
    let hadMemberships = false;
    await writeImportedGroupChanges(existing.uri, (document) => {
      document.content ??= {};
      const current: string[] = document.content.apis ?? [];
      hadMemberships = Object.prototype.hasOwnProperty.call(document.content, "apis");
      added = group.specifications.map(({ id }) => id).filter((id) => !current.includes(id));
      document.content.apis = [...current, ...added];
    });
    await rollbackGroupOnFailure(saveProtocol, existing.uri, async () => {
      await writeImportedGroupChanges(existing.uri, (document) => {
        const keep = (document.content.apis ?? []).filter((id: string) => !added.includes(id));
        if (keep.length || hadMemberships) {
          document.content.apis = keep;
        } else {
          delete document.content.apis;
        }
      });
    }, false);
  }

  private async writeNewGroup(uri: Uri, systemId: string, group: SpecificationGroup): Promise<void> {
    await fileApi.writeServiceFile(uri, this.groupDocument(systemId, group));
  }

  private groupDocument(systemId: string, group: SpecificationGroup) {
    return {
      id: group.id,
      $schema: CIP_DOCUMENT_SCHEMA_URLS.API_GROUP,
      name: group.name,
      content: {
        synchronization: group.synchronization,
        parentId: systemId,
        labels: LabelUtils.fromEntityLabels(group.labels ?? []),
        apis: group.specifications.map(({ id }) => id),
      },
    };
  }
}

function isMissingService(error: unknown): boolean {
  return isFileNotFound(error) || (error instanceof Error &&
    error.message === `Unable to find file with extension: ${FILE_EXTENSIONS.service}`);
}

function newGroupUri(folder: Uri, groupId: string): Uri {
  return Uri.joinPath(folder, `${groupId}${FILE_EXTENSIONS.apiGroup}`);
}

async function removeIncompleteGroup(uri: Uri): Promise<void> {
  try {
    await fileApi.deleteFile(uri);
  } catch (error) {
    if (!isFileNotFound(error)) {
      throw error;
    }
  }
}

async function writeImportedGroupChanges(uri: Uri, update: YamlUpdate): Promise<void> {
  const writeFile = getAtomicFileWriter() ?? (async (path, bytes) => {
    const original = await fileApi.readFileBytes(path);
    await rollbackGroupOnFailure(
      () => fileApi.writeFile(path, bytes), path, () => fileApi.writeFile(path, original), false,
    );
  });
  await writeYamlChanges(uri, update, {
    readFileContent: fileApi.readFileContent,
    readFileBytes: fileApi.readFileBytes,
    writeFile,
  });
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
