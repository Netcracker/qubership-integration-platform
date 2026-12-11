import type { OperationInfo } from "@netcracker/qip-ui";
import type { APIOperation } from "@netcracker/qip-schemas";
import { SpecificationProcessorService } from "../SpecificationProcessorService";
import { SpecificationTypeDetector } from "../../services/SpecificationTypeDetector";
import { createOpenApiSourceCache } from "./bundleOpenApiSources";
import { ApiSpecificationType } from "../importApiTypes";
import { extractFilename } from "../../response/file/fileExtensions";
import {
  apiRootSource,
  apiSources,
  isApiFile,
  isFileNotFound,
  resourceUri,
  ServiceFile,
} from "../../response/file/serviceFiles";
import { fileApi } from "../../response/file/fileApiProvider";
import { hasHistoricalGraphqlOperation, sameGraphqlField } from "./GraphQLSpecificationParser";
import {
  deriveMethodPath,
  isTypedOperation,
} from "./deriveTypedMethodPath";

const protocolByFormat: Record<string, ApiSpecificationType> = {
  openapi: ApiSpecificationType.HTTP,
  asyncapi: ApiSpecificationType.ASYNC,
  graphql: ApiSpecificationType.GRAPHQL,
  protobuf: ApiSpecificationType.GRPC,
  wsdl: ApiSpecificationType.SOAP,
};

export type PersistedOperation = APIOperation | HistoricalOperation;

export type HistoricalOperation = {
  id: string;
  name?: string;
  description?: string;
  method?: string;
  path?: string;
} & Partial<Omit<OperationInfo, "id">>;

