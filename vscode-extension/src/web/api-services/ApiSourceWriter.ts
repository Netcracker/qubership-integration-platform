import type { API, APIOperation, SpecificationResource } from "@netcracker/qip-schemas";
import type { Specification, SpecificationGroup } from "@netcracker/qip-ui";
import { Uri, workspace } from "vscode";
import * as yaml from "yaml";
import { fileApi, getAtomicFileWriter } from "../response/file/fileApiProvider";
import { removeCreatedFile } from "../response/file/fileRollback";
import { isFileNotFound, resourceUri } from "../response/file/serviceFiles";
import { CIP_DOCUMENT_SCHEMA_URLS } from "../services/cipSchemas";
import { LabelUtils } from "./LabelUtils";
import { normalizePath } from "./pathUtils";
import { type ApiFormat, ImportGroupRollbackError, versionExtension } from "./SpecificationGroupService";
import { toTypedApiOperation, type WritableOperation } from "./typedApiOperation";

type SourceVersions = ReadonlyMap<File, { openapi?: string; swagger?: string; asyncapi?: string }>;
type CreatedFile = { uri: Uri; expected?: Uint8Array };

export class ApiSourceWriter {
  constructor(
    private readonly serviceFileUri: Uri | undefined,
    private readonly format: ApiFormat,
  ) {}

  async write(
    group: SpecificationGroup,
    sourcesByApi: Map<string, File[]>,
    documents: SourceVersions,
    format: APIOperation["type"],
    resolveOperationId: (id: string) => string,
    appendVersions: () => Promise<void>,
  ): Promise<void> {
    const created: CreatedFile[] = [];
    const createdDirectories = new Map<string, Uri>();
    try {
      await this.saveSpecificationFiles(
        group,
        sourcesByApi,
        documents,
        format,
        resolveOperationId,
        created,
        createdDirectories,
      );
      await appendVersions();
    } catch (error) {
      if (error instanceof ImportGroupRollbackError) {
        const incomplete = created.map(({ uri }) => uri.path).join(", ");
        if (error.isNewGroup) {
          throw new Error(
            incomplete
              ? `${error.causeMessage}. Remove the newly created group file "${error.groupPath}" and the incomplete files ${incomplete} before retrying.`
              : error.message,
          );
        }
        throw new Error(
          incomplete
            ? `${error.message} Remove the incomplete files ${incomplete} after restoring the group.`
            : error.message,
        );
      }
      const remaining: string[] = [];
      for (const { uri, expected } of created.reverse()) {
        try {
          await removeCreatedFile(uri, expected);
        } catch (cleanupError) {
          if (!isFileNotFound(cleanupError)) {
            remaining.push(uri.path);
            console.error(`Cannot remove incomplete import file "${uri.path}"`, cleanupError);
          }
        }
      }
      for (const directory of [...createdDirectories.values()].reverse()) {
        try {
          if (!(await workspace.fs.readDirectory(directory)).length) {
            await fileApi.deleteFile(directory);
          }
        } catch (cleanupError) {
          if (!isFileNotFound(cleanupError)) {
            console.warn(`Cannot remove incomplete import directory "${directory.path}"`, cleanupError);
          }
        }
      }
      if (remaining.length) {
        throw new Error(
          `${error instanceof Error ? error.message : String(error)}. Remove the incomplete files ${remaining.join(", ")} before retrying.`,
        );
      }
      throw error;
    }
  }

