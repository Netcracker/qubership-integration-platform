import type { WsdlResource } from "./parsers/soap/WsdlLoader";
import type { APIOperation } from "@netcracker/qip-schemas";
import type { Specification, SpecificationGroup } from "@netcracker/qip-ui";
import { ApiSpecificationType } from "./importApiTypes";
import {
  SoapSpecificationParser,
  ProtoSpecificationParser,
  GraphQLSpecificationParser,
  OpenApiSpecificationParser,
  AsyncApiSpecificationParser,
} from "./parsers";
import { ContentParser } from "./parsers/ContentParser";
import type { ProtoData } from "./parsers/proto/ProtoTypes";
import {
  createOpenApiSourceCache,
  openApiRootPaths,
  type OpenApiSourceCache,
} from "./parsers/bundleOpenApiSources";
import type { OpenApiOperationLocation } from "./parsers/parserTypes";
import { normalizePath } from "./pathUtils";
import { SpecificationTypeDetector, type SourceProtocol } from "../services/SpecificationTypeDetector";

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
    const { warnings } = await this.processSpecificationFilesWithSources(specificationGroup, files, systemId, contentCache);
    return warnings;
  }

  async processSpecificationFilesWithSources(
    specificationGroup: SpecificationGroup,
    files: File[],
    systemId?: string,
    contentCache?: Map<string, Promise<string>>,
    resolveApiId = (_version: string, candidate: string) => candidate,
    options?: {
      archiveUpload?: boolean;
      nextAutomaticVersion?: () => string;
      asyncProtocol?: string;
      classifications?: ReadonlyMap<File, SourceProtocol | null>;
    },
  ): Promise<{ warnings: string[]; sourcesByApi: Map<string, File[]>; firstSelectedApi?: Specification }> {
    const cache = contentCache ?? new Map<string, Promise<string>>();
    const warnings: string[] = [];
    const sourcesByApi = new Map<string, File[]>();
    const archiveUpload = options?.archiveUpload ?? false;
    const versionFallback = options?.nextAutomaticVersion;
    const initialProtoFiles = files.filter((file) => this.isProtoFile(file));
    if (archiveUpload && initialProtoFiles.length > 0) {
      const normalizedProtoFiles = await this.normalizeProtoArchiveFiles(initialProtoFiles, cache);
      if (normalizedProtoFiles !== initialProtoFiles) {
        const byOriginal = new Map(
          initialProtoFiles.map((file, index) => [file, normalizedProtoFiles[index]]),
        );
        files = files.map((file) => byOriginal.get(file) ?? file);
      }
    }
    const protoFiles = files.filter((file) => this.isProtoFile(file));
    const protoImports = protoFiles.length > 1
      ? await this.groupProtoSources(protoFiles, cache, archiveUpload)
      : undefined;
    const classified = await Promise.all(files.map(async (file) => ({
      file,
      type: (options?.classifications?.has(file)
        ? options.classifications.get(file)
        : await SpecificationTypeDetector.detectSource(file, cache, options?.asyncProtocol).catch(() => null))?.format,
    })));
    const wsdlFiles = classified.filter(({ type }) => type === ApiSpecificationType.SOAP).map(({ file }) => file);
    const wsdlDependencies = !archiveUpload && wsdlFiles.length > 1
      ? SoapSpecificationParser.importedWsdlPaths(await Promise.all(wsdlFiles.map(async (file) => ({
        uri: normalizePath(file.name),
        content: await this.getFileContentWithCache(file, cache) ?? "",
      }))))
      : undefined;
    const candidates = classified.filter(({ file }) => !wsdlDependencies?.has(normalizePath(file.name)) &&
      (!protoImports || !this.isProtoFile(file) || protoImports.has(file)));
    const openApiFiles = candidates.filter(({ type }) => type === ApiSpecificationType.HTTP).map(({ file }) => file);
    const openApiDocuments = openApiFiles.length > 0
      ? await Promise.all(files.map(async (file) => ({
        path: normalizePath(file.name),
        text: await this.getFileContentWithCache(file, cache) ?? "",
      })))
      : undefined;
    const openApiCache = openApiDocuments
      ? createOpenApiSourceCache(openApiDocuments)
      : undefined;
    const openApiRoots = openApiFiles.length > 1 && openApiDocuments
      ? openApiRootPaths(
        openApiDocuments,
        openApiFiles.map((file) => normalizePath(file.name)),
        openApiCache,
        archiveUpload ? "archive" : "loose",
      )
      : undefined;
    let roots = candidates;
    if (archiveUpload) {
      roots = candidates.filter(({ file, type }) => type && (!openApiRoots || openApiRoots.has(normalizePath(file.name))));
      if (roots.length > 1 && roots.every(({ type }) => type === ApiSpecificationType.GRAPHQL)) {
        const documents = await Promise.all(roots.map(async ({ file }) => ({
          path: normalizePath(file.name),
          content: await SpecificationTypeDetector.readSource(file, cache),
        })));
        const rootPath = GraphQLSpecificationParser.selectArchiveRoot(documents);
        roots = roots.filter(({ file }) => normalizePath(file.name) === rootPath);
      } else if (roots.length > 1 && roots.every(({ type }) => type === ApiSpecificationType.SOAP)) {
        const documents = await Promise.all(wsdlFiles.map(async (file) => ({
          uri: file.name,
          content: await SpecificationTypeDetector.readSource(file, cache),
        })));
        const root = SoapSpecificationParser.archiveRoot(
          documents,
          wsdlFiles.map((file) => file.name),
        );
        roots = roots.filter(({ file }) => file.name === root);
      } else if (roots.length > 1) {
        const names = roots.map(({ file }) => file.name).join(", ");
        throw new Error(
          `The ZIP archive contains more than one API definition: ${names}. Upload each definition and its dependencies in a separate ZIP archive.`,
        );
      }
    }
    const selectedRoots: Array<{
      file: File;
      specificationType: ApiSpecificationType;
      sources: File[];
      explicitVersion?: string;
    }> = [];
    for (const { file, type: specificationType } of roots) {
      if (!specificationType) {
        const extension = SpecificationTypeDetector.fileExtension(file.name);
        if (extension === ".xsd" ||
            openApiFiles.length > 0 && [".yaml", ".yml", ".json"].includes(extension)) {
          continue;
        }
        throw new Error(`Unsupported specification format: ${file.name}`);
      }
      if (specificationType === ApiSpecificationType.HTTP && openApiRoots && !openApiRoots.has(normalizePath(file.name))) {
        continue;
      }
      let sources: File[];
      if (archiveUpload) {
        sources = files;
      } else if (specificationType === ApiSpecificationType.GRAPHQL) {
        sources = [file];
      } else {
        sources = protoImports?.get(file) ?? files;
      }
      const explicitVersion = await this.extractExplicitVersionFromFile(file, cache);
      selectedRoots.push({ file, specificationType, sources, explicitVersion });
    }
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
    for (const { file, specificationType, sources } of orderedRoots) {
      const specification = await this.processSpecificationFile(
        file,
        specificationType,
        specificationGroup,
        systemId,
        sources,
        cache,
        warnings,
        resolveApiId,
        allocateAutomaticVersion,
        openApiCache,
        archiveUpload,
        options?.asyncProtocol,
      );
      if (specification) {
        sourcesByApi.set(specification.id, sources);
        if (file === selectedRoots[0]?.file) {
          firstSelectedApi = specification;
        }
      }
    }
    if (!specificationGroup.specifications.length) {
      throw new Error("No API specification was found in the selected files");
    }
    return { warnings, sourcesByApi, firstSelectedApi };
  }

  /**
   * Process single specification file
   */
  private async processSpecificationFile(
    file: File,
    specificationType: ApiSpecificationType,
    specificationGroup: SpecificationGroup,
    systemId: string | undefined,
    allFiles: File[],
    contentCache: Map<string, Promise<string>>,
    warnings: string[],
    resolveApiId: (version: string, candidate: string) => string,
    versionFallback?: () => string,
    openApiCache?: OpenApiSourceCache,
    strictWsdlPaths = false,
    asyncProtocol?: string,
  ): Promise<Specification | undefined> {
    const version = await this.extractVersionFromFile(file, contentCache, versionFallback);
    const candidateId = this.buildSpecificationId(systemId, specificationGroup.name, version);
    const specificationId = resolveApiId(version, candidateId);
    const operations = await this.createOperationsFromFile(
      file,
      specificationType,
      specificationId,
      allFiles,
      contentCache,
      warnings,
      undefined,
      true,
      openApiCache,
      strictWsdlPaths,
      { asyncProtocol },
    );
    if (
      specificationType === ApiSpecificationType.GRPC &&
      operations.length === 0
    ) {
      throw new Error(
        `No gRPC operations detected in ${file.name}. Ensure the proto file declares at least one RPC method.`,
      );
    }
    console.log(
      "[SpecificationProcessorService] Generated",
      operations.length,
      "operations for",
      file.name,
    );
    const specification = this.createSpecificationEntity(
      file,
      specificationGroup,
      specificationId,
      version,
      operations,
    );

    specificationGroup.specifications.push(specification);
    return specification;
  }

  private buildSpecificationId(
    systemId: string | undefined,
    groupName: string,
    version: string,
  ): string {
    return systemId
      ? `${systemId}-${groupName}-${version}`
      : crypto.randomUUID();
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
  extractEnvironmentCandidates(specData: any, serviceProtocol?: string, sourceName?: string): EnvironmentCandidate[] {
    if (!specData) {
      return [];
    }

    const candidates: EnvironmentCandidate[] = [];

    if (specData.type === "WSDL" && Array.isArray(specData.endpoints)) {
      specData.endpoints.forEach((endpoint: any) => {
        const normalizedAddress = this.normalizeEnvironmentAddress(
          endpoint?.address,
        );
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
      const selection = SpecificationTypeDetector.extractAsyncEnvironmentServers(specData, serviceProtocol, sourceName);
      const protocol = this.resolveProtocolName(selection.protocol);
      const initialCandidateCount = candidates.length;
      for (const { name, url } of selection.servers) {
        const address = this.normalizeEnvironmentAddress(url);
        if (address) {
          candidates.push({ name, address, protocol });
        }
      }

      if (candidates.length === initialCandidateCount && selection.protocol ===
          SpecificationTypeDetector.extractAsyncProtocolName({ info: specData.info })) {
        const address = this.normalizeEnvironmentAddress(AsyncApiSpecificationParser.extractAddressFromAsyncApiData(specData));
        if (address) {
          candidates.push({ address, protocol });
        }
      }
    }

    return this.deduplicateEnvironmentCandidates(candidates);
  }

  private async getFileContentWithCache(
    file: File,
    cache?: Map<string, Promise<string>>,
  ): Promise<string | null> {
    try {
      return await SpecificationTypeDetector.readSource(file, cache);
    } catch {
      return null;
    }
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
      console.log(
        "[SpecificationProcessorService] No WSDL dependencies detected for",
        mainPath,
      );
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
          const name =
            server?.description ||
            server?.name ||
            specData.info?.title ||
            `Server ${index + 1}`;
          candidates.push({
            name,
            address: normalizedAddress,
            protocol: this.resolveProtocolName(
              server?.protocol ||
                specData.info?.["x-protocol"] ||
                specData.protocol,
            ),
          });
        }
      });
    } else if (specData.swagger && specData.host) {
      const schemes =
        Array.isArray(specData.schemes) && specData.schemes.length > 0
          ? specData.schemes
          : ["https"];
      const basePath =
        typeof specData.basePath === "string" ? specData.basePath : "";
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
    const variables =
      server.variables && typeof server.variables === "object"
        ? server.variables
        : undefined;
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

  private normalizeEnvironmentAddress(
    value: string | undefined | null,
  ): string | null {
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

  private deduplicateEnvironmentCandidates(
    candidates: EnvironmentCandidate[],
  ): EnvironmentCandidate[] {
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

  private async extractExplicitVersionFromFile(
    file: File,
    contentCache?: Map<string, Promise<string>>,
  ): Promise<string | undefined> {
    const content = await this.getFileContentWithCache(file, contentCache);
    const parsed = content ? SpecificationTypeDetector.parse(content) : undefined;
    const declaredVersion = SpecificationTypeDetector.extractSpecVersion(parsed, "", content);
    if (declaredVersion) {
      return declaredVersion;
    }
    const filename = normalizePath(file.name).split("/").pop() ?? "";
    return /(?:^|\D)(\d+\.\d+\.\d+)/.exec(filename)?.[1];
  }

  /**
   * Extract version from file name or content
   */
  private async extractVersionFromFile(
    file: File,
    contentCache?: Map<string, Promise<string>>,
    fallback: () => string = () => "1.0.0",
  ): Promise<string> {
    return (await this.extractExplicitVersionFromFile(file, contentCache)) ?? fallback();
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
    try {
      const content = await this.getFileContentWithCache(file, contentCache);
      if (!content) {
        throw new Error(
          `Unable to read specification content from ${file.name}`,
        );
      }

      // If specification type is HTTP but content suggests AsyncAPI, correct it
      let actualSpecificationType = specificationType;
      if (specificationType === ApiSpecificationType.HTTP) {
        try {
          let parsedContent: any;
          try {
            parsedContent = JSON.parse(content);
          } catch (jsonError) {
            try {
              parsedContent = ContentParser.parseContent(content);
            } catch (yamlError) {
              // Keep original type if parsing fails
            }
          }

          if (parsedContent && parsedContent.asyncapi) {
            actualSpecificationType = ApiSpecificationType.ASYNC;
          }
        } catch (error) {}
      }

      switch (actualSpecificationType) {
        case ApiSpecificationType.SOAP: {
          const additionalDocuments = await this.buildWsdlAdditionalDocuments(
            file,
            allFiles,
            contentCache,
          );
          for (const [uri, sourceError] of storedSourceOptions?.wsdlReadErrors ?? []) {
            additionalDocuments.push({ uri, content: "", sourceError });
          }
          const wsdlData = await SoapSpecificationParser.parseWsdlContent(
            content,
            {
              fileName: file.name,
              additionalDocuments,
              requireImports: requireWsdlImports,
              strictRelativePaths: strictWsdlPaths,
              allowFlatSources: storedSourceOptions?.allowFlatWsdlSources,
              qualifyBindings: strictWsdlPaths,
            },
          );
          return SoapSpecificationParser.createOperationsFromWsdl(
            wsdlData,
            specificationId,
            { distinctBindings: true },
          );
        }

        case ApiSpecificationType.GRPC: {
          const protoData = await this.parseProtobuf(
            file,
            allFiles,
            contentCache,
            content,
            requireWsdlImports,
          );
          return ProtoSpecificationParser.createOperationsFromProto(
            protoData,
            specificationId,
          );
        }

        case ApiSpecificationType.GRAPHQL: {
          const graphqlFiles = (allFiles ?? []).filter(
            (candidate) =>
              SpecificationTypeDetector.detectByExtension(
                SpecificationTypeDetector.fileExtension(candidate.name),
              ) === ApiSpecificationType.GRAPHQL,
          );
          let graphqlData;
          if (graphqlFiles.length > 1) {
            const sorted = [...graphqlFiles].sort((a, b) =>
              normalizePath(a.name).localeCompare(normalizePath(b.name)),
            );
            const documents = await Promise.all(
              sorted.map(async (candidate) => ({
                path: normalizePath(candidate.name),
                content:
                  candidate === file
                    ? content
                    : (await this.getFileContentWithCache(candidate, contentCache)) ?? "",
              })),
            );
            graphqlData =
              await GraphQLSpecificationParser.parseGraphQLDocuments(documents);
          } else {
            graphqlData =
              await GraphQLSpecificationParser.parseGraphQLContent(
                content,
                normalizePath(file.name),
              );
          }
          return GraphQLSpecificationParser.createOperationsFromGraphQL(
            graphqlData,
            specificationId,
            { uniqueOperationIds: true },
          );
        }

        case ApiSpecificationType.HTTP: {
          // For OpenAPI, use OpenApiSpecificationParser directly
          const openApiData =
            await OpenApiSpecificationParser.parseOpenApiContent(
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
          );
        }

        case ApiSpecificationType.ASYNC: {
          const asyncApiData =
            await AsyncApiSpecificationParser.parseAsyncApiContent(content);
          return AsyncApiSpecificationParser.createOperationsFromAsyncApi(
            asyncApiData,
            specificationId,
            { allocateAmqpChannelIds: true, protocol: storedSourceOptions?.asyncProtocol },
          );
        }

        default:
          throw new Error(
            `Unsupported specification type ${specificationType} for ${file.name}`,
          );
      }
    } catch (error) {
      console.error(
        "[SpecificationProcessorService] Failed to create operations:",
        error,
      );
      throw error instanceof Error
        ? error
        : new Error("Failed to create operations");
    }
  }

  private isProtoFile(file: File): boolean {
    return (
      SpecificationTypeDetector.detectByExtension(SpecificationTypeDetector.fileExtension(file.name)) === ApiSpecificationType.GRPC
    );
  }

  private async normalizeProtoArchiveFiles(
    files: File[],
    cache: Map<string, Promise<string>>,
  ): Promise<File[]> {
    const entries = await Promise.all(
      files.map(async (file) => {
        const text = (await this.getFileContentWithCache(file, cache)) ?? "";
        const path = normalizePath(file.name);
        const { imports } = ProtoSpecificationParser.describeSource(text, path);
        return { file, path, text, imports };
      }),
    );

    const allImportsResolveFromRoot = (paths: Set<string>) =>
      entries.every(({ imports }) =>
        imports.every(
          (imported) =>
            paths.has(normalizePath(imported)) ||
            ProtoSpecificationParser.isBuiltinImport(imported),
        ),
      );

    const currentPaths = new Set(entries.map(({ path }) => path));
    if (allImportsResolveFromRoot(currentPaths)) {
      return files;
    }

    const splitPaths = entries.map(({ path }) => path.split("/"));
    const minSegments = Math.min(...splitPaths.map((segments) => segments.length));
    let commonPrefixLength = 0;
    while (commonPrefixLength < minSegments - 1) {
      const segment = splitPaths[0][commonPrefixLength];
      if (!splitPaths.every((segments) => segments[commonPrefixLength] === segment)) {
        break;
      }
      commonPrefixLength++;
      const strippedPaths = new Set(
        splitPaths.map((segments) => segments.slice(commonPrefixLength).join("/")),
      );
      if (allImportsResolveFromRoot(strippedPaths)) {
        const prefix = splitPaths[0].slice(0, commonPrefixLength).join("/") + "/";
        return await Promise.all(
          entries.map(async ({ file, path, text }) => {
            const strippedName = path.slice(prefix.length);
            const renamed = new File([await file.arrayBuffer()], strippedName, {
              type: file.type,
            });
            cache.set(normalizePath(strippedName), Promise.resolve(text));
            return renamed;
          }),
        );
      }
    }

    return files;
  }

  private async groupProtoSources(files: File[], cache: Map<string, Promise<string>>, archiveUpload: boolean): Promise<Map<File, File[]>> {
    const filesByPath = new Map(files.map((file) => [normalizePath(file.name), file]));
    const dependencies = new Map<File, File[]>();
    const rpcFiles: File[] = [];
    for (const file of files) {
      const text = await this.getFileContentWithCache(file, cache) ?? "";
      const { imports, hasRpc } = ProtoSpecificationParser.describeSource(text, normalizePath(file.name));
      if (hasRpc) {
        rpcFiles.push(file);
      }
      dependencies.set(file, imports.flatMap((name) => {
        const target = filesByPath.get(normalizePath(name));
        return target ? [target] : [];
      }));
    }
    if (!rpcFiles.length) {
      const names = files.map((file) => file.name).join(", ");
      throw new Error(
        `Proto specification (${names}) declares no RPC method. Add a service with at least one rpc method and retry.`,
      );
    }

    const imported = new Set<File>();
    const sourcesByRoot = new Map<File, Set<File>>();
    for (const root of rpcFiles) {
      const sources = new Set([root]);
      for (const source of sources) {
        dependencies.get(source)?.forEach((dependency) => sources.add(dependency));
        if (source !== root) {
          imported.add(source);
        }
      }
      sourcesByRoot.set(root, sources);
    }
    const independentRoots = rpcFiles.filter((file) => !imported.has(file));
    const roots = independentRoots.length ? independentRoots : rpcFiles;
    if (archiveUpload) {
      const primary = roots.reduce(
        (first, file) => normalizePath(file.name) < normalizePath(first.name) ? file : first,
        roots[0],
      );
      return new Map([[primary, files]]);
    }
    const explicitVersions = new Map<string, [File, ...File[]]>();
    const unversionedRoots: File[] = [];
    for (const root of roots) {
      const version = await this.extractExplicitVersionFromFile(root, cache);
      if (version === undefined) {
        unversionedRoots.push(root);
        continue;
      }
      const entry = explicitVersions.get(version);
      if (entry) {
        entry.push(root);
      } else {
        explicitVersions.set(version, [root]);
      }
    }

    const importsByRoot = new Map<File, File[]>();
    for (const versionRoots of explicitVersions.values()) {
      const primary = versionRoots.reduce((first, file) =>
        normalizePath(file.name) < normalizePath(first.name) ? file : first, versionRoots[0]);
      const sources = files.filter((file) => versionRoots.some((root) => sourcesByRoot.get(root)?.has(file)));
      importsByRoot.set(primary, sources);
    }
    for (const root of unversionedRoots) {
      const sources = files.filter((file) => sourcesByRoot.get(root)?.has(file));
      importsByRoot.set(root, sources);
    }
    return importsByRoot;
  }

  private async parseProtobuf(
    main: File,
    files?: File[],
    cache?: Map<string, Promise<string>>,
    content?: string,
    requireRootRelativeImports = false,
  ): Promise<ProtoData> {
    const source = content ?? await this.getFileContentWithCache(main, cache);
    if (!source) {
      throw new Error(`Unable to read specification content from ${main.name}`);
    }
    const protoFiles = files?.filter((file) => this.isProtoFile(file));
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
      case ApiSpecificationType.SOAP: return "wsdl";
      case ApiSpecificationType.GRAPHQL: return "graphql";
      case ApiSpecificationType.GRPC: return "protobuf";
    }
    if (SpecificationTypeDetector.isAsyncApi(parsed)) {
      return "asyncapi";
    }
    return "openapi";
  }

  private async loadAdditionalDocuments(main: File, files?: File[], cache?: Map<string, Promise<string>>) {
    return await Promise.all((files ?? []).filter((file) => file !== main).map(async (file) => ({
      path: normalizePath(file.name),
      text: await this.getFileContentWithCache(file, cache) ?? "",
    })));
  }

}
