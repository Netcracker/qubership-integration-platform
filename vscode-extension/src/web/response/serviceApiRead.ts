import type {
  BaseEntity,
  ChainUsage,
  ContextSystem,
  Environment,
  IntegrationSystem,
  MCPSystem,
  OperationInfo,
  Specification,
  SpecificationGroup,
  SystemOperation,
} from "@netcracker/qip-ui";
import { IntegrationSystemType } from "../api-services/servicesTypes";
import { Uri } from "vscode";
import * as vscode from "vscode";
import { fileApi } from "./file/fileApiProvider";
import { LabelUtils } from "../api-services/LabelUtils";
import { FILE_EXTENSIONS, hasFileExtension } from "./file/fileExtensions";
import { apiParentMismatch, apiRootSource, apiSources, findApiFile, getServiceType, isApiFile, isFileNotFound, isMissingService, projectDirectory, readServiceFiles, resourceUri, ServiceFile, serviceOperationFiles } from "./file/serviceFiles";
import { deriveMethodPath, isTypedOperation } from "../api-services/parsers/deriveTypedMethodPath";
import { GraphQLSpecificationParser } from "../api-services/parsers/GraphQLSpecificationParser";
import { ProtoSpecificationParser, protoRpcName } from "../api-services/parsers/ProtoSpecificationParser";
import { extractOperationSchemas, type HistoricalOperation } from "../api-services/parsers/operationSchemas";

export async function getCurrentServiceId(
  serviceFileUri: Uri,
): Promise<string> {
  const service: any = await getMainService(serviceFileUri);
  return service.id;
}

export async function getMainServiceFileUri(serviceFileUri: Uri): Promise<Uri> {
  return serviceFileUri;
}

export async function getMainService(serviceFileUri: Uri): Promise<any> {
  return await fileApi.getMainService(serviceFileUri);
}

export async function getService(
  serviceFileUri: Uri,
  serviceId: string,
): Promise<IntegrationSystem> {
  let actualServiceFileUri = serviceFileUri;
  let service: any = await getMainService(serviceFileUri);
  if (service.id !== serviceId) {
    const ext = FILE_EXTENSIONS;
    actualServiceFileUri = await fileApi.findFileById(serviceId, ext.service);
    service = await getMainService(actualServiceFileUri);

    if (service.id !== serviceId) {
      console.error(
        `ServiceId mismatch: expected "${serviceId}", got "${service.id}" even after finding file by ID`,
      );
      throw Error(
        `ServiceId mismatch: expected "${serviceId}", got "${service.id}"`,
      );
    }
  }

  // SOAP travels over the HTTP sender, so the catalog reports it as `http`:
  // `OperationProtocol.SOAP` is ("http", "soap") and `SystemMapper` exposes `protocol.value`.
  // Element templates branch on this value and none of them knows `soap`.
  const storedProtocol = (service.content?.protocol || "").toLowerCase();

  return {
    id: service.id,
    name: service.name,
    description: service.content?.description || "",
    activeEnvironmentId: service.content?.activeEnvironmentId || "",
    type: getServiceType(service, actualServiceFileUri) as IntegrationSystemType,
    internalServiceName: service.content?.internalServiceName || "",
    protocol: storedProtocol === "soap" ? "http" : storedProtocol,
    extendedProtocol: service.content?.extendedProtocol || "",
    specification: service.content?.specification || "",
    labels: LabelUtils.toEntityLabels(service.content?.labels || []),
  };
}

export async function getContextService(
  serviceFileUri: Uri,
  serviceId: string,
): Promise<ContextSystem> {
  // A chain asks for the context services its elements use, which live in their own files.
  const ext = FILE_EXTENSIONS;
  const contextServiceFileUri = hasFileExtension(serviceFileUri, ext.contextService)
    ? serviceFileUri
    : await fileApi.findFileById(serviceId, ext.contextService);
  let service = await fileApi.getContextService(
    contextServiceFileUri,
    serviceId,
  );

  return {
    id: service.id,
    name: service.name,
    description: service.content?.description || "",
    type: IntegrationSystemType.CONTEXT,
    labels: LabelUtils.toEntityLabels(service.content?.labels || []),
  };
}

