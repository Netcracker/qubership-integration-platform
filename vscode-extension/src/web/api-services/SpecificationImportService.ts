import { Uri, workspace } from "vscode";
import * as yaml from "yaml";
import { SpecificationTypeDetector, type SourceProtocol } from "../services/SpecificationTypeDetector";
import {
  ImportSpecificationResult,
  ImportSpecificationGroupRequest,
  SerializedFile,
} from "./importApiTypes";
import type {
  Environment,
  IntegrationSystem,
  Specification,
  SpecificationGroup,
} from "@netcracker/qip-ui";
import { IntegrationSystemType } from "./servicesTypes";
import { ImportProgressTracker } from "./importProgressTracker";
import { ImportGroupRollbackError, SpecificationGroupService } from "./SpecificationGroupService";
import {
  SpecificationProcessorService,
  EnvironmentCandidate,
} from "./SpecificationProcessorService";
import { EnvironmentService } from "./EnvironmentService";
import { SystemService } from "./SystemService";
import { fileApi, getAtomicFileWriter } from "../response/file/fileApiProvider";
import { removeCreatedFile } from "../response/file/fileRollback";
import { SoapSpecificationParser } from "./parsers/SoapSpecificationParser";
import { LabelUtils } from "./LabelUtils";
import type { API, SpecificationResource } from "@netcracker/qip-schemas";
import { toTypedApiOperation, type WritableOperation } from "./typedApiOperation";
import { isFileNotFound, resourceUri } from "../response/file/serviceFiles";
import { withServiceChange } from "../response/file/writeYamlChanges";
import { FILE_EXTENSIONS } from "../response/file/fileExtensions";
import { CIP_DOCUMENT_SCHEMA_URLS } from "../services/cipSchemas";
import { SpecificationValidator } from "./SpecificationValidator";
import { ApiSpecificationType } from "./importApiTypes";
import { normalizePath } from "./pathUtils";
import type { EnvironmentServiceRequest } from "./servicesTypes";
import { EnvironmentDefaultProperties } from "./EnvironmentDefaultProperties";
import { ProtocolDetectorService } from "../services/ProtocolDetectorService";
import { validateAllowedSystemProtocol } from "../response";

type CreatedFile = { uri: Uri; expected?: Uint8Array };

export class SpecificationImportService {
  private progressTracker: ImportProgressTracker;
  private serviceFileUri?: Uri;
  private specificationGroupService: SpecificationGroupService;
  private specificationProcessorService: SpecificationProcessorService;
  private environmentService: EnvironmentService;
  private systemService: SystemService;

  constructor(serviceFileUri?: Uri) {
    this.progressTracker = ImportProgressTracker.getInstance();
    this.serviceFileUri = serviceFileUri;
    this.specificationGroupService = new SpecificationGroupService(
      serviceFileUri,
    );
    this.specificationProcessorService = new SpecificationProcessorService();
    this.environmentService = new EnvironmentService();
    this.systemService = new SystemService();
  }

  /**
   * Import specification group
   */
  async importSpecificationGroup(
    request: ImportSpecificationGroupRequest,
  ): Promise<ImportSpecificationResult> {
    const validationResult = await this.validateImportRequest(request);
    if (!validationResult.isValid) {
      throw new Error(
        `Invalid import request: ${validationResult.errors.join(", ")}`,
      );
    }

    return await this.runServiceImport(request.systemId, (system) =>
      this.runImport({
        system,
        systemId: request.systemId,
        serializedFiles: request.files || [],
        specificationGroupResolver: async () =>
          this.specificationGroupService.resolveSpecificationGroupForImport(
            request.systemId,
            request.name,
          ),
        afterImport: (specificationGroup, api, sources) => this.createEnvironmentForSpecificationGroup(
          system, specificationGroup, api, request.systemId, sources,
        ),
      }),
    );
  }

  async importSpecification(
    specificationGroupId: string,
    files: SerializedFile[],
    systemId: string,
  ): Promise<ImportSpecificationResult> {
    return await this.runServiceImport(systemId, async (system) => {
      const specificationGroup =
        await this.specificationGroupService.getSpecificationGroupById(
          specificationGroupId,
          systemId,
        );
      if (!specificationGroup) {
        throw new Error(
          `API group with id ${specificationGroupId} not found`,
        );
      }

      return await this.runImport({
        system,
        systemId,
        serializedFiles: files,
        specificationGroupResolver: async () => specificationGroup,
        specificationGroupIdHint: specificationGroupId,
      });
    });
  }

