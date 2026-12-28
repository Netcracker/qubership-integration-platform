import type { IntegrationSystem, SpecificationGroup } from "@netcracker/qip-ui";
import { Uri } from "vscode";
import { validateAllowedSystemProtocol } from "../response";
import { withServiceChange } from "../response/file/writeYamlChanges";
import { ProtocolDetectorService } from "../services/ProtocolDetectorService";
import { SpecificationTypeDetector, type SourceProtocol } from "../services/SpecificationTypeDetector";
import { ApiSourceWriter, resolveSpecificationSourceFile } from "./ApiSourceWriter";
import { EnvironmentService } from "./EnvironmentService";
import {
  ApiSpecificationType,
  sourceFormat,
  ImportSpecificationGroupRequest,
  ImportSpecificationResult,
  SerializedFile,
} from "./importApiTypes";
import { ImportedEnvironments } from "./ImportedEnvironments";
import { ImportProgressTracker } from "./importProgressTracker";
import { normalizePath, sameFileContent } from "./pathUtils";
import { SpecificationGroupService } from "./SpecificationGroupService";
import { SpecificationProcessorService } from "./SpecificationProcessorService";
import { SpecificationValidator } from "./SpecificationValidator";
import { SystemService } from "./SystemService";

export class SpecificationImportService {
  private progressTracker: ImportProgressTracker;
  private serviceFileUri?: Uri;
  private specificationGroupService: SpecificationGroupService;
  private specificationProcessorService: SpecificationProcessorService;
  private readonly environments: ImportedEnvironments;
  private systemService: SystemService;

  constructor(serviceFileUri?: Uri) {
    this.progressTracker = ImportProgressTracker.getInstance();
    this.serviceFileUri = serviceFileUri;
    this.specificationGroupService = new SpecificationGroupService(serviceFileUri);
    this.specificationProcessorService = new SpecificationProcessorService();
    this.systemService = new SystemService(serviceFileUri);
    this.environments = new ImportedEnvironments(
      new EnvironmentService(this.systemService),
      this.specificationProcessorService,
    );
  }

  /**
   * Import specification group
   */
  async importSpecificationGroup(
    request: ImportSpecificationGroupRequest,
  ): Promise<ImportSpecificationResult> {
    const validationResult = await this.validateImportRequest(request);
    if (!validationResult.isValid) {
      throw new Error(`Invalid import request: ${validationResult.errors.join(", ")}`);
    }

    return await this.runServiceImport(request.systemId, (system) =>
      this.runImport({
        system,
        systemId: request.systemId,
        serializedFiles: request.files || [],
        target: request.name,
        afterImport: (specificationGroup, api, data) =>
          this.environments.create(system, specificationGroup, api, request.systemId, data),
      }),
    );
  }

  async importSpecification(
    specificationGroupId: string,
    files: SerializedFile[],
    systemId: string,
  ): Promise<ImportSpecificationResult> {
    return await this.runServiceImport(systemId, async (system) => {
      const specificationGroup = await this.specificationGroupService.getSpecificationGroupById(
        specificationGroupId,
        systemId,
      );
      if (!specificationGroup) {
        throw new Error(`API group with id ${specificationGroupId} not found`);
      }

      return await this.runImport({
        system,
        systemId,
        serializedFiles: files,
        target: specificationGroup,
      });
    });
  }