export async function getContextServices(
  serviceFileUri: Uri,
): Promise<ContextSystem[]> {
  const ext = FILE_EXTENSIONS;
  if (hasFileExtension(serviceFileUri, ext.contextService)) {
    const service: any = await getMainService(serviceFileUri);
    if (!service) {
      return [];
    }

    return [await getContextService(serviceFileUri, service.id)];
  } else {
    const result: ContextSystem[] = [];
    const serviceFiles = await fileApi.findFiles(ext.contextService);
    for (const serviceFile of serviceFiles) {
      const service: any = await getMainService(serviceFile);
      result.push(await getContextService(serviceFile, service.id));
    }

    return result;
  }
}

export async function getMcpServices(
  serviceFileUri: Uri,
): Promise<MCPSystem[]> {
  const ext = FILE_EXTENSIONS;
  if (hasFileExtension(serviceFileUri, ext.mcpService)) {
    const service: any = await getMainService(serviceFileUri);
    if (!service) {
      return [];
    }

    return [await getMcpService(serviceFileUri, service.id)];
  } else {
    const result: MCPSystem[] = [];
    const serviceFiles = await fileApi.findFiles(ext.mcpService);
    for (const serviceFile of serviceFiles) {
      const service: any = await getMainService(serviceFile);
      result.push(await getMcpService(serviceFile, service.id));
    }

    return result;
  }
}

export async function getMcpService(
  serviceFileUri: Uri,
  serviceId: string,
): Promise<MCPSystem> {
  const service = await fileApi.getMcpService(serviceFileUri, serviceId);

  return {
    id: service.id,
    name: service.name,
    description: service.content?.description || "",
    instructions: service.content?.instructions || "",
    identifier: service.content?.identifier || "",
    labels: LabelUtils.toEntityLabels(service.content?.labels || []),
  };
}

export async function getEnvironment(
  serviceFileUri: Uri,
  serviceId: string,
  environmentId: string,
): Promise<Environment> {
  let actualServiceFileUri = serviceFileUri;
  let service: any = await getMainService(serviceFileUri);

  if (service.id !== serviceId) {
    const ext = FILE_EXTENSIONS;
    actualServiceFileUri = await fileApi.findFileById(serviceId, ext.service);
    service = await getMainService(actualServiceFileUri);

    if (service.id !== serviceId) {
      console.error(
        `ServiceId mismatch: expected "${serviceId}", got "${service.id}"`,
      );
      throw Error("ServiceId mismatch");
    }
  }

  return findEnvironmentById(
    service.content?.environments,
    environmentId,
    serviceId,
  );
}

export async function getEnvironments(
  serviceFileUri: Uri,
  serviceId: string,
): Promise<Environment[]> {
  let actualServiceFileUri = serviceFileUri;
  let service: any = await getMainService(serviceFileUri);

  if (service.id !== serviceId) {
    const ext = FILE_EXTENSIONS;
    actualServiceFileUri = await fileApi.findFileById(serviceId, ext.service);
    service = await getMainService(actualServiceFileUri);

    if (service.id !== serviceId) {
      console.error(
        `ServiceId mismatch: expected "${serviceId}", got "${service.id}"`,
      );
      throw Error("ServiceId mismatch");
    }
  }

  return parseEnvironments(service.content?.environments || [], serviceId);
}

function parseEnvironment(env: any, systemId: string): Environment {
  return {
    id: env.id,
    systemId,
    name: env.name,
    description: env.description || "",
    address: env.address || "",
    sourceType: env.sourceType || "MANUAL",
    properties: env.properties || {},
    labels: LabelUtils.toEntityLabels(env.labels || []),
  };
}

function findEnvironmentById(
  environments: any[],
  environmentId: string,
  systemId: string,
): Environment {
  if (environments && environments.length) {
    for (const env of environments) {
      if (environmentId === env.id) {
        return parseEnvironment(env, systemId);
      }
    }
  }
  throw new Error(`Unable to find environment with id = ${environmentId}`);
}

function parseEnvironments(
  environments: any[],
  systemId: string,
): Environment[] {
  const result: Environment[] = [];
  if (environments && environments.length) {
    for (const env of environments) {
      result.push(parseEnvironment(env, systemId));
    }
  }
  return result;
}

