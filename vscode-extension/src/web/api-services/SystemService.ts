import type { IntegrationSystem } from "@netcracker/qip-ui";
import { Uri } from "vscode";
import { fileApi } from "../response/file/fileApiProvider";
import { FILE_EXTENSIONS, hasFileExtension } from "../response/file/fileExtensions";
import { serviceSchema } from "../response/file/serviceFiles";
import { getMainService } from "../response/serviceApiRead";
import { serviceDetails } from "../response/serviceDetails";
import { getCipDocumentSchemaType } from "../services/cipSchemas";
import { LabelUtils } from "./LabelUtils";

/**
 * Service for managing integration systems
 * Provides functionality for reading and managing systems from files
 */
export class SystemService {
  constructor(private readonly serviceFile?: Uri) {}

  /**
   * Get system by ID from service file
   */
  async getSystemById(systemId: string): Promise<IntegrationSystem | null> {
    try {
      const serviceFileUri = await this.findServiceFileUri(systemId);
      const service = await getMainService(serviceFileUri);
      if (service.id === systemId) {
        return { ...serviceDetails(service, serviceFileUri), internalServiceName: "" };
      }
      console.log(`[SystemService] System with id ${systemId} not found`);
      return null;
    } catch (error) {
      console.error(`[SystemService] Error getting system ${systemId}:`, error);
      return null;
    }
  }

  /**
   * Get raw service object by ID (with content structure)
   */
  async getRawServiceById(systemId: string): Promise<any | null> {
    try {
      const serviceFileUri = await this.findServiceFileUri(systemId);
      const service = await fileApi.parseFile(serviceFileUri);
      if (service && service.id === systemId) {
        return service;
      }
      return null;
    } catch (error) {
      console.error(
        `[SystemService] Error getting raw service ${systemId}:`,
        error,
      );
      return null;
    }
  }

  /**
   * Save system to file
   */
  async saveSystem(system: IntegrationSystem): Promise<void> {
    try {
      const serviceFileUri = await this.findServiceFileUri(system.id);

      const service = await fileApi.getMainService(serviceFileUri);
      service.content ??= {};
      if (!getCipDocumentSchemaType(service.$schema ?? "")?.endsWith("_SERVICE")) {
        service.content.integrationSystemType = system.type;
      } else {
        if (system.type) {
          service.$schema = serviceSchema(system.type);
        }
        delete service.content.integrationSystemType;
      }
      service.content.protocol = system.protocol?.toUpperCase() || undefined;
      service.content.extendedProtocol = system.extendedProtocol;
      service.content.specification = system.specification;
      service.content.labels = LabelUtils.fromEntityLabels(system.labels ?? []);

      await fileApi.writeMainService(serviceFileUri, service);
    } catch (error) {
      console.error(
        `[SystemService] Failed to save system ${system.id}:`,
        error,
      );
      throw error;
    }
  }

  async saveSystemProtocol(system: IntegrationSystem): Promise<void> {
    const uri = await this.findServiceFileUri(system.id);
    await fileApi.writeMainService(uri, (service) => {
      service.content ??= {};
      service.content.protocol = system.protocol;
      service.content.extendedProtocol = system.extendedProtocol;
    });
  }

  async findServiceFileUri(systemId: string): Promise<Uri> {
    if (this.serviceFile && hasFileExtension(this.serviceFile, FILE_EXTENSIONS.service)) {
      if ((await fileApi.parseFile(this.serviceFile))?.id !== systemId) {
        throw new Error(`The selected service no longer matches "${systemId}". Reopen the service and retry.`);
      }
      return this.serviceFile;
    }
    return await fileApi.findFileById(systemId, FILE_EXTENSIONS.service);
  }
}
