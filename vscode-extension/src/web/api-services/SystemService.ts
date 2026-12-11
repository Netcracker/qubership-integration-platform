import { Uri } from "vscode";
import type { IntegrationSystem } from "@netcracker/qip-ui";
import { fileApi } from "../response/file/fileApiProvider";
import { getMainService } from "../response/serviceApiRead";
import { FILE_EXTENSIONS } from "../response/file/fileExtensions";
import { LabelUtils } from "./LabelUtils";
import { getCipDocumentSchemaType } from "../services/cipSchemas";
import { getServiceType, serviceSchema } from "../response/file/serviceFiles";

/**
 * Service for managing integration systems
 * Provides functionality for reading and managing systems from files
 */
export class SystemService {
  constructor() {}

  /**
   * Get system by ID from service file
   */
  async getSystemById(systemId: string): Promise<IntegrationSystem | null> {
    try {
      const serviceFileUri = await this.findServiceFileUri(systemId);
      const service = await getMainService(serviceFileUri);
      if (service.id === systemId) {
        return {
          id: service.id,
          name: service.name,
          description: service.content?.description || "",
          activeEnvironmentId: service.content?.activeEnvironmentId || "",
          type: getServiceType(service, serviceFileUri) as IntegrationSystem["type"],
          internalServiceName: "",
          protocol: service.content?.protocol || "",
          extendedProtocol: service.content?.extendedProtocol || "",
          specification: service.content?.specification || "",
          labels: LabelUtils.toEntityLabels(service.content?.labels || []),
        };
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

  private async findServiceFileUri(systemId: string): Promise<Uri> {
    const ext = FILE_EXTENSIONS;
    return await fileApi.findFileById(systemId, ext.service);
  }
}