  private async runServiceImport(
    systemId: string,
    importFiles: (system: IntegrationSystem) => Promise<ImportSpecificationResult>,
  ): Promise<ImportSpecificationResult> {
    const file = await this.systemService.findServiceFileUri(systemId).catch(() => undefined);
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
    target: SpecificationGroup | string;
    afterImport?: (
      specificationGroup: SpecificationGroup,
      api: SpecificationGroup["specifications"][number],
      data: unknown,
    ) => Promise<void>;
  }): Promise<ImportSpecificationResult> {
    const importId = crypto.randomUUID();
    let specificationGroupId = typeof params.target === "string" ? "" : params.target.id;
    this.progressTracker.startImportSession(importId, specificationGroupId);

    try {
      const files = await this.convertSerializedFilesToFiles(params.serializedFiles || []);
      const selectedFiles = files.filter((file): file is File => Boolean(file));
      const zipFiles = selectedFiles.filter((file) => ProtocolDetectorService.isZip(file));
      const looseCount = selectedFiles.length - zipFiles.length;
      if (zipFiles.length > 1) {
        const archiveNames = zipFiles.map((file) => `"${file.name}"`);
        throw new Error(`Upload each ZIP archive separately (${archiveNames.join(", ")}).`);
      }
      if (zipFiles.length === 1 && looseCount > 0) {
        throw new Error(`Upload ZIP archive "${zipFiles[0].name}" separately from loose files.`);
      }
      const inputGroups = await ProtocolDetectorService.extractArchiveGroups(selectedFiles);
      const archiveUpload = inputGroups.length === 1 && inputGroups[0].kind === "archive";
      const extractedFiles = await uniqueSources(inputGroups.flatMap((group) => group.files));
      const contentCache = new Map<string, Promise<string>>();
      const systemProtocol = this.convertToApiSpecificationType(params.system.protocol);
      const documents = new Map<File, any>();
      const preflight = await this.detectImportingProtocol(
        extractedFiles,
        contentCache,
        documents,
        systemProtocol ?? undefined,
      );
      let importingProtocol = preflight.protocol;
      if (!importingProtocol || !preflight.format) {
        throw new Error("Unsupported specification format: unable to detect protocol");
      }
      validateAllowedSystemProtocol(params.system.type, importingProtocol);
      SpecificationValidator.validateSpecificationProtocol(systemProtocol, importingProtocol);
      if (
        systemProtocol &&
        systemProtocol !== ApiSpecificationType.ASYNC &&
        importingProtocol !== systemProtocol
      ) {
        if (importingProtocol !== ApiSpecificationType.ASYNC) {
          throw new Error(
            `Service "${params.system.name}" uses ${systemProtocol}. Import ${importingProtocol} into a service with that protocol.`,
          );
        }
        importingProtocol = systemProtocol;
      }
      const protocol = importingProtocol;

      const { group: specificationGroup, files: serviceFiles, format } =
        await this.specificationGroupService.readImportTarget(params.systemId, params.target);
      specificationGroupId = specificationGroup.id;
      const { resolveApiId, resolveOperationId, nextAutomaticVersion } =
        this.specificationGroupService.prepareVersionImport(specificationGroup, serviceFiles, format);

      const {
        warnings: importWarnings,
        sourcesByApi,
        firstSelectedApi,
      } = await this.specificationProcessorService.processSpecificationFilesWithSources(
        specificationGroup,
        extractedFiles,
        params.systemId,
        contentCache,
        resolveApiId,
        {
          archiveUpload,
          metadataOnly: format === "api",
          nextAutomaticVersion,
          documents,
          classifications: preflight.classifications,
          asyncProtocol:
            protocol === ApiSpecificationType.AMQP || protocol === ApiSpecificationType.KAFKA
              ? protocol
              : undefined,
        },
      );

      const writer = new ApiSourceWriter(this.serviceFileUri, format);
      await writer.write(
        specificationGroup,
        sourcesByApi,
        documents,
        preflight.format,
        resolveOperationId,
        () =>
          this.specificationGroupService.appendImportedVersions(
            params.systemId,
            specificationGroup,
            () => this.ensureSystemProtocol(params.system, protocol),
            format,
          ),
      );

      if (params.afterImport) {
        const firstApi = firstSelectedApi ?? specificationGroup.specifications[0];
        try {
          const main = resolveSpecificationSourceFile(firstApi, sourcesByApi.get(firstApi.id) ?? []);
          await params.afterImport(specificationGroup, firstApi, main && documents.get(main));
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
      console.error(`[SpecificationImportService] Specification import failed:`, error);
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
  async getImportSpecificationResult(importId: string): Promise<ImportSpecificationResult> {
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
  private async validateImportRequest(request: ImportSpecificationGroupRequest): Promise<{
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
  private async convertSerializedFilesToFiles(serializedFiles: SerializedFile[]): Promise<File[]> {
    const files: File[] = [];

    for (let index = 0; index < serializedFiles.length; index++) {
      const serializedFile = serializedFiles[index];

      try {
        const file = new File([serializedFile.content], serializedFile.name, {
          type: serializedFile.type || "application/octet-stream",
        });

        files.push(file);
      } catch (error) {
        console.error(`[SpecificationImportService] Error converting file ${serializedFile.name}:`, error);
        throw new Error(`Failed to convert file ${serializedFile.name}: ${error}`);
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
    documents: Map<File, any>,
    systemProtocol?: string,
  ) {
    let selected: (SourceProtocol & { filename: string }) | undefined;
    const classifications = new Map<File, SourceProtocol | null>();
    for (const file of files) {
      const detected = await SpecificationTypeDetector.detectSource(
        file,
        contentCache,
        systemProtocol,
        documents,
      );
      classifications.set(file, detected);
      if (!detected) {
        continue;
      }
      if (selected && selected.format !== detected.format) {
        throw new Error(
          `Files "${selected.filename}" and "${file.name}" use different API formats. Import each format separately.`,
        );
      }
      if (
        selected &&
        selected.protocol !== detected.protocol &&
        selected.protocol !== ApiSpecificationType.ASYNC &&
        detected.protocol !== ApiSpecificationType.ASYNC
      ) {
        throw new Error(
          `Files "${selected.filename}" and "${file.name}" use different API protocols. Select files for one protocol.`,
        );
      }
      if (!selected || selected.protocol === ApiSpecificationType.ASYNC) {
        selected = { ...detected, filename: file.name };
      }
    }
    return {
      protocol: selected?.protocol,
      format: selected && sourceFormat(selected.format),
      classifications,
    };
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

  private syncSystemProtocol(system: IntegrationSystem, protocol: ApiSpecificationType): boolean {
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

  private convertToApiSpecificationType(protocol: string | undefined): ApiSpecificationType | undefined {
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
    const rawMessage = error instanceof Error ? error.message : error ? String(error) : "Unknown error";
    if (!rawMessage) {
      return "Unsupported specification format: unable to detect protocol";
    }
    if (/unsupported protocol/i.test(rawMessage) || /protocol:\s*null/i.test(rawMessage)) {
      return "Unsupported specification format: unable to detect protocol";
    }
    return rawMessage;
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
    if (!(await sameFileContent(previous, file))) {
      throw new Error(
        `Two uploaded files use the path "${path}". Select files with distinct relative paths and update their references.`,
      );
    }
  }
  return [...sources.values()];
}
