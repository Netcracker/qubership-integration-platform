import { Uri } from "vscode";
import type { IntegrationSystem, SpecificationGroup } from "@netcracker/qip-ui";
import { fileApi } from "../response/file/fileApiProvider";
import { readServiceFiles } from "../response/file/serviceFiles";
import { writeYamlChanges } from "../response/file/writeYamlChanges";
import { LabelUtils } from "./LabelUtils";
import {
  extractFilename,
  FILE_EXTENSIONS,
  hasFileExtension,
} from "../response/file/fileExtensions";
import { CIP_SCHEMA_URLS } from "../services/cipSchemas";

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
    const serviceFile = await this.serviceFileFor(systemId).catch(() => undefined);
    if (!serviceFile) {
      return null;
    }
    const { groups } = await readServiceFiles(serviceFile);
    const group = groups.find(
      ({ document }) =>
        document.id === groupId &&
        (document.content.parentId ?? document.parentId) === systemId,
    );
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
    const existing = groups.find(({ document }) => document.name === name);
    const ids = new Set(groups.map(({ document }) => document.id));
    const names = new Set(groups.map(({ uri }) => extractFilename(uri)));
    return {
      id: existing?.document.id ?? availableId(
        `${systemId}-${name}`,
        (id) => ids.has(id) || names.has(`${id}${FILE_EXTENSIONS.apiGroup}`),
      ),
      name,
      systemId,
      specifications: [],
      synchronization: existing?.document.content.synchronization ?? false,
    };
  }

  async prepareVersionImport(
    systemId: string,
    group: SpecificationGroup,
  ): Promise<{
    resolveApiId: (version: string, candidateId: string) => string;
    resolveOperationId: (candidateId: string) => string;
  }> {
    const files = await readServiceFiles(await this.serviceFileFor(systemId));
    if (files.unreadableGroups.length) {
      throw new Error(
        `Cannot read API group file ${files.unreadableGroups[0].path}`,
      );
    }
    if (files.unreadableApis.length) {
      throw new Error(
        `Cannot read API version file ${files.unreadableApis[0].path}`,
      );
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
      resolveApiId: (version, candidateId) => {
        if (versions.has(version)) {
          throw new Error(
            `Version "${version}" already exists in API group "${group.name}"`,
          );
        }
        versions.add(version);
        const id = availableId(candidateId,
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

  async saveSpecificationGroupFile(
    systemId: string,
    group: SpecificationGroup,
    afterWrite?: () => Promise<void>,
  ): Promise<void> {
    const serviceFile = await this.serviceFileFor(systemId);
    const { groups } = await readServiceFiles(serviceFile);
    const existing = groups.find(({ document }) => document.id === group.id);
    const ids = group.specifications.map(({ id }) => id);
    if (existing) {
      const original = afterWrite ? await fileApi.readFileBytes(existing.uri) : undefined;
      await writeYamlChanges(existing.uri, (document) => {
        document.content ??= {};
        document.content.apis = [...new Set([...(document.content.apis ?? []), ...ids])];
      });
      try {
        await afterWrite?.();
      } catch (error) {
        await fileApi.writeFile(existing.uri, original!);
        throw error;
      }
      return;
    }

    const uri = Uri.joinPath(
      serviceFile,
      "..",
      `${group.id}${FILE_EXTENSIONS.apiGroup}`,
    );
    await fileApi.writeServiceFile(uri, {
      id: group.id,
      $schema: CIP_SCHEMA_URLS.API_GROUP,
      name: group.name,
      content: {
        synchronization: group.synchronization,
        parentId: systemId,
        labels: LabelUtils.fromEntityLabels(group.labels ?? []),
        apis: ids,
      },
    });
    try {
      await afterWrite?.();
    } catch (error) {
      await fileApi.deleteFile(uri);
      throw error;
    }
  }
}


function availableId(candidate: string, isUsed: (id: string) => boolean): string {
  let id = candidate;
  for (let suffix = 2; isUsed(id); suffix++) {
    id = `${candidate}-${suffix}`;
  }
  return id;
}