export async function extractOperationSchemas(
  api: ServiceFile,
  operation: PersistedOperation,
  serviceProtocol?: string,
): Promise<Omit<OperationInfo, "id">> {
  const content = api.document.content;
  const processor = new SpecificationProcessorService();
  const sources = apiSources(api);
  if (isApiFile(api)) {
    const markedRoots = sources.filter(({ root }) => root);
    if (["openapi", "wsdl", "asyncapi"].includes(content.specificationType) && markedRoots.length > 1) {
      const format = content.specificationType === "openapi"
        ? "OpenAPI"
        : content.specificationType === "wsdl"
          ? "WSDL"
          : "AsyncAPI";
      throw new Error(`API "${api.document.id}" has multiple ${format} roots. Mark only one source as the root.`);
    }
    if (content.specificationType === "asyncapi" && sources.length > 1 && markedRoots.length === 0) {
      throw new Error(
        `API "${api.document.id}" has multiple AsyncAPI sources and no root. Mark one source as the root.`,
      );
    }
  }
  const root = apiRootSource(sources);
  if (!root) {
    const apiFile = extractFilename(api.uri);
    throw new Error(
      `API "${api.document.id}" has no specification source file for operation ${operation.id}. Restore the source file under the service resources directory, add its relative path to content.specifications in ${apiFile}, and reopen the operation.`,
    );
  }
  const separator = root.path.indexOf("/");
  const directory = separator >= 0 ? root.path.slice(0, separator + 1) : "";
  const prefix = sources.every(({ path }) => path.startsWith(directory)) ? directory : "";
  const openApiReadErrors = new Map<string, Error>();
  const wsdlReadErrors = new Map<string, Error>();
  async function readSource(source: typeof root, companionProtocol?: ApiSpecificationType) {
    try {
      const uri = resourceUri(api.uri, source.path);
      const xml = content.specificationType === "wsdl" || /\.(wsdl|xsd|xml)$/i.test(source.path);
      const name = source.path.slice(prefix.length);
      if (xml) {
        const bytes = await fileApi.readFileBytes(uri);
        return new File([Uint8Array.from(bytes)], name);
      }
      return new File([await fileApi.readFileContent(uri)], name);
    } catch (error) {
      if (isFileNotFound(error) && (companionProtocol === ApiSpecificationType.HTTP
          || companionProtocol === ApiSpecificationType.GRAPHQL || companionProtocol === ApiSpecificationType.SOAP)) {
        return undefined;
      }
      const failure = new Error(`Cannot read source "${source.path}" for operation ${operation.id}: ` +
        `${error instanceof Error ? error.message : String(error)}`);
      if (companionProtocol === ApiSpecificationType.HTTP) {
        const advice = error instanceof Error && "code" in error && error.code === "NoPermissions"
          ? "The workspace denied read access. Restore access and reopen the operation."
          : "Check that the file is available and reopen the operation.";
        openApiReadErrors.set(source.path.slice(prefix.length), new Error(
          `Cannot read OpenAPI source "${source.path}" for operation "${operation.id}". ${advice}`,
        ));
        return undefined;
      }
      if (companionProtocol === ApiSpecificationType.SOAP) {
        wsdlReadErrors.set(source.path.slice(prefix.length), new Error(
          `Cannot read WSDL dependency "${source.path}". Restore access to the file, then reopen the operation.`,
        ));
        return undefined;
      }
      throw failure;
    }
  }

  const main = (await readSource(root))!;
  try {
    const raw = await SpecificationTypeDetector.readSource(main);
    const format = isApiFile(api)
      ? content.specificationType
      : processor.getSpecificationFormat(
          main,
          raw,
          SpecificationTypeDetector.parse(raw),
        );
    const protocol = protocolByFormat[format];
    if (!protocol) {
      throw new Error(`Unknown specification type "${format}"`);
    }
    const files = (await Promise.all(sources.map((source) => source === root
      ? Promise.resolve(main)
      : readSource(source, protocol)))).filter((file) => file !== undefined);
    const typed = isTypedOperation(operation) ? operation : undefined;
    const { method, path } = typed ? deriveMethodPath(typed) : {
      method: typeof operation.method === "string" ? operation.method : undefined,
      path: operation.path,
    };
    const location = protocol === ApiSpecificationType.HTTP && typeof path === "string" && method
      ? { path, method: method.toLowerCase() } : undefined;
    const strictWsdl = isApiFile(api) && protocol === ApiSpecificationType.SOAP;
    const requireWsdlImports = strictWsdl;
    const openApiCache = openApiReadErrors.size ? createOpenApiSourceCache(await Promise.all(files.map(async (file) => ({
      path: file.name, text: await SpecificationTypeDetector.readSource(file),
    }))), openApiReadErrors) : undefined;
    const parsed = await processor.createOperationsFromFile(
      main,
      protocol,
      "extract",
      files,
      undefined,
      undefined,
      location,
      requireWsdlImports,
      openApiCache,
      strictWsdl,
      { allowFlatWsdlSources: strictWsdl, wsdlReadErrors, asyncProtocol: serviceProtocol },
    );
    const candidates = parsed.filter(
      (candidate) => candidate.method?.toLowerCase() === method?.toLowerCase(),
    );
    if (protocol === ApiSpecificationType.GRAPHQL) {
      const specification = typeof operation.specification === "object" && operation.specification !== null
        ? operation.specification
        : undefined;
      const savedSdl = specification && "operation" in specification && typeof specification.operation === "string" &&
        (specification.operation === path || path === operation.name)
        ? specification.operation
        : undefined;
      const field = savedSdl ?? (typeof path === "string" && path !== operation.name ? path : undefined);
      const current = candidates.find((candidate) => {
        const candidateSdl = candidate.sdl ?? candidate.path;
        return candidateSdl === path ||
          candidate.name === operation.name && (field === undefined || sameGraphqlField(field, candidateSdl));
      });
      if (savedSdl !== undefined && (current || typed?.type === "graphql" &&
          typeof operation.name === "string" &&
          hasHistoricalGraphqlOperation(
            format === "graphql" && files.length > 1
              ? (await Promise.all(files.map((file) => SpecificationTypeDetector.readSource(file)))).join("\n\n")
              : raw,
            method,
            operation.name,
            savedSdl,
          ))) {
        return { specification: { ...specification }, requestSchema: {}, responseSchemas: {} };
      }
      if (current) {
        return { specification: current.specification, requestSchema: {}, responseSchemas: {} };
      }
      throw new Error(`No matching ${method ?? "GraphQL"} field for ${field ?? operation.name ?? path ?? operation.id}`);
    }
    let match;
    if (typed?.type === "protobuf") {
      const rpcMatches = candidates.filter((candidate) =>
        candidate.service === typed.service && candidate.rpcMethod === typed.rpcMethod);
      match = rpcMatches.find((candidate) => candidate.package === typed.package);
      // Older API files use "null" for both package fields when the source has no package.
      if (!match && typed.package === "null" && typed.javaPackage === "null") {
        match = rpcMatches.find((candidate) => candidate.package === "");
      }
    } else {
      const pathMatches = candidates.filter((candidate) => candidate.path === path);
      const historicalProtoMatches = protocol === ApiSpecificationType.GRPC && pathMatches.length === 0 &&
        typeof path === "string" && path.startsWith("null.")
        ? candidates.filter((candidate) => candidate.path === path.slice("null.".length))
        : [];
      const nameMatches = [...pathMatches, ...historicalProtoMatches]
        .filter((candidate) => candidate.name === operation.name);
      const wsdl = typed?.type === "wsdl" ? typed : undefined;
      if (wsdl?.binding) {
        const bindings = nameMatches.filter((candidate) => candidate.binding === wsdl.binding
          && (wsdl.bindingNamespace === undefined || candidate.bindingNamespace === wsdl.bindingNamespace)
          && (!wsdl.protocol || candidate.protocol === wsdl.protocol));
        if (bindings.length > 1) {
          throw new Error(`The WSDL binding "${wsdl.binding}" is ambiguous. Specify bindingNamespace in the API operation.`);
        }
        match = bindings[0];
      } else if (pathMatches.length === 1) {
        match = pathMatches[0];
      } else if (nameMatches.length === 1) {
        match = nameMatches[0];
      }
    }
    if (!match) {
      throw new Error("The operation was not found in the source");
    }

    if (protocol === ApiSpecificationType.SOAP) {
      const specification = isApiFile(api) && match.protocol && match.binding
        ? {
            protocol: match.protocol,
            binding: match.binding,
            ...(typed?.type === "wsdl" && typed.bindingNamespace !== undefined
                && { bindingNamespace: match.bindingNamespace }),
          }
        : {};
      return {
        specification,
        requestSchema: match.requestSchema ?? {},
        responseSchemas: match.responseSchemas ?? {},
      };
    }
    return {
      specification: match.specification ?? {},
      requestSchema: match.requestSchema ?? {},
      responseSchemas: match.responseSchemas ?? {},
    };
  } catch (error) {
    const message = error instanceof Error ? error.message : String(error);
    if (message.startsWith("Invalid GraphQL SDL in ")) {
      throw new Error(
        `Cannot extract schemas for operation ${operation.id}: ${message}`,
      );
    }
    throw new Error(
      `Cannot extract schemas from "${root.path}" for operation ${operation.id}: ${message}`,
    );
  }
}
