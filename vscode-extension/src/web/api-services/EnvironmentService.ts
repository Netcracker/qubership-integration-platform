import type { Environment } from "@netcracker/qip-ui";
import { EnvironmentServiceRequest } from "./servicesTypes";
import { fileApi } from "../response/file/fileApiProvider";
import { FILE_EXTENSIONS } from "../response/file/fileExtensions";
import { SystemService } from "./SystemService";
import { LabelUtils } from "./LabelUtils";
import { EnvironmentDefaultProperties } from "./EnvironmentDefaultProperties";

/**
 * Service for managing environments
 * Handles CRUD operations for environments within systems
 */
export class EnvironmentService {
  private systemService: SystemService;

  constructor() {
    this.systemService = new SystemService();
  }

  /**
   * Get all environments for a system
   */
  async getEnvironmentsForSystem(systemId: string): Promise<Environment[]> {
    try {
      const system = await this.systemService.getRawServiceById(systemId);
      if (!system) {
        return [];
      }

      return system.content?.environments || [];
    } catch (error) {
      return [];
    }
  }

  /**
   * Create a new environment
   */
  async createEnvironment(
    request: EnvironmentServiceRequest,
  ): Promise<Environment> {
    try {
      // Get system protocol for default properties
      const { systemId } = request;
      if (!systemId) {
        throw new Error("System id is required to create environment");
      }

      const system = await this.systemService.getRawServiceById(systemId);
      if (!system) {
        throw new Error(`System not found: ${systemId}`);
      }

      const protocol = system.content?.protocol || "";
      const defaultProperties =
        EnvironmentDefaultProperties.getDefaultProperties(protocol);

      const requestedSourceType = request.sourceType || "MANUAL";
      const requestedProperties = request.properties;
      const mergedProperties = requestedProperties
        ? { ...defaultProperties, ...requestedProperties }
        : defaultProperties;

      const environment: Environment = {
        id: crypto.randomUUID(),
        name: request.name,
        address: request.address,
        description: request.description || "",
        sourceType: requestedSourceType as any,
        systemId,
        properties: mergedProperties,
        labels: LabelUtils.toEntityLabels([]),
      };

      await this.updateSystem(systemId, (current) => {
        current.content ??= {};
        const environments = current.content.environments ??= [];
        environments.push(environment);
        if (request.isActive || environments.length === 1) {
          current.content.activeEnvironmentId = environment.id;
        }
      });
      return environment;
    } catch (error) {
      throw new Error(
        `Failed to create environment: ${error instanceof Error ? error.message : "Unknown error"}`,
      );
    }
  }

  /**
   * Update an existing environment
   */
  async updateEnvironment(
    systemId: string,
    environmentId: string,
    updates: Partial<EnvironmentServiceRequest>,
  ): Promise<Environment | null> {
    try {
      const system = await this.systemService.getRawServiceById(systemId);
      if (!system || !system.content?.environments) {
        return null;
      }

      let updatedEnvironment: Environment | null = null;
      await this.updateSystem(systemId, (current) => {
        const environments: Environment[] = current.content?.environments ?? [];
        const index = environments.findIndex(({ id }) => id === environmentId);
        if (index !== -1) {
          const environment = { ...environments[index], ...updates } as Environment;
          environments[index] = environment;
          updatedEnvironment = environment;
          if (updates.isActive) {
            current.content.activeEnvironmentId = environmentId;
          }
        }
      });

      return updatedEnvironment;
    } catch (error) {
      throw new Error(
        `Failed to update environment: ${error instanceof Error ? error.message : "Unknown error"}`,
      );
    }
  }

  /**
   * Delete an environment
   */
  async deleteEnvironment(
    systemId: string,
    environmentId: string,
  ): Promise<boolean> {
    try {
      const system = await this.systemService.getRawServiceById(systemId);
      if (!system || !system.content?.environments) {
        return false;
      }

      let deleted = false;
      await this.updateSystem(systemId, (current) => {
        const environments: Environment[] = current.content?.environments ?? [];
        const index = environments.findIndex(({ id }) => id === environmentId);
        if (index !== -1) {
          environments.splice(index, 1);
          if (current.content.activeEnvironmentId === environmentId) {
            current.content.activeEnvironmentId = environments[0]?.id ?? "";
          }
          deleted = true;
        }
      });

      return deleted;
    } catch (error) {
      throw new Error(
        `Failed to delete environment: ${error instanceof Error ? error.message : "Unknown error"}`,
      );
    }
  }

  private async updateSystem(systemId: string, update: (service: any) => void): Promise<void> {
    const uri = await fileApi.findFileById(systemId, FILE_EXTENSIONS.service);
    await fileApi.writeMainService(uri, update);
  }
}
