import { isProtoFile, readContent, selectImportSources, type ImportOptions } from "./selectImportSources";

import type { APIOperation } from "@netcracker/qip-schemas";
import type { Specification, SpecificationGroup } from "@netcracker/qip-ui";
import { SpecificationTypeDetector } from "../services/SpecificationTypeDetector";
import { ApiSpecificationType } from "./importApiTypes";
import {
  AsyncApiSpecificationParser,
  GraphQLSpecificationParser,
  OpenApiSpecificationParser,
  ProtoSpecificationParser,
  SoapSpecificationParser,
} from "./parsers";
import { type OpenApiSourceCache } from "./parsers/bundleOpenApiSources";
import type { OpenApiOperationLocation } from "./parsers/parserTypes";
import type { ProtoData } from "./parsers/proto/ProtoTypes";
import type { WsdlResource } from "./parsers/soap/WsdlLoader";
import { normalizePath } from "./pathUtils";

export interface EnvironmentCandidate {
  name?: string;
  address: string;
  protocol?: string;
}

/**
 * Service for processing specification files
 */
export class SpecificationProcessorService {
  /**
   * Process specification files
   */
  async processSpecificationFiles(
    specificationGroup: SpecificationGroup,
    files: File[],
    systemId?: string,
    contentCache?: Map<string, Promise<string>>,
  ): Promise<string[]> {
    const { warnings } = await this.processSpecificationFilesWithSources(
      specificationGroup,
      files,
      systemId,
      contentCache,
    );
    return warnings;
  }

  async processSpecificationFilesWithSources(
    specificationGroup: SpecificationGroup,
    files: File[],
    systemId?: string,
    contentCache?: Map<string, Promise<string>>,
    resolveApiId = (_version: string, candidate: string) => candidate,
    options?: ImportOptions,
  ): Promise<{ warnings: string[]; sourcesByApi: Map<string, File[]>; firstSelectedApi?: Specification }> {
    const cache = contentCache ?? new Map<string, Promise<string>>();
    const documents = options?.documents ?? new Map<File, any>();
    const warnings: string[] = [];
    const sourcesByApi = new Map<string, File[]>();
    const archiveUpload = options?.archiveUpload ?? false;
    const versionFallback = options?.nextAutomaticVersion;
    const { selectedRoots, openApiCache } = await selectImportSources(files, cache, documents, options);
    const allocatedVersions = new Set<string>(
      selectedRoots
        .map(({ explicitVersion }) => explicitVersion)
        .filter((version): version is string => version !== undefined),
    );
    const orderedRoots = [
      ...selectedRoots.filter(({ explicitVersion }) => explicitVersion !== undefined),
      ...selectedRoots.filter(({ explicitVersion }) => explicitVersion === undefined),
    ];
    const allocateAutomaticVersion = () => {
      const candidate = versionFallback?.();
      if (candidate && !allocatedVersions.has(candidate)) {
        allocatedVersions.add(candidate);
        return candidate;
      }
      let sequence = 1;
      while (allocatedVersions.has(`${sequence}.0.0`)) {
        sequence++;
      }
      const version = `${sequence}.0.0`;
      allocatedVersions.add(version);
      return version;
    };
    let firstSelectedApi: Specification | undefined;
    for (const { file, specificationType, sources, explicitVersion } of orderedRoots) {
      const version = explicitVersion ?? allocateAutomaticVersion();
      const candidateId = this.buildSpecificationId(systemId, specificationGroup.name, version);
      const specificationId = resolveApiId(version, candidateId);
      const operations = await this.parseOperations(file, specificationType, specificationId, {
        allFiles: sources,
        contentCache: cache,
        warnings,
        requireImports: true,
        openApiCache,
        strictWsdlPaths: archiveUpload,
        metadataOnly: options?.metadataOnly,
        asyncProtocol: options?.asyncProtocol,
        documents,
      });
      if (specificationType === ApiSpecificationType.GRPC && operations.length === 0) {
        throw new Error(
          `No gRPC operations detected in ${file.name}. Ensure the proto file declares at least one RPC method.`,
        );
      }
      const specification = this.createSpecificationEntity(
        file,
        specificationGroup,
        specificationId,
        version,
        operations,
      );
      specificationGroup.specifications.push(specification);
      sourcesByApi.set(specificationId, sources);
      if (file === selectedRoots[0].file) {
        firstSelectedApi = specification;
      }
    }
    if (!specificationGroup.specifications.length) {
      throw new Error("No API specification was found in the selected files");
    }
    return { warnings, sourcesByApi, firstSelectedApi };
  }