  private async saveSpecificationFiles(
    group: SpecificationGroup,
    sourcesByApi: Map<string, File[]>,
    parsedSources: SourceVersions,
    specificationType: APIOperation["type"],
    resolveOperationId: (id: string) => string,
    created: CreatedFile[],
    createdDirectories: Map<string, Uri>,
  ): Promise<void> {
    const baseFolder = await this.getBaseFolder();
    const filesToWrite = new Set([...sourcesByApi.values()].flat());
    const documents = new Map(
      await Promise.all(
        [...filesToWrite].map(async (file) => {
          const buffer = await file.arrayBuffer();
          const bytes = new Uint8Array(buffer);
          if (this.format === "legacy" && specificationType === "wsdl" && !isUtf8Xml(bytes)) {
            throw new Error(
              `Cannot read "${file.name}" as UTF-8 XML. Save it as UTF-8 for legacy import. ` +
              'To keep the original encoding, set cipExtension.apiFormat to "api".',
            );
          }
          const hash = new Uint8Array(await crypto.subtle.digest("SHA-256", buffer));
          return [
            file,
            {
              bytes,
              hash: Array.from(hash, (byte) => byte.toString(16).padStart(2, "0")).join(""),
            },
          ] as const;
        }),
      ),
    );
    const versions = group.specifications.map((api) => {
      const files = sourcesByApi.get(api.id) ?? [];
      const [first, ...rest] = files;
      const sourceFile = resolveSpecificationSourceFile(api, files);
      if (!first || !sourceFile) {
        throw new Error(`Source file for API ${api.id} was not found`);
      }
      const parsed = parsedSources.get(sourceFile);
      const specificationVersion = parsed?.openapi ?? parsed?.swagger ?? parsed?.asyncapi;
      const detectedOperations: WritableOperation[] = api.operations ?? [];
      const supportedOperations =
        specificationType === "wsdl"
          ? detectedOperations.filter(
              ({ binding, protocol }) => binding && (protocol === "SOAP" || protocol === "HTTP"),
            )
          : detectedOperations;
      if (detectedOperations.length && !supportedOperations.length) {
        throw new Error(`The WSDL "${sourceFile.name}" has no supported SOAP or HTTP binding.`);
      }
      const withId = (operation: WritableOperation) => ({
        ...operation,
        id: resolveOperationId(operation.id),
      });
      const operations = this.format === "legacy"
        ? { legacy: true as const, items: supportedOperations.map((op) => legacyOperation(withId(op))) }
        : { legacy: false as const, items: supportedOperations.map((op) => toTypedApiOperation(withId(op), specificationType)) };
      return {
        api,
        sourceFile,
        specificationVersion,
        operations,
        files: [first, ...rest] satisfies [File, ...File[]],
      };
    });
    const reservedSourceDirs = new Set<string>();
    const extension = versionExtension(this.format);
    const writer = getAtomicFileWriter();
    for (const { api, files, sourceFile, specificationVersion, operations } of versions) {
      const fileUri = Uri.joinPath(baseFolder, `${api.id}${extension}`);
      const sourceDir = await this.allocateSourceDirectory(fileUri, `source-${api.id}`, reservedSourceDirs);
      const prepareResource = (file: File): { bytes: Uint8Array; entry: SpecificationResource } => {
        const { bytes, hash } = documents.get(file)!;
        const filePath = `${sourceDir}/${normalizePath(file.name)}`;
        const entry = {
          id: crypto.randomUUID(),
          name: file.name,
          sourceHash: hash,
          filePath,
          isRoot: file === sourceFile,
        };
        return { bytes, entry };
      };
      const [first, ...rest] = files;
      const firstEntry = prepareResource(first);
      const otherEntries = rest.map(prepareResource);
      for (const { entry, bytes } of [firstEntry, ...otherEntries]) {
        const path = entry.filePath.split("/");
        for (let depth = 1; depth < path.length; depth++) {
          const directory = resourceUri(fileUri, path.slice(0, depth).join("/"));
          createdDirectories.set(directory.toString(), directory);
        }
        const uri = resourceUri(fileUri, entry.filePath);
        created.push({ uri });
        await fileApi.writeFile(uri, bytes);
      }
      const resources: [SpecificationResource, ...SpecificationResource[]] = [
        firstEntry.entry,
        ...otherEntries.map(({ entry }) => entry),
      ];
      const content = {
        deprecated: api.deprecated,
        version: api.version,
        source: "MANUAL",
      };
      const labels = LabelUtils.fromEntityLabels(api.labels ?? []);
      const document = {
        id: api.id,
        $schema: operations.legacy ? CIP_DOCUMENT_SCHEMA_URLS.SPECIFICATION : CIP_DOCUMENT_SCHEMA_URLS.API,
        name: api.name,
        content: operations.legacy ? {
          ...content,
          operations: operations.items,
          specificationSources: resources.map(({ filePath, isRoot, ...source }) => ({
            ...source,
            fileName: filePath,
            mainSource: isRoot,
          })),
          parentId: group.id,
          labels,
        } : {
          ...content,
          specificationType,
          ...(typeof specificationVersion === "string" ? { specificationVersion } : {}),
          specifications: resources,
          operations: operations.items,
          labels,
        } satisfies API["content"],
      };
      const bytes = new TextEncoder().encode(yaml.stringify(document, { aliasDuplicateObjects: false }));
      created.push({ uri: fileUri, expected: writer ? bytes : undefined });
      if (writer) {
        await writer(fileUri, bytes, false);
      } else {
        await fileApi.writeFile(fileUri, bytes);
      }
    }
  }

  private async allocateSourceDirectory(
    fileUri: Uri,
    baseName: string,
    reservedDirs: Set<string>,
  ): Promise<string> {
    let candidate = baseName;
    let suffix = 2;
    while (reservedDirs.has(candidate) || (await this.pathExists(resourceUri(fileUri, candidate)))) {
      candidate = `${baseName}-${suffix}`;
      suffix++;
    }
    reservedDirs.add(candidate);
    return candidate;
  }

  private async pathExists(uri: Uri): Promise<boolean> {
    if (!workspace?.fs?.stat) {
      return false;
    }
    try {
      await workspace.fs.stat(uri);
      return true;
    } catch (error) {
      if (isFileNotFound(error)) {
        return false;
      }
      throw error;
    }
  }

  /**
   * Get base folder
   */
  private async getBaseFolder(): Promise<Uri> {
    if (!this.serviceFileUri) {
      throw new Error("Service file must be selected");
    }
    const type = await fileApi.getFileType(this.serviceFileUri);
    if (type !== "SERVICE") {
      throw new Error("Service file must be selected");
    }
    const lastSlashIndex = this.serviceFileUri.path.lastIndexOf("/");
    const parentPath =
      lastSlashIndex > 0 ? this.serviceFileUri.path.substring(0, lastSlashIndex) : this.serviceFileUri.path;
    return this.serviceFileUri.with({ path: parentPath });
  }
}

export function resolveSpecificationSourceFile(
  specification: Specification,
  files: File[],
): File | undefined {
  if (specification.source) {
    const normalizedSource = normalizePath(specification.source);
    const matched = files.find((file) => normalizePath(file.name) === normalizedSource);
    if (matched) {
      return matched;
    }
  }

  return files[0];
}

function legacyOperation(operation: WritableOperation) {
  const { id, name, description, method, path, specification, requestSchema, responseSchemas } = operation;
  const { binding, bindingNamespace, protocol } = operation;
  return {
    id, name, description, method, path,
    specification: binding && protocol && typeof specification === "object" && specification !== null
      ? { ...specification, protocol, binding, bindingNamespace }
      : specification,
    requestSchema,
    responseSchemas,
  };
}

function isUtf8Xml(bytes: Uint8Array): boolean {
  try {
    // UTF-16 without a byte order mark can decode as UTF-8 with embedded nulls.
    return !new TextDecoder("utf-8", { fatal: true }).decode(bytes).includes("\0");
  } catch {
    return false;
  }
}
