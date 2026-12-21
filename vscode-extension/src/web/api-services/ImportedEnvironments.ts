import type { Environment, IntegrationSystem, SpecificationGroup } from "@netcracker/qip-ui";
import { EnvironmentDefaultProperties } from "./EnvironmentDefaultProperties";
import { EnvironmentService } from "./EnvironmentService";
import type { EnvironmentServiceRequest } from "./servicesTypes";
import { IntegrationSystemType } from "./servicesTypes";
import { EnvironmentCandidate, SpecificationProcessorService } from "./SpecificationProcessorService";

export class ImportedEnvironments {
  constructor(
    private readonly environmentService: EnvironmentService,
    private readonly specificationProcessorService: SpecificationProcessorService,
  ) {}

  async create(
    system: IntegrationSystem,
    specificationGroup: SpecificationGroup,
    api: SpecificationGroup["specifications"][number],
    systemId: string,
    specData: unknown,
  ): Promise<void> {
    const rawCandidates = specData
      ? this.specificationProcessorService.extractEnvironmentCandidates(specData, system.protocol, api.source)
      : [];
    const candidates =
      rawCandidates.length > 0 ? rawCandidates : this.buildGrpcFallbackCandidates(system, specificationGroup);
    if (candidates.length === 0) {
      return;
    }

    const systemType = system.type;
    const existingEnvironments = await this.environmentService.getEnvironmentsForSystem(systemId);
    const existingAddresses = this.buildExistingAddressSet(existingEnvironments);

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

  private async createEnvironmentsForExternalSystem(
    candidates: EnvironmentCandidate[],
    specificationGroup: SpecificationGroup,
    systemId: string,
    existingAddresses: Set<string>,
  ): Promise<void> {
    for (let index = 0; index < candidates.length; index++) {
      const candidate = candidates[index];
      const normalizedAddress = this.normalizeEnvironmentAddress(candidate.address);
      if (!normalizedAddress || this.isDuplicateAddress(existingAddresses, normalizedAddress)) {
        continue;
      }

      const environmentRequest = this.buildEnvironmentRequest(
        specificationGroup.name,
        candidate,
        normalizedAddress,
        index,
      );
      await saveImportedEnvironment(normalizedAddress, () =>
        this.environmentService.createEnvironment({
          ...environmentRequest,
          systemId,
          isActive: existingAddresses.size === 0 && index === 0,
        }),
      );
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
    const normalizedAddress = this.normalizeEnvironmentAddress(primaryCandidate.address);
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
      await saveImportedEnvironment(normalizedAddress, () =>
        this.environmentService.createEnvironment({
          ...environmentRequest,
          systemId,
          isActive: true,
        }),
      );
      return;
    }

    const targetEnvironment = existingEnvironments[0];
    const currentAddress = this.normalizeEnvironmentAddress(targetEnvironment.address);
    if (!currentAddress) {
      await saveImportedEnvironment(normalizedAddress, () =>
        this.environmentService.updateEnvironment(systemId, targetEnvironment.id, {
          name: environmentRequest.name,
          address: normalizedAddress,
          sourceType: environmentRequest.sourceType,
          properties: environmentRequest.properties,
        }),
      );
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
      name: this.buildEnvironmentName(specificationGroupName, candidate, normalizedAddress, index),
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

  private resolveEnvironmentProperties(protocol?: string): Record<string, string> | undefined {
    const normalized = protocol?.toUpperCase();
    if (normalized === "MAAS" || normalized === "MAAS_BY_CLASSIFIER") {
      return {};
    }
    if (!protocol) {
      return undefined;
    }
    const defaults = EnvironmentDefaultProperties.getDefaultProperties(protocol);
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
    return `Environment for ${specificationGroupName}${suffix}`.trim() || fallbackAddress;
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

  private normalizeEnvironmentAddress(address: string | undefined | null): string | null {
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