  private buildSpecificationId(systemId: string | undefined, groupName: string, version: string): string {
    return systemId ? `${systemId}-${groupName}-${version}` : crypto.randomUUID();
  }

  private createSpecificationEntity(
    file: File,
    specificationGroup: SpecificationGroup,
    specificationId: string,
    version: string,
    operations: Specification["operations"],
  ): Specification {
    return {
      id: specificationId,
      name: version,
      description: `Specification for ${file.name}`,
      specificationGroupId: specificationGroup.id,
      systemId: specificationGroup.systemId,
      version,
      deprecated: false,
      source: file.name,
      operations: operations || [],
    };
  }

  /**
   * Detect protocol from specification data
   */
  detectProtocolFromSpecification(specData: any): string | null {
    if (!specData) {
      return null;
    }

    if (specData.type === "WSDL") {
      return "soap";
    }

    if (specData.swagger || specData.openapi) {
      return "http";
    }

    if (specData.asyncapi) {
      const protocol =
        specData.info?.["x-protocol"]?.toLowerCase() ||
        specData.servers?.main?.protocol?.toLowerCase() ||
        (specData.servers && Object.keys(specData.servers).length > 0
          ? (Object.values(specData.servers)[0] as any)?.protocol?.toLowerCase()
          : null);
      return protocol || null;
    }

    return null;
  }

  /**
   * Extract address from specification data
   */
  extractEnvironmentCandidates(
    specData: any,
    serviceProtocol?: string,
    sourceName?: string,
  ): EnvironmentCandidate[] {
    if (!specData) {
      return [];
    }

    const candidates: EnvironmentCandidate[] = [];

    if (specData.type === "WSDL" && Array.isArray(specData.endpoints)) {
      specData.endpoints.forEach((endpoint: any) => {
        const normalizedAddress = this.normalizeEnvironmentAddress(endpoint?.address);
        if (normalizedAddress) {
          candidates.push({
            name: endpoint?.endpointName || endpoint?.serviceName,
            address: normalizedAddress,
            protocol: "SOAP",
          });
        }
      });
    }

    if (specData.openapi || specData.swagger) {
      const openApiCandidates = this.extractOpenApiServers(specData);
      candidates.push(...openApiCandidates);
    }

    if (specData.asyncapi) {
      const selection = SpecificationTypeDetector.extractAsyncEnvironmentServers(
        specData,
        serviceProtocol,
        sourceName,
      );
      const protocol = this.resolveProtocolName(selection.protocol);
      const initialCandidateCount = candidates.length;
      for (const { name, url } of selection.servers) {
        const address = this.normalizeEnvironmentAddress(url);
        if (address) {
          candidates.push({ name, address, protocol });
        }
      }

      if (
        candidates.length === initialCandidateCount &&
        selection.protocol === SpecificationTypeDetector.extractAsyncProtocolName({ info: specData.info })
      ) {
        const address = this.normalizeEnvironmentAddress(
          AsyncApiSpecificationParser.extractAddressFromAsyncApiData(specData),
        );
        if (address) {
          candidates.push({ address, protocol });
        }
      }
    }

    return this.deduplicateEnvironmentCandidates(candidates);
  }