export async function getApiSpecifications(
  currentFile: Uri,
  serviceId: string,
): Promise<SpecificationGroup[]> {
  const serviceFileUri = hasFileExtension(currentFile, FILE_EXTENSIONS.service)
    ? currentFile
    : await resolveServiceFile(currentFile, serviceId);

  const service: any = await getMainService(serviceFileUri);

  if (service.id !== serviceId) {
    console.error(
      `ServiceId mismatch: expected ${serviceId}, got ${service.id}`,
    );
    throw Error("ServiceId mismatch");
  }

  const files = await readServiceFiles(serviceFileUri);
  const groups = files.groups.filter(({ document }) =>
    ((document.content.parentId ?? document.parentId) === serviceId),
  );
  if (groups.length === 0) {
    return [];
  }
  const chainUsage = await scanChainUsage(serviceId, serviceFileUri);
  const projected = await Promise.all(groups.map(async ({ document, uri }) => {
    try {
      return {
        id: document.id,
        name: document.name,
        specifications: await readGroupSpecifications(files, serviceId, document.id, chainUsage),
        synchronization: document.content.synchronization ?? false,
        labels: LabelUtils.toEntityLabels(document.content.labels || []),
        chains: chainUsage.forGroup(document.id),
        ...(!chainUsage.complete && { chainsIncomplete: true }),
        systemId: serviceId,
      };
    } catch (error) {
      console.error(
        `Error reading API group "${document.id}" (${uri.path}):`,
        error,
      );
      return undefined;
    }
  }));
  return projected.filter((group) => group !== undefined);
}

export async function getLatestApiSpecification(
  currentFile: Uri,
  serviceId: string,
): Promise<Specification | undefined> {
  const specGroups: SpecificationGroup[] = await getApiSpecifications(
    currentFile,
    serviceId,
  );

  let result;
  for (const specGroup of specGroups) {
    for (const spec of specGroup.specifications) {
      if (!result || (spec.createdWhen ?? 0) > (result.createdWhen ?? 0)) {
        result = spec;
      }
    }
  }

  return result;
}

export async function getSpecificationModel(
  serviceFileUri: Uri,
  serviceId: string,
  groupId: string,
): Promise<Specification[]> {
  let uri: Uri;
  try {
    uri = await resolveServiceFile(serviceFileUri, serviceId);
  } catch (error) {
    if (!hasFileExtension(serviceFileUri, FILE_EXTENSIONS.service)) {
      if (isMissingService(error)) {
        return [];
      }
      throw error;
    }
    const files = await readServiceFiles(serviceFileUri);
    const group = files.groups.find(({ document }) =>
      document.id === groupId && (document.content.parentId ?? document.parentId) === serviceId,
    );
    if (!group) {
      throw error;
    }
    return await readGroupSpecifications(files, serviceId, groupId);
  }
  return await readGroupSpecifications(await readServiceFiles(uri), serviceId, groupId);
}

async function resolveServiceFile(currentFile: Uri, serviceId: string): Promise<Uri> {
  if (hasFileExtension(currentFile, FILE_EXTENSIONS.service)) {
    const service = await getMainService(currentFile);
    if (service.id === serviceId) {
      return currentFile;
    }
  }
  const lookup = fileApi.findServiceFileInProject;
  if (lookup) {
    const localService = await lookup(projectDirectory(currentFile), serviceId);
    if (localService) {
      return localService;
    }
  }
  return await fileApi.findFileById(serviceId, FILE_EXTENSIONS.service);
}