  private async runServiceImport(
    systemId: string,
    importFiles: (system: IntegrationSystem) => Promise<ImportSpecificationResult>,
  ): Promise<ImportSpecificationResult> {
    const file = await fileApi.findFileById(systemId, FILE_EXTENSIONS.service).catch(() => undefined);
    if (!file) {
      throw new Error(`System with id ${systemId} not found`);
    }
    return await withServiceChange(file, async () => {
      const system = await this.systemService.getSystemById(systemId);
      if (!system) {
        throw new Error(`System with id ${systemId} not found`);
      }
      return await importFiles(system);
    });
  }

  private async runImport(params: {
    system: IntegrationSystem;
    systemId: string;
    serializedFiles: SerializedFile[];
    specificationGroupResolver: () => Promise<SpecificationGroup>;
    afterImport?: (
      specificationGroup: SpecificationGroup,
      api: SpecificationGroup["specifications"][number],
      files: File[],
    ) => Promise<void>;
    specificationGroupIdHint?: string;
  }): Promise<ImportSpecificationResult> {
    const importId = crypto.randomUUID();
    let specificationGroupId = params.specificationGroupIdHint || "";
    this.progressTracker.startImportSession(importId, specificationGroupId);

    try {
      const files = await this.convertSerializedFilesToFiles(
        params.serializedFiles || [],
      );
      const selectedFiles = files.filter((file): file is File => Boolean(file));
      const zipFiles = selectedFiles.filter((file) => ProtocolDetectorService.isZip(file));
      const looseCount = selectedFiles.length - zipFiles.length;
      if (zipFiles.length > 1) {
        const archiveNames = zipFiles.map((file) => `"${file.name}"`);
        throw new Error(
          `Upload each ZIP archive separately (${archiveNames.join(", ")}).`,
        );
      }
      if (zipFiles.length === 1 && looseCount > 0) {
        throw new Error(
          `Upload ZIP archive "${zipFiles[0].name}" separately from loose files.`,
        );
      }
      const inputGroups = await ProtocolDetectorService.extractArchiveGroups(selectedFiles);
      const archiveUpload = inputGroups.length === 1 && inputGroups[0].kind === "archive";
      const extractedFiles = await uniqueSources(
        inputGroups.flatMap((group) => group.files),
      );
      const contentCache = new Map<string, Promise<string>>();
      const systemProtocol = this.convertToApiSpecificationType(params.system.protocol);
      const preflight = await this.detectImportingProtocol(extractedFiles, contentCache, systemProtocol ?? undefined);
      let importingProtocol = preflight.protocol;
      if (!importingProtocol) {
        throw new Error("Unsupported specification format: unable to detect protocol");
      }
      validateAllowedSystemProtocol(params.system.type, importingProtocol);
      SpecificationValidator.validateSpecificationProtocol(
        systemProtocol,
        importingProtocol,
      );
      if (systemProtocol && systemProtocol !== ApiSpecificationType.ASYNC &&
          importingProtocol !== systemProtocol) {
        if (importingProtocol !== ApiSpecificationType.ASYNC) {
          throw new Error(`Service "${params.system.name}" uses ${systemProtocol}. Import ${importingProtocol} into a service with that protocol.`);
        }
        importingProtocol = systemProtocol;
      }
      const protocol = importingProtocol;

      const specificationGroup =
        await params.specificationGroupResolver();
      specificationGroupId = specificationGroup.id;

      const { resolveApiId, resolveOperationId, nextAutomaticVersion } = await this.specificationGroupService.prepareVersionImport(params.systemId, specificationGroup);

      const { warnings: importWarnings, sourcesByApi, firstSelectedApi } =
        await this.specificationProcessorService.processSpecificationFilesWithSources(
          specificationGroup,
          extractedFiles,
          params.systemId,
          contentCache,
          resolveApiId,
          {
            archiveUpload,
            nextAutomaticVersion,
            classifications: preflight.classifications,
            asyncProtocol: protocol === ApiSpecificationType.AMQP || protocol === ApiSpecificationType.KAFKA ? protocol : undefined,
          },
        );

      const created: CreatedFile[] = [];
      const createdDirectories = new Map<string, Uri>();
      try {
        await this.saveSpecificationFiles(specificationGroup, sourcesByApi, resolveOperationId, created, createdDirectories);
        await this.specificationGroupService.appendImportedVersions(
          params.systemId,
          specificationGroup,
          () => this.ensureSystemProtocol(params.system, protocol),
        );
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
          throw new Error(`${error instanceof Error ? error.message : String(error)}. Remove the incomplete files ${remaining.join(", ")} before retrying.`);
        }
        throw error;
      }

      if (params.afterImport) {
        const firstApi = firstSelectedApi ?? specificationGroup.specifications[0];
        try {
          await params.afterImport(specificationGroup, firstApi, sourcesByApi.get(firstApi.id) ?? []);
        } catch (error) {
          const reason = error instanceof Error ? error.message : String(error);
          importWarnings.push(`API version "${firstApi.version}" was imported. ${reason}`);
        }
      }

      // A successful import may still carry warnings (e.g. the OpenAPI 3.2 -> 3.1
      // bridge). Return them on the result; the import modal surfaces them.
      const warningMessage = importWarnings.join("\n").trim();

      const result: ImportSpecificationResult = {
        id: importId,
        specificationGroupId,
        done: true,
        ...(warningMessage ? { warningMessage } : {}),
      };

      this.progressTracker.completeImportSession(importId, result);
      return result;
    } catch (error) {
      console.error(
        `[SpecificationImportService] Specification import failed:`,
        error,
      );
      const errorMessage = this.buildImportErrorMessage(error);
      const result: ImportSpecificationResult = {
        id: importId,
        specificationGroupId,
        done: true,
        errorMessage,
        // Keep the failure reason for clients that only read warningMessage.
        warningMessage: errorMessage,
      };

      this.progressTracker.completeImportSession(importId, result);
      return result;
    }
  }

  /**
   * Get import result
   */
  async getImportSpecificationResult(
    importId: string,
  ): Promise<ImportSpecificationResult> {
    const result = this.progressTracker.getImportSession(importId);
    if (!result) {
      const errorMessage = `Import session ${importId} not found. It may have expired or been cleaned up.`;
      return {
        id: importId,
        done: true,
        specificationGroupId: "",
        errorMessage,
        warningMessage: errorMessage,
      };
    }
    return result;
  }

  /**
   * Validate import request
   */
  private async validateImportRequest(
    request: ImportSpecificationGroupRequest,
  ): Promise<{
    isValid: boolean;
    errors: string[];
  }> {
    const errors: string[] = [];

    if (!request.systemId) {
      errors.push("System ID is required");
    }

    if (!request.name) {
      errors.push("API group name is required");
    }

    if (!request.files || request.files.length === 0) {
      errors.push("At least one file is required");
    }

    return {
      isValid: errors.length === 0,
      errors,
    };
  }

  /**
   * Convert SerializedFile array to File array
   */
  private async convertSerializedFilesToFiles(
    serializedFiles: SerializedFile[],
  ): Promise<File[]> {
    const files: File[] = [];

    for (let index = 0; index < serializedFiles.length; index++) {
      const serializedFile = serializedFiles[index];

      try {
        const file = new File([serializedFile.content], serializedFile.name, {
          type: serializedFile.type || "application/octet-stream",
        });

        files.push(file);
      } catch (error) {
        console.error(
          `[SpecificationImportService] Error converting file ${serializedFile.name}:`,
          error,
        );
        throw new Error(
          `Failed to convert file ${serializedFile.name}: ${error}`,
        );
      }
    }

    return files;
  }

  /**
   * Detect importing protocol from files
   */
  private async detectImportingProtocol(
    files: File[],
    contentCache: Map<string, Promise<string>>,
    systemProtocol?: string,
  ): Promise<{ protocol: ApiSpecificationType | null; classifications: Map<File, SourceProtocol | null> }> {
    let selected: (SourceProtocol & { filename: string }) | undefined;
    const classifications = new Map<File, SourceProtocol | null>();
    for (const file of files) {
      const detected = await SpecificationTypeDetector.detectSource(file, contentCache, systemProtocol);
      classifications.set(file, detected);
      if (!detected) {
        continue;
      }
      if (selected && selected.format !== detected.format) {
        throw new Error(
          `Files "${selected.filename}" and "${file.name}" use different API formats. Import each format separately.`,
        );
      }
      if (selected && selected.protocol !== detected.protocol &&
          selected.protocol !== ApiSpecificationType.ASYNC &&
          detected.protocol !== ApiSpecificationType.ASYNC) {
        throw new Error(
          `Files "${selected.filename}" and "${file.name}" use different API protocols. Select files for one protocol.`,
        );
      }
      if (!selected || selected.protocol === ApiSpecificationType.ASYNC) {
        selected = { ...detected, filename: file.name };
      }
    }
    return { protocol: selected?.protocol ?? null, classifications };
  }

  private async saveSpecificationFiles(
    group: SpecificationGroup,
    sourcesByApi: Map<string, File[]>,
    resolveOperationId: (id: string) => string,
    created: CreatedFile[],
    createdDirectories: Map<string, Uri>,
  ): Promise<void> {
    const baseFolder = await this.getBaseFolder();
    const filesToWrite = new Set([...sourcesByApi.values()].flat());
    const documents = new Map(await Promise.all([...filesToWrite].map(async (file) => {
      const buffer = await file.arrayBuffer();
      const hash = new Uint8Array(await crypto.subtle.digest("SHA-256", buffer));
      return [file, {
        bytes: new Uint8Array(buffer),
        hash: Array.from(hash, (byte) => byte.toString(16).padStart(2, "0")).join(""),
      }] as const;
    })));
    const versions = group.specifications.map((api) => {
      const files = sourcesByApi.get(api.id) ?? [];
      const [first, ...rest] = files;
      const sourceFile = this.resolveSpecificationSourceFile(api, files);
      if (!first || !sourceFile) {
        throw new Error(`Source file for API ${api.id} was not found`);
      }
      const content = SpecificationTypeDetector.decodeSource(sourceFile.name, documents.get(sourceFile)!.bytes);
      const parsed = SpecificationTypeDetector.parse(content);
      const specificationType = this.specificationProcessorService.getSpecificationFormat(sourceFile, content, parsed);
      const specificationVersion = parsed?.openapi ?? parsed?.swagger ?? parsed?.asyncapi;
      const detectedOperations: WritableOperation[] = api.operations ?? [];
      const supportedOperations = specificationType === "wsdl"
        ? detectedOperations.filter(({ binding, protocol }) => binding && (protocol === "SOAP" || protocol === "HTTP"))
        : detectedOperations;
      if (detectedOperations.length && !supportedOperations.length) {
        throw new Error(`The WSDL "${sourceFile.name}" has no supported SOAP or HTTP binding.`);
      }
      const operations = supportedOperations.map((operation) => toTypedApiOperation({
        ...operation,
        id: resolveOperationId(operation.id),
      }, specificationType));
      return {
        api, sourceFile, specificationType, specificationVersion, operations,
        files: [first, ...rest] satisfies [File, ...File[]],
      };
    });
    const reservedSourceDirs = new Set<string>();
    const writer = getAtomicFileWriter();
    for (const { api, files, sourceFile, specificationType, specificationVersion, operations } of versions) {
      const fileUri = Uri.joinPath(baseFolder, `${api.id}${FILE_EXTENSIONS.api}`);
      const sourceDir = await this.allocateSourceDirectory(
        fileUri,
        `source-${api.id}`,
        reservedSourceDirs,
      );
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
      const document: API = {
        id: api.id,
        $schema: CIP_DOCUMENT_SCHEMA_URLS.API,
        name: api.name,
        content: {
          deprecated: api.deprecated,
          version: api.version,
          source: "MANUAL",
          specificationType,
          ...(typeof specificationVersion === "string" ? { specificationVersion } : {}),
          specifications: [firstEntry.entry, ...otherEntries.map(({ entry }) => entry)],
          operations,
          labels: LabelUtils.fromEntityLabels(api.labels ?? []),
        },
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
    while (reservedDirs.has(candidate) || await this.pathExists(resourceUri(fileUri, candidate))) {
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

  private async ensureSystemProtocol(
    system: IntegrationSystem,
    protocol: ApiSpecificationType,
  ): Promise<void> {
    const protocolChanged = this.syncSystemProtocol(system, protocol);
    if (!protocolChanged) {
      return;
    }
    console.log(`[SpecificationImportService] Updating system protocol`, {
      systemId: system.id,
      protocol: system.protocol,
      extendedProtocol: system.extendedProtocol,
    });
    await this.systemService.saveSystemProtocol(system);
  }

  private syncSystemProtocol(
    system: IntegrationSystem,
    protocol: ApiSpecificationType,
  ): boolean {
    if (!protocol) {
      return false;
    }
    const normalizedProtocol = protocol.toString().toUpperCase();
    if (system.protocol?.toUpperCase() === normalizedProtocol) {
      return false;
    }
    system.protocol = normalizedProtocol;
    system.extendedProtocol = normalizedProtocol;
    return true;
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
      lastSlashIndex > 0
        ? this.serviceFileUri.path.substring(0, lastSlashIndex)
        : this.serviceFileUri.path;
    return this.serviceFileUri.with({ path: parentPath });
  }

  private resolveSpecificationSourceFile(
    specification: Specification,
    files: File[],
  ): File | undefined {
    if (specification.source) {
      const normalizedSource = normalizePath(specification.source);
      const matched = files.find(
        (file) => normalizePath(file.name) === normalizedSource,
      );
      if (matched) {
        return matched;
      }
    }

    return files[0];
  }

  private async createEnvironmentForSpecificationGroup(
    system: IntegrationSystem,
    specificationGroup: SpecificationGroup,
    api: SpecificationGroup["specifications"][number],
    systemId: string,
    files: File[],
  ): Promise<void> {
    const main = this.resolveSpecificationSourceFile(api, files);
    const specData = main ? await this.extractSpecificationData(main, files) : null;
    const rawCandidates = specData
      ? this.specificationProcessorService.extractEnvironmentCandidates(
          specData, system.protocol, main?.name,
        )
      : [];
    const candidates =
      rawCandidates.length > 0
        ? rawCandidates
        : this.buildGrpcFallbackCandidates(system, specificationGroup);
    if (candidates.length === 0) {
      return;
    }

    const systemType = system.type;
    const existingEnvironments =
      await this.environmentService.getEnvironmentsForSystem(systemId);
    const existingAddresses =
      this.buildExistingAddressSet(existingEnvironments);

    if (systemType === IntegrationSystemType.EXTERNAL) {
      await this.createEnvironmentsForExternalSystem(
        candidates,
        specificationGroup,
        systemId,
        existingAddresses,
      );
    } else {
      await this.ensureInternalEnvironment(
        candidates,
        specificationGroup,
        systemId,
        existingEnvironments,
        existingAddresses,
      );
    }
  }

  private async extractSpecificationData(main: File, files: File[]): Promise<any> {
    const content = await SpecificationTypeDetector.readSource(main);
    const extension = SpecificationTypeDetector.fileExtension(main.name);
    if (extension === ".wsdl" || SpecificationTypeDetector.isWsdlContent(content)) {
      const additionalDocuments = await this.buildWsdlAdditionalDocumentsForImport(main, files);
      return await SoapSpecificationParser.parseWsdlContent(content, {
        fileName: main.name,
        additionalDocuments,
      });
    }

    return SpecificationTypeDetector.parse(content);
  }

  /**
   * Convert string protocol to ApiSpecificationType
   */
  private async createEnvironmentsForExternalSystem(
    candidates: EnvironmentCandidate[],
    specificationGroup: SpecificationGroup,
    systemId: string,
    existingAddresses: Set<string>,
  ): Promise<void> {
    for (let index = 0; index < candidates.length; index++) {
      const candidate = candidates[index];
      const normalizedAddress = this.normalizeEnvironmentAddress(
        candidate.address,
      );
      if (
        !normalizedAddress ||
        this.isDuplicateAddress(existingAddresses, normalizedAddress)
      ) {
        continue;
      }

      const environmentRequest = this.buildEnvironmentRequest(
        specificationGroup.name,
        candidate,
        normalizedAddress,
        index,
      );
      await saveImportedEnvironment(normalizedAddress, () => this.environmentService.createEnvironment({
        ...environmentRequest,
        systemId,
        isActive: existingAddresses.size === 0 && index === 0,
      }));
      existingAddresses.add(normalizedAddress.toLowerCase());
    }
  }

  private async ensureInternalEnvironment(
    candidates: EnvironmentCandidate[],
    specificationGroup: SpecificationGroup,
    systemId: string,
    existingEnvironments: Environment[],
    existingAddresses: Set<string>,
  ): Promise<void> {
    const primaryCandidate = candidates[0];
    const normalizedAddress = this.normalizeEnvironmentAddress(
      primaryCandidate.address,
    );
    if (!normalizedAddress) {
      return;
    }

    if (this.isDuplicateAddress(existingAddresses, normalizedAddress)) {
      return;
    }

    const environmentRequest = this.buildEnvironmentRequest(
      specificationGroup.name,
      primaryCandidate,
      normalizedAddress,
      0,
    );

    if (existingEnvironments.length === 0) {
      await saveImportedEnvironment(normalizedAddress, () => this.environmentService.createEnvironment({
        ...environmentRequest,
        systemId,
        isActive: true,
      }));
      return;
    }

    const targetEnvironment = existingEnvironments[0];
    const currentAddress = this.normalizeEnvironmentAddress(
      targetEnvironment.address,
    );
    if (!currentAddress) {
      await saveImportedEnvironment(normalizedAddress, () => this.environmentService.updateEnvironment(
        systemId,
        targetEnvironment.id,
        {
          name: environmentRequest.name,
          address: normalizedAddress,
          sourceType: environmentRequest.sourceType,
          properties: environmentRequest.properties,
        },
      ));
    }
  }

  private buildExistingAddressSet(environments: Environment[]): Set<string> {
    return new Set(
      environments
        .map((env) => this.normalizeEnvironmentAddress(env.address))
        .filter((value): value is string => Boolean(value))
        .map((value) => value.toLowerCase()),
    );
  }

  private isDuplicateAddress(existing: Set<string>, address: string): boolean {
    return existing.has(address.toLowerCase());
  }

  private buildEnvironmentRequest(
    specificationGroupName: string,
    candidate: EnvironmentCandidate,
    normalizedAddress: string,
    index: number,
  ): EnvironmentServiceRequest {
    return {
      name: this.buildEnvironmentName(
        specificationGroupName,
        candidate,
        normalizedAddress,
        index,
      ),
      address: normalizedAddress,
      description: this.buildEnvironmentDescription(specificationGroupName),
      sourceType: this.resolveEnvironmentSourceType(candidate.protocol),
      properties: this.resolveEnvironmentProperties(candidate.protocol),
    };
  }

  private resolveEnvironmentSourceType(protocol?: string): string {
    const normalized = protocol?.toUpperCase();
    if (normalized === "MAAS" || normalized === "MAAS_BY_CLASSIFIER") {
      return "MAAS_BY_CLASSIFIER";
    }
    return "MANUAL";
  }

  private resolveEnvironmentProperties(
    protocol?: string,
  ): Record<string, string> | undefined {
    const normalized = protocol?.toUpperCase();
    if (normalized === "MAAS" || normalized === "MAAS_BY_CLASSIFIER") {
      return {};
    }
    if (!protocol) {
      return undefined;
    }
    const defaults =
      EnvironmentDefaultProperties.getDefaultProperties(protocol);
    return Object.keys(defaults).length > 0 ? defaults : undefined;
  }

  private buildEnvironmentName(
    specificationGroupName: string,
    candidate: EnvironmentCandidate,
    fallbackAddress: string,
    index: number,
  ): string {
    const name = candidate.name?.trim();
    if (name) {
      return name;
    }
    const suffix = index > 0 ? ` #${index + 1}` : "";
    return (
      `Environment for ${specificationGroupName}${suffix}`.trim() ||
      fallbackAddress
    );
  }

  private buildEnvironmentDescription(specificationGroupName: string): string {
    return `Environment for API group ${specificationGroupName}`;
  }

  private buildGrpcFallbackCandidates(
    system: IntegrationSystem,
    specificationGroup: SpecificationGroup,
  ): EnvironmentCandidate[] {
    const protocol = system.protocol?.toLowerCase();
    if (protocol !== "grpc") {
      return [];
    }
    return [
      {
        name: `${specificationGroup.name} gRPC endpoint`,
        address: "grpc://localhost:50051",
        protocol: "GRPC",
      },
    ];
  }

  private normalizeEnvironmentAddress(
    address: string | undefined | null,
  ): string | null {
    if (!address || typeof address !== "string") {
      return null;
    }
    const trimmed = address.trim();
    if (!trimmed) {
      return null;
    }
    if (trimmed === "/") {
      return trimmed;
    }
    return trimmed.replace(/\/+$/, "");
  }

  private convertToApiSpecificationType(
    protocol: string | undefined,
  ): ApiSpecificationType | undefined {
    if (!protocol) {
      return undefined;
    }
    const upperProtocol = protocol.toUpperCase();
    switch (upperProtocol) {
      case "HTTP":
      case "HTTPS":
        return ApiSpecificationType.HTTP;
      case "SOAP":
        return ApiSpecificationType.SOAP;
      case "GRAPHQL":
        return ApiSpecificationType.GRAPHQL;
      case "GRPC":
        return ApiSpecificationType.GRPC;
      case "AMQP":
      case "RABBIT":
        return ApiSpecificationType.AMQP;
      case "MQTT":
        return ApiSpecificationType.MQTT;
      case "KAFKA":
        return ApiSpecificationType.KAFKA;
      case "REDIS":
        return ApiSpecificationType.REDIS;
      case "NATS":
        return ApiSpecificationType.NATS;
      case "ASYNC":
      case "ASYNCAPI":
        return ApiSpecificationType.ASYNC;
      default:
        return undefined;
    }
  }

  private buildImportErrorMessage(error: unknown): string {
    const rawMessage =
      error instanceof Error
        ? error.message
        : error
          ? String(error)
          : "Unknown error";
    if (!rawMessage) {
      return "Unsupported specification format: unable to detect protocol";
    }
    if (
      /unsupported protocol/i.test(rawMessage) ||
      /protocol:\s*null/i.test(rawMessage)
    ) {
      return "Unsupported specification format: unable to detect protocol";
    }
    return rawMessage;
  }

  private async buildWsdlAdditionalDocumentsForImport(
    mainFile: File,
    allFiles: File[],
  ): Promise<Array<{ uri: string; content: string }>> {
    if (!allFiles || allFiles.length === 0) {
      return [];
    }

    const mainPath = normalizePath(mainFile.name);
    const documents: Array<{ uri: string; content: string }> = [];

    for (const candidate of allFiles) {
      const candidatePath = normalizePath(candidate.name);
      if (candidatePath === mainPath) {
        continue;
      }
      const extension = SpecificationTypeDetector.fileExtension(candidate.name);
      if (![".wsdl", ".xsd", ".xml"].includes(extension)) {
        continue;
      }
      try {
        const candidateContent = await SpecificationTypeDetector.readSource(candidate);
        documents.push({
          uri: candidatePath,
          content: candidateContent,
        });
      } catch (error) {
        console.error(
          `[SpecificationImportService] Error reading WSDL dependency ${candidate.name}:`,
          error,
        );
      }
    }

    if (documents.length === 0) {
      console.log(
        "[SpecificationImportService] No WSDL dependencies detected for",
        mainPath,
      );
    } else {
      console.log(
        "[SpecificationImportService] Resolved WSDL dependencies for",
        mainPath,
        documents.map(({ uri }) => uri),
      );
    }

    return documents;
  }
}


async function uniqueSources(files: File[]): Promise<File[]> {
  const sources = new Map<string, File>();
  for (const file of files) {
    const path = normalizePath(file.name);
    const previous = sources.get(path);
    if (!previous) {
      sources.set(path, file);
      continue;
    }
    const original = new Uint8Array(await previous.arrayBuffer());
    const duplicate = new Uint8Array(await file.arrayBuffer());
    if (original.length !== duplicate.length || original.some((byte, index) => byte !== duplicate[index])) {
      throw new Error(`Two uploaded files use the path "${path}". Select files with distinct relative paths and update their references.`);
    }
  }
  return [...sources.values()];
}

async function saveImportedEnvironment(address: string, save: () => Promise<unknown>): Promise<void> {
  try {
    await save();
  } catch {
    let endpoint: string;
    try {
      endpoint = new URL(address.includes("://") ? address : `https://${address}`).host;
    } catch {
      endpoint = "";
    }
    const target = endpoint ? ` for "${endpoint}"` : "";
    throw new Error(`Could not save an environment${target}. Add or update the environment in the service.`);
  }
}