  private async buildWsdlAdditionalDocuments(
    mainFile: File,
    allFiles?: File[],
    cache?: Map<string, Promise<string>>,
  ): Promise<WsdlResource[]> {
    if (!allFiles || allFiles.length === 0) {
      return [];
    }

    const mainPath = normalizePath(mainFile.name);
    const documents: WsdlResource[] = [];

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
        const content = await SpecificationTypeDetector.readSource(candidate, cache);
        documents.push({ uri: candidatePath, content });
      } catch {
        documents.push({
          uri: candidatePath,
          content: "",
          sourceError: new Error(
            `Cannot decode WSDL source "${candidatePath}". Save it in its declared XML encoding and retry.`,
          ),
        });
      }
    }

    if (documents.length === 0) {
      console.log("[SpecificationProcessorService] No WSDL dependencies detected for", mainPath);
    } else {
      console.log(
        "[SpecificationProcessorService] Resolved WSDL dependencies for",
        mainPath,
        documents.map(({ uri }) => uri),
      );
    }

    return documents;
  }

  private extractOpenApiServers(specData: any): EnvironmentCandidate[] {
    const candidates: EnvironmentCandidate[] = [];

    if (Array.isArray(specData.servers) && specData.servers.length > 0) {
      specData.servers.forEach((server: any, index: number) => {
        const url = this.buildOpenApiServerUrl(server);
        const normalizedAddress = this.normalizeEnvironmentAddress(url);
        if (normalizedAddress) {
          const name = server?.description || server?.name || specData.info?.title || `Server ${index + 1}`;
          candidates.push({
            name,
            address: normalizedAddress,
            protocol: this.resolveProtocolName(
              server?.protocol || specData.info?.["x-protocol"] || specData.protocol,
            ),
          });
        }
      });
    } else if (specData.swagger && specData.host) {
      const schemes =
        Array.isArray(specData.schemes) && specData.schemes.length > 0 ? specData.schemes : ["https"];
      const basePath = typeof specData.basePath === "string" ? specData.basePath : "";
      schemes.forEach((scheme: string) => {
        const url = `${scheme}://${specData.host}${basePath}`;
        const normalizedAddress = this.normalizeEnvironmentAddress(url);
        if (normalizedAddress) {
          candidates.push({
            name: specData.info?.title || specData.host,
            address: normalizedAddress,
            protocol: scheme.toUpperCase(),
          });
        }
      });
    }

    return candidates;
  }

  private buildOpenApiServerUrl(server: any): string | undefined {
    if (!server?.url || typeof server.url !== "string") {
      return undefined;
    }
    let resolvedUrl = server.url;
    const variables = server.variables && typeof server.variables === "object" ? server.variables : undefined;
    if (variables) {
      Object.entries(variables).forEach(([key, value]: [string, any]) => {
        const token = `{${key}}`;
        if (resolvedUrl.includes(token)) {
          resolvedUrl = resolvedUrl.replaceAll(token, value?.default ?? "");
        }
      });
    }
    return resolvedUrl;
  }

  private normalizeEnvironmentAddress(value: string | undefined | null): string | null {
    if (!value || typeof value !== "string") {
      return null;
    }
    const trimmed = value.trim();
    if (!trimmed) {
      return null;
    }
    if (trimmed === "/") {
      return trimmed;
    }
    return trimmed.replace(/\/+$/, "");
  }

  private deduplicateEnvironmentCandidates(candidates: EnvironmentCandidate[]): EnvironmentCandidate[] {
    const map = new Map<string, EnvironmentCandidate>();
    candidates.forEach((candidate) => {
      const key = candidate.address.toLowerCase();
      if (!map.has(key)) {
        map.set(key, candidate);
      }
    });
    return Array.from(map.values());
  }

  private resolveProtocolName(protocol: unknown): string | undefined {
    if (typeof protocol !== "string") {
      return undefined;
    }
    const trimmed = protocol.trim();
    return trimmed ? trimmed.toUpperCase() : undefined;
  }

  /**
   * Create operations from file based on specification type
   */
  async createOperationsFromFile(
    file: File,
    specificationType: ApiSpecificationType,
    specificationId: string,
    allFiles?: File[],
    contentCache?: Map<string, Promise<string>>,
    warnings?: string[],
    openApiOperation?: OpenApiOperationLocation,
    requireWsdlImports = false,
    openApiCache?: OpenApiSourceCache,
    strictWsdlPaths = false,
    storedSourceOptions?: {
      allowFlatWsdlSources?: boolean;
      wsdlReadErrors?: ReadonlyMap<string, Error>;
      asyncProtocol?: string;
    },
  ): Promise<any[]> {
    return this.parseOperations(file, specificationType, specificationId, {
      allFiles,
      contentCache,
      warnings,
      openApiOperation,
      requireImports: requireWsdlImports,
      openApiCache,
      strictWsdlPaths,
      ...storedSourceOptions,
    });
  }

  async parseOperations(
    file: File,
    specificationType: ApiSpecificationType,
    specificationId: string,
    options: {
      allFiles?: File[];
      contentCache?: Map<string, Promise<string>>;
      warnings?: string[];
      openApiOperation?: OpenApiOperationLocation;
      requireImports?: boolean;
      openApiCache?: OpenApiSourceCache;
      strictWsdlPaths?: boolean;
      metadataOnly?: boolean;
      selected?: { path?: string; method?: string; name?: string };
      documents?: Map<File, any>;
      allowFlatWsdlSources?: boolean;
      wsdlReadErrors?: ReadonlyMap<string, Error>;
      asyncProtocol?: string;
    },
  ): Promise<any[]> {
    const {
      allFiles,
      contentCache,
      warnings,
      openApiOperation,
      requireImports = false,
      openApiCache,
      strictWsdlPaths = false,
    } = options;
    try {
      const content = await readContent(file, contentCache);
      if (!content) {
        throw new Error(`Unable to read specification content from ${file.name}`);
      }

      const actualSpecificationType =
        specificationType === ApiSpecificationType.HTTP &&
        !options.documents &&
        !options.selected &&
        SpecificationTypeDetector.parse(content)?.asyncapi
          ? ApiSpecificationType.ASYNC
          : specificationType;

      switch (actualSpecificationType) {
        case ApiSpecificationType.SOAP: {
          const additionalDocuments = await this.buildWsdlAdditionalDocuments(file, allFiles, contentCache);
          for (const [uri, sourceError] of options.wsdlReadErrors ?? []) {
            additionalDocuments.push({ uri, content: "", sourceError });
          }
          const wsdlData = await SoapSpecificationParser.parseWsdlContent(content, {
            fileName: file.name,
            additionalDocuments,
            requireImports,
            strictRelativePaths: strictWsdlPaths,
            allowFlatSources: options.allowFlatWsdlSources,
            qualifyBindings: strictWsdlPaths,
          });
          options.documents?.set(file, wsdlData);
          return SoapSpecificationParser.createOperationsFromWsdl(wsdlData, specificationId, {
            distinctBindings: true,
            metadataOnly: options.metadataOnly,
            selectedName: options.selected?.name,
          });
        }

        case ApiSpecificationType.GRPC: {
          const protoData = await this.parseProtobuf(file, allFiles, contentCache, content, requireImports);
          return ProtoSpecificationParser.createOperationsFromProto(protoData, specificationId, options.selected?.method);
        }

        case ApiSpecificationType.GRAPHQL: {
          const graphqlFiles = (allFiles ?? []).filter(
            (candidate) =>
              SpecificationTypeDetector.detectByExtension(
                SpecificationTypeDetector.fileExtension(candidate.name),
              ) === ApiSpecificationType.GRAPHQL,
          );
          let graphqlData = options.documents?.get(file);
          if (!graphqlData && graphqlFiles.length > 1) {
            const sorted = [...graphqlFiles].sort((a, b) =>
              normalizePath(a.name).localeCompare(normalizePath(b.name)),
            );
            const documents = await Promise.all(
              sorted.map(async (candidate) => ({
                path: normalizePath(candidate.name),
                content: candidate === file ? content : ((await readContent(candidate, contentCache)) ?? ""),
              })),
            );
            graphqlData = await GraphQLSpecificationParser.parseGraphQLDocuments(documents);
          } else if (!graphqlData) {
            graphqlData = await GraphQLSpecificationParser.parseGraphQLContent(
              content,
              normalizePath(file.name),
            );
          }
          return GraphQLSpecificationParser.createOperationsFromGraphQL(graphqlData, specificationId, {
            uniqueOperationIds: true,
          });
        }

        case ApiSpecificationType.HTTP: {
          // For OpenAPI, use OpenApiSpecificationParser directly
          const openApiData = await OpenApiSpecificationParser.parseOpenApiContent(
            content,
            warnings,
            normalizePath(file.name),
            openApiCache ? [] : await this.loadAdditionalDocuments(file, allFiles, contentCache),
            openApiOperation,
            openApiCache,
          );
          return OpenApiSpecificationParser.createOperationsFromOpenApi(
            openApiData,
            specificationId,
            openApiOperation,
            options.metadataOnly,
          );
        }

        case ApiSpecificationType.ASYNC: {
          const asyncApiData = await AsyncApiSpecificationParser.parseAsyncApiContent(
            content,
            options.documents?.get(file),
          );
          return AsyncApiSpecificationParser.createOperationsFromAsyncApi(asyncApiData, specificationId, {
            allocateAmqpChannelIds: true,
            selectedChannel: options.selected?.path ?? undefined,
            protocol: options.asyncProtocol,
          });
        }

        default:
          throw new Error(`Unsupported specification type ${specificationType} for ${file.name}`);
      }
    } catch (error) {
      console.error("[SpecificationProcessorService] Failed to create operations:", error);
      throw error instanceof Error ? error : new Error("Failed to create operations");
    }
  }

  private async parseProtobuf(
    main: File,
    files?: File[],
    cache?: Map<string, Promise<string>>,
    content?: string,
    requireRootRelativeImports = false,
  ): Promise<ProtoData> {
    const source = content ?? (await readContent(main, cache));
    if (!source) {
      throw new Error(`Unable to read specification content from ${main.name}`);
    }
    const protoFiles = files?.filter((file) => isProtoFile(file));
    return await ProtoSpecificationParser.parseProtoContent(
      source,
      normalizePath(main.name),
      await this.loadAdditionalDocuments(main, protoFiles, cache),
      { requireRootRelativeImports, requireImports: requireRootRelativeImports },
    );
  }

  getSpecificationFormat(file: File, content: string, parsed: any): APIOperation["type"] {
    if (SpecificationTypeDetector.isWsdlContent(content)) {
      return "wsdl";
    }
    switch (SpecificationTypeDetector.detectByExtension(SpecificationTypeDetector.fileExtension(file.name))) {
      case ApiSpecificationType.SOAP:
        return "wsdl";
      case ApiSpecificationType.GRAPHQL:
        return "graphql";
      case ApiSpecificationType.GRPC:
        return "protobuf";
    }
    if (SpecificationTypeDetector.isAsyncApi(parsed)) {
      return "asyncapi";
    }
    return "openapi";
  }

  private async loadAdditionalDocuments(main: File, files?: File[], cache?: Map<string, Promise<string>>) {
    return await Promise.all(
      (files ?? [])
        .filter((file) => file !== main)
        .map(async (file) => ({
          path: normalizePath(file.name),
          text: (await readContent(file, cache)) ?? "",
        })),
    );
  }
}