async function readGroupSpecifications(
  files: Awaited<ReturnType<typeof readServiceFiles>>,
  serviceId: string,
  groupId: string,
  chainUsage?: ChainUsageIndex,
): Promise<Specification[]> {
  const matchingApis = files.apis.filter((api) => {
    const owners = files.owners(api);
    return owners.length === 1 && owners[0].document.id === groupId
      && (!isApiFile(api) || !apiParentMismatch(api.document, groupId));
  });
  if (matchingApis.length === 0) {
    return [];
  }
  const usage = chainUsage ?? await scanChainUsage(serviceId, files.serviceFile);
  const specifications = await Promise.all(matchingApis.map(async (api) => {
    const { document, uri, version } = api;
    try {
      let createdWhen: number | undefined;
      try {
        createdWhen = await fileApi.getFileCreatedWhen(uri);
      } catch (error) {
        if (isFileNotFound(error)) {
          return undefined;
        }
        createdWhen = undefined;
      }
      return {
        id: document.id,
        name: document.name,
        description: document.content.description ?? document.description ?? "",
        version: version ?? "",
        deprecated: document.content.deprecated ?? false,
        labels: LabelUtils.toEntityLabels(document.content.labels || []),
        specificationGroupId: groupId,
        source: document.content.content ?? "",
        systemId: serviceId,
        operations: await parseOperations(api, usage),
        chains: usage.forVersion(document.id),
        ...(!usage.complete && { chainsIncomplete: true }),
        createdWhen,
      };
    } catch (error) {
      console.error(
        `Error reading API version "${document.id}" (${uri.path}):`,
        error,
      );
      return undefined;
    }
  }));
  return specifications.filter((specification) => specification !== undefined);
}

export async function getSpecificationModelSource(modelId: string): Promise<string> {
  const api = await findApiFile(modelId);
  if (!api) {
    throw new Error(`API ${modelId} was not found`);
  }
  const sources = apiSources(api);
  const main = apiRootSource(sources);
  if (!main) {
    throw new Error(`API ${modelId} has no source file`);
  }
  if (isApiFile(api) && api.document.content?.specificationType === "graphql") {
    const graphqlSources = sources.filter(({ path }) => /\.(graphql|graphqls|gql)$/i.test(path));
    if (graphqlSources.length > 1 && graphqlSources.includes(main)) {
      const ordered = [
        main,
        ...graphqlSources.filter((source) => source !== main),
      ];
      const parts = await Promise.all(
        ordered.map(({ path }) => fileApi.readFileContent(resourceUri(api.uri, path))),
      );
      return parts.join("\n\n");
    }
  }
  return await fileApi.readFileContent(resourceUri(api.uri, main.path));
}

export async function getOperations(
  serviceFileUri: Uri,
  modelId: string,
): Promise<SystemOperation[]> {
  const api = await findApiFile(modelId, serviceFileUri);
  if (!api && !hasFileExtension(serviceFileUri, FILE_EXTENSIONS.service)) {
    throw new Error(`Unable to find file with extension ${FILE_EXTENSIONS.api} or ${FILE_EXTENSIONS.specification} for API ${modelId}`);
  }
  const service = api && hasFileExtension(serviceFileUri, FILE_EXTENSIONS.service)
    && Uri.joinPath(serviceFileUri, "..").toString() === Uri.joinPath(api.uri, "..").toString()
    ? await getMainService(serviceFileUri).catch(() => undefined)
    : undefined;
  const usage = service?.id ? await scanChainUsage(service.id, serviceFileUri) : undefined;
  return await parseOperations(api, usage);
}

export async function getOperationInfo(
  currentFile: Uri,
  operationId: string,
): Promise<OperationInfo> {
  let historical:
    | { api: ServiceFile; operation: HistoricalOperation; rank: number; prefixLength: number }
    | undefined;

  function recordHistoricalCandidate(
    api: ServiceFile,
    operation: HistoricalOperation,
    rank: number,
    prefixLength: number,
  ): void {
    if (
      !historical ||
      rank > historical.rank ||
      (rank === historical.rank && prefixLength > historical.prefixLength)
    ) {
      historical = { api, operation, rank, prefixLength };
    }
  }

  async function findOperation(
    file: Uri,
    historicalOnly = false,
    ignoreEnumerationErrors = false,
  ): Promise<OperationInfo | undefined> {
    let serviceId: string | undefined;
    let serviceIdResolved = false;
    const resolveServiceId = async (): Promise<string | undefined> => {
      if (!serviceIdResolved) {
        serviceIdResolved = true;
        serviceId = hasFileExtension(file, FILE_EXTENSIONS.service)
          ? (await getMainService(file).catch(() => undefined))?.id
          : undefined;
      }
      return serviceId;
    };
    const iterator = serviceOperationFiles(file)[Symbol.asyncIterator]();
    while (true) {
      let next: IteratorResult<ServiceFile>;
      try {
        next = await iterator.next();
      } catch (error) {
        if (ignoreEnumerationErrors) {
          console.warn(`Skipping unreadable service directory ${file.path}:`, error);
          return undefined;
        }
        throw error;
      }
      if (next.done) {
        break;
      }
      const api = next.value;
      const typed = isApiFile(api);
      if (typed && historicalOnly) {
        continue;
      }
      const operations = api.document.content.operations;
      if (!Array.isArray(operations)) {
        continue;
      }
      const operation = operations.find((entry) => entry?.id === operationId);
      if (operation) {
        requireUniqueOperationIds(api, operations);
        if (!typed) {
          return await readHistoricalOperationInfo(api, operation);
        }
        const serviceProtocol = api.document.content.specificationType === "asyncapi"
          ? (await getMainService(file).catch(() => undefined))?.content?.protocol
          : undefined;
        return { id: operation.id, ...await extractOperationSchemas(api, operation, serviceProtocol) };
      }
      if (!typed) {
        const apiId = typeof api.document.id === "string" ? api.document.id : undefined;
        for (const entry of operations) {
          if (typeof entry?.id !== "string" || !operationId.endsWith(`-${entry.id}`)) {
            continue;
          }
          if (apiId && operationId === `${apiId}-${entry.id}`) {
            recordHistoricalCandidate(api, entry, 3, apiId.length);
          } else {
            const ownerServiceId = await resolveServiceId();
            if (
              ownerServiceId &&
              (operationId === `${ownerServiceId}-${entry.id}` ||
                operationId.startsWith(`${ownerServiceId}-`))
            ) {
              recordHistoricalCandidate(api, entry, 2, ownerServiceId.length);
            } else if (!historical) {
              recordHistoricalCandidate(api, entry, 1, 0);
            }
          }
        }
      }
    }
  }

  const local = hasFileExtension(currentFile, FILE_EXTENSIONS.service);
  const localMatch = await findOperation(currentFile, !local);
  if (localMatch) {
    return localMatch;
  }
  const visited = new Set<string>(local ? [currentFile.toString()] : []);
  const ownerHint = extractServiceIdHint(operationId);
  if (ownerHint) {
    const hintedService = await fileApi
      .findFileById(ownerHint, FILE_EXTENSIONS.service)
      .catch(() => undefined);
    if (hintedService && !visited.has(hintedService.toString())) {
      visited.add(hintedService.toString());
      const match = await findOperation(hintedService, false, true);
      if (match) {
        return match;
      }
    }
  }
  for (const service of await fileApi.findFiles(FILE_EXTENSIONS.service, undefined, true)) {
    if (visited.has(service.toString())) {
      continue;
    }
    visited.add(service.toString());
    const match = await findOperation(service, false, true);
    if (match) {
      return match;
    }
  }
  if (historical) {
    return await readHistoricalOperationInfo(historical.api, historical.operation);
  }
  throw new Error(`Operation with id ${operationId} not found`);
}

function extractServiceIdHint(operationId: string): string | undefined {
  const match = /^([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})-/i.exec(
    operationId,
  );
  return match?.[1];
}

function requireUniqueOperationIds(api: ServiceFile, operations: Array<{ id?: unknown } | null>): void {
  if (!isApiFile(api)) {
    return;
  }
  const ids = new Set<string>();
  for (const operation of operations) {
    const id = operation?.id;
    if (typeof id !== "string") {
      continue;
    }
    if (ids.has(id)) {
      throw new Error(`Duplicate operation ID "${id}" in API "${api.document.id}" (${api.uri.path})`);
    }
    ids.add(id);
  }
}

async function readHistoricalOperationInfo(api: ServiceFile, operation: HistoricalOperation): Promise<OperationInfo> {
  const needsExtraction = [operation.specification, operation.requestSchema, operation.responseSchemas]
    .some((value) => value === undefined || value === null);
  const extracted = needsExtraction && apiSources(api).length
    ? await extractOperationSchemas(api, operation).catch(() => undefined)
    : undefined;
  return {
    id: operation.id,
    specification: operation.specification ?? extracted?.specification ?? {},
    requestSchema: operation.requestSchema ?? extracted?.requestSchema ?? {},
    responseSchemas: operation.responseSchemas ?? extracted?.responseSchemas ?? {},
  };
}

async function parseOperations(
  api: ServiceFile | undefined,
  chainUsage?: ChainUsageIndex,
): Promise<SystemOperation[]> {
  if (!api) {
    return [];
  }
  const modelId = api.document.id;
  const operations = api.document.content?.operations;
  if (!Array.isArray(operations) || operations.length === 0) {
    return [];
  }

  requireUniqueOperationIds(api, operations);

  const protoPaths = isApiFile(api) && api.document.content.specificationType === "protobuf"
    ? await readProtoPaths(api)
    : undefined;
  const graphqlPaths = isApiFile(api) && api.document.content.specificationType === "graphql" &&
    operations.some((operation) => isTypedOperation(operation) && operation.type === "graphql" &&
      !deriveMethodPath(operation).path)
    ? await readGraphqlPaths(api)
    : undefined;
  const usage = chainUsage ?? await scanChainUsage(undefined);

  return operations.map((op) => {
    const typed = isTypedOperation(op) ? op : undefined;
    const { method, path } = typed ? deriveMethodPath(typed) : {
      method: typeof op.method === "string" ? op.method : undefined,
      path: typeof op.path === "string" ? op.path : undefined,
    };
    let sourcePath: string | undefined;
    if (typed?.type === "protobuf") {
      sourcePath = protoPaths?.get(protoRpcName(typed.package, typed.service, typed.rpcMethod));
    } else if (typed?.type === "graphql" && typed.name !== undefined && !path) {
      sourcePath = graphqlPaths?.get(typed.operationType)?.get(typed.name);
    }
    return {
      id: op.id,
      name: op.name ?? "",
      description: op.description || "",
      method: method ?? "",
      path: sourcePath ?? path ?? "",
      ...(typed?.type === "asyncapi" ? { channel: typed.channel } : {}),
      modelId: modelId,
      chains: usage.forOperation(modelId, op.id),
      ...(!usage.complete && { chainsIncomplete: true }),
    };
  });
}

async function readGraphqlPaths(api: ServiceFile): Promise<Map<string, Map<string, string>> | undefined> {
  const sources = apiSources(api).filter(({ path }) =>
    /\.(graphql|graphqls|gql)$/i.test(path),
  );
  if (sources.length) {
    try {
      const contents = await Promise.all(
        sources.map(({ path }) => fileApi.readFileContent(resourceUri(api.uri, path))),
      );
      return GraphQLSpecificationParser.readOperationPaths(contents.join("\n\n"));
    } catch {
      // Keep the operation visible while its source is being edited.
    }
  }
  return undefined;
}

async function readProtoPaths(api: ServiceFile): Promise<Map<string, string> | undefined> {
  const protoSources = apiSources(api).filter(({ path }) => path.endsWith(".proto"));
  try {
    const contents = await Promise.all(protoSources.map(({ path }) =>
      fileApi.readFileContent(resourceUri(api.uri, path)),
    ));
    return ProtoSpecificationParser.readRpcPaths(contents);
  } catch {
    // Keep the saved operation visible while source files are being edited.
    return undefined;
  }
}

interface ChainUsageIndex {
  complete: boolean;
  forGroup(groupId: string): ChainUsage[];
  forVersion(versionId: string): ChainUsage[];
  forOperation(versionId: string, operationId: string): ChainUsage[];
}

interface ScannedChain {
  document: any;
  uri?: Uri;
  root?: Uri;
}

function formatChainLocation(uri?: Uri, root?: Uri): string | undefined {
  if (!uri) {
    return undefined;
  }
  if (root) {
    const rootPrefix = root.path.endsWith("/") ? root.path : `${root.path}/`;
    if (uri.path.startsWith(rootPrefix)) {
      return uri.path.slice(rootPrefix.length);
    }
  }
  return uri.path;
}

async function scanWorkspaceChains(strict: boolean): Promise<{ chains: ScannedChain[]; complete: boolean }> {
  const roots = vscode.workspace.workspaceFolders?.map(({ uri }) => uri) ?? [fileApi.getRootDirectory()];
  const chains: ScannedChain[] = [];
  const seen = new Set<string>();
  let complete = true;
  const onError = strict ? undefined : (uri: Uri, error: unknown) => {
    complete = false;
    const root = fileApi.getRootDirectory(uri);
    const reason = error instanceof Error ? error.message : String(error);
    console.warn(`API usage scan skipped "${formatChainLocation(uri, root)}". ${reason}`);
  };
  for (const root of roots) {
    try {
      await fileApi.findAndBuildChainsRecursively(
        root,
        (document: any, uri?: Uri) => {
          if (uri) {
            const key = uri.toString();
            if (seen.has(key)) {
              return undefined;
            }
            seen.add(key);
          }
          return { document, uri, root };
        },
        chains,
        onError,
      );
    } catch (error) {
      if (!onError) {
        throw error;
      }
      onError(root, error);
    }
  }
  return { chains, complete };
}

function addChainReference(map: Map<string, ChainUsage[]>, key: string, entity: ChainUsage): void {
  const list = map.get(key);
  if (list) {
    list.push(entity);
  } else {
    map.set(key, [entity]);
  }
}

async function indexChainReferences(
  entry: ScannedChain,
  serviceId: string | undefined,
  byGroup: Map<string, ChainUsage[]>,
  byVersion: Map<string, ChainUsage[]>,
  byOperation: Map<string, ChainUsage[]>,
  resolvesToService: (entry: ScannedChain) => Promise<boolean>,
): Promise<void> {
  const isWrapped = entry !== null && typeof entry === "object" && "document" in entry;
  const chain = isWrapped ? entry.document : entry;
  const location = isWrapped ? formatChainLocation(entry.uri, entry.root) : undefined;
  if (!chain || typeof chain !== "object") {
    throw new Error(
      location
        ? `Chain file "${location}" must contain a YAML object. Fix the file and retry.`
        : "Chain document must be an object",
    );
  }
  const elements = chain.content?.elements;
  if (elements === undefined) {
    return;
  }
  if (!Array.isArray(elements)) {
    throw new Error(
      location
        ? `Chain file "${location}" has an elements field that is not a list. Fix the field and retry.`
        : `Chain "${chain.id ?? ""}" has non-array elements`,
    );
  }
  const groupIds = new Set<string>();
  const versionIds = new Set<string>();
  const operationKeys = new Set<string>();
  const visit = (items: any[]): void => {
    for (const element of items) {
      const props = element?.properties;
      if (props && (!serviceId || !props.integrationSystemId || props.integrationSystemId === serviceId)) {
        if (typeof props.integrationSpecificationGroupId === "string") {
          groupIds.add(props.integrationSpecificationGroupId);
        }
        if (typeof props.integrationSpecificationId === "string") {
          versionIds.add(props.integrationSpecificationId);
          if (typeof props.integrationOperationId === "string") {
            operationKeys.add(`${props.integrationSpecificationId}\0${props.integrationOperationId}`);
          }
        }
      }
      const children = element?.children;
      if (children !== undefined) {
        if (!Array.isArray(children)) {
          throw new Error(
            location
              ? `Chain file "${location}" has an element whose children field is not a list. Fix the field and retry.`
              : `Chain "${chain.id ?? ""}" has non-array element children`,
          );
        }
        visit(children);
      }
    }
  };
  visit(elements);
  if (!(groupIds.size || versionIds.size || operationKeys.size) || !(await resolvesToService(entry))) {
    return;
  }
  const entity: ChainUsage = {
    id: chain.id,
    name: chain.name,
    description: chain.content?.description,
    ...(isWrapped && entry.uri && { filePath: entry.uri.toString() }),
  };
  for (const groupId of groupIds) {
    addChainReference(byGroup, groupId, entity);
  }
  for (const versionId of versionIds) {
    addChainReference(byVersion, versionId, entity);
  }
  for (const operationKey of operationKeys) {
    addChainReference(byOperation, operationKey, entity);
  }
}

function resolveChainService(serviceId: string | undefined, serviceFile: Uri | undefined) {
  const lookups = new Map<string, Promise<Uri | undefined>>();
  return async (entry: ScannedChain): Promise<boolean> => {
    if (!serviceId || !serviceFile || !entry.uri || !entry.root) {
      return true;
    }
    const project = projectDirectory(entry.uri, entry.root);
    const lookup = fileApi.findServiceFileInProject;
    if (!lookup) {
      return true;
    }
    const key = project.toString();
    let pending = lookups.get(key);
    if (!pending) {
      pending = lookup(project, serviceId);
      lookups.set(key, pending);
    }
    const localService = await pending;
    // A chain without a project-local service can use a service from another workspace folder.
    return !localService || localService.toString() === serviceFile.toString()
      || Uri.joinPath(localService, "..").toString() === Uri.joinPath(serviceFile, "..").toString()
        && !hasFileExtension(serviceFile, FILE_EXTENSIONS.service);
  };
}

async function scanChainUsage(serviceId: string | undefined, serviceFile?: Uri): Promise<ChainUsageIndex> {
  const scan = await scanWorkspaceChains(false);
  const byGroup = new Map<string, ChainUsage[]>();
  const byVersion = new Map<string, ChainUsage[]>();
  const byOperation = new Map<string, ChainUsage[]>();
  const resolvesToService = resolveChainService(serviceId, serviceFile);
  for (const chain of scan.chains) {
    try {
      await indexChainReferences(chain, serviceId, byGroup, byVersion, byOperation, resolvesToService);
    } catch (error) {
      scan.complete = false;
      console.warn("Skipping invalid chain while indexing API usage:", error);
    }
  }
  return {
    complete: scan.complete,
    forGroup: (groupId) => byGroup.get(groupId) ?? [],
    forVersion: (versionId) => byVersion.get(versionId) ?? [],
    forOperation: (versionId, operationId) => byOperation.get(`${versionId}\0${operationId}`) ?? [],
  };
}

export async function findChainsReferencingApi(
  serviceId: string | undefined,
  groupIds: Iterable<string>,
  versionIds: Iterable<string>,
  operationIds: Iterable<string> = [],
  includeService = false,
  serviceFile?: Uri,
): Promise<BaseEntity[]> {
  const groups = new Set(groupIds);
  const versions = new Set(versionIds);
  const operations = new Set(operationIds);
  const { chains } = await scanWorkspaceChains(true);
  const result: BaseEntity[] = [];
  const resolvesToService = resolveChainService(serviceId, serviceFile);
  for (const entry of chains) {
    const chain = entry.document;
    const location = formatChainLocation(entry.uri, entry.root);
    if (!chain || typeof chain !== "object") {
      throw new Error(
        location
          ? `Chain file "${location}" must contain a YAML object. Fix the file and retry.`
          : "Chain document must be an object",
      );
    }
    const elements = chain.content?.elements;
    if (elements === undefined) {
      continue;
    }
    if (!Array.isArray(elements)) {
      throw new Error(
        location
          ? `Chain file "${location}" has an elements field that is not a list. Fix the field and retry.`
          : `Chain "${chain.id ?? ""}" has non-array elements`,
      );
    }
    const matches = (element: any): boolean => {
      const props = element?.properties;
      const children = element?.children;
      if (children !== undefined && !Array.isArray(children)) {
        throw new Error(
          location
            ? `Chain file "${location}" has an element whose children field is not a list. Fix the field and retry.`
            : "Chain element has non-array children",
        );
      }
      return Boolean(
        props && (!serviceId || !props.integrationSystemId || props.integrationSystemId === serviceId) &&
        (includeService && props.integrationSystemId === serviceId || groups.has(props.integrationSpecificationGroupId) ||
          versions.has(props.integrationSpecificationId) || operations.has(props.integrationOperationId)),
      ) || Boolean(children?.some(matches));
    };
    if (elements.some(matches) && await resolvesToService(entry)) {
      result.push({ id: chain.id, name: chain.name, description: chain.content.description });
    }
  }
  return result;
}

export async function getServices(
  serviceFileUri: Uri,
): Promise<IntegrationSystem[]> {
  const ext = FILE_EXTENSIONS;
  if (hasFileExtension(serviceFileUri, ext.service)) {
    const service: any = await getMainService(serviceFileUri);
    if (!service) {
      return [];
    }

    return [await getService(serviceFileUri, service.id)];
  } else {
    const result: IntegrationSystem[] = [];
    const serviceFiles = await fileApi.findFiles(ext.service);
    for (const serviceFile of serviceFiles) {
      const service: any = await getMainService(serviceFile);
      result.push(await getService(serviceFile, service.id));
    }

    return result;
  }
}
