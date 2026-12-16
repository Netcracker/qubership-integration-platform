import { operationSources } from "./operationSources";

import type { APIOperation } from "@netcracker/qip-schemas";
import type { OperationInfo } from "@netcracker/qip-ui";
import { isApiFile, ServiceFile } from "../../response/file/serviceFiles";
import { SpecificationTypeDetector } from "../../services/SpecificationTypeDetector";
import { SpecificationProcessorService } from "../SpecificationProcessorService";
import { ApiSpecificationType } from "../importApiTypes";
import { hasHistoricalGraphqlOperation, sameGraphqlField } from "./GraphQLSpecificationParser";
import { deriveMethodPath, isTypedOperation } from "./deriveTypedMethodPath";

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
  const processor = new SpecificationProcessorService();
  const { root, load } = await operationSources(api, operation, processor);
  try {
    const { main, raw, format, protocol, options } = await load();
    const { allFiles: files, contentCache } = options;
    const typed = isTypedOperation(operation) ? operation : undefined;
    const { method, path } = typed
      ? deriveMethodPath(typed)
      : {
          method: typeof operation.method === "string" ? operation.method : undefined,
          path: operation.path,
        };
    const location =
      protocol === ApiSpecificationType.HTTP && typeof path === "string" && method
        ? { path, method: method.toLowerCase() }
        : undefined;
    const parsed = await processor.parseOperations(main, protocol, "extract", {
      ...options,
      openApiOperation: location,
      selected: { method, path: typeof path === "string" ? path : undefined, name: operation.name },
      asyncProtocol: serviceProtocol,
    });
    const candidates = parsed.filter(
      (candidate) => candidate.method?.toLowerCase() === method?.toLowerCase(),
    );
    if (protocol === ApiSpecificationType.GRAPHQL) {
      const specification =
        typeof operation.specification === "object" && operation.specification !== null
          ? operation.specification
          : undefined;
      const savedSdl =
        specification &&
        "operation" in specification &&
        typeof specification.operation === "string" &&
        (specification.operation === path || path === operation.name)
          ? specification.operation
          : undefined;
      const field = savedSdl ?? (typeof path === "string" && path !== operation.name ? path : undefined);
      const current = candidates.find((candidate) => {
        const candidateSdl = candidate.sdl ?? candidate.path;
        return (
          candidateSdl === path ||
          (candidate.name === operation.name &&
            (field === undefined || sameGraphqlField(field, candidateSdl)))
        );
      });
      if (
        savedSdl !== undefined &&
        (current ||
          (typed?.type === "graphql" &&
            typeof operation.name === "string" &&
            hasHistoricalGraphqlOperation(
              format === "graphql" && files.length > 1
                ? (
                    await Promise.all(
                      files.map((file) => SpecificationTypeDetector.readSource(file, contentCache)),
                    )
                  ).join("\n\n")
                : raw,
              method,
              operation.name,
              savedSdl,
            )))
      ) {
        return { specification: { ...specification }, requestSchema: {}, responseSchemas: {} };
      }
      if (current) {
        return { specification: current.specification, requestSchema: {}, responseSchemas: {} };
      }
      throw new Error(
        `No matching ${method ?? "GraphQL"} field for ${field ?? operation.name ?? path ?? operation.id}`,
      );
    }
    let match;
    if (typed?.type === "protobuf") {
      const rpcMatches = candidates.filter(
        (candidate) => candidate.service === typed.service && candidate.rpcMethod === typed.rpcMethod,
      );
      match = rpcMatches.find((candidate) => candidate.package === typed.package);
      // Older API files use "null" for both package fields when the source has no package.
      if (!match && typed.package === "null" && typed.javaPackage === "null") {
        match = rpcMatches.find((candidate) => candidate.package === "");
      }
    } else {
      const pathMatches = candidates.filter((candidate) => candidate.path === path);
      const historicalProtoMatches =
        protocol === ApiSpecificationType.GRPC &&
        pathMatches.length === 0 &&
        typeof path === "string" &&
        path.startsWith("null.")
          ? candidates.filter((candidate) => candidate.path === path.slice("null.".length))
          : [];
      const nameMatches = [...pathMatches, ...historicalProtoMatches].filter(
        (candidate) => candidate.name === operation.name,
      );
      const wsdl = typed?.type === "wsdl" ? typed : undefined;
      if (wsdl?.binding) {
        const bindings = nameMatches.filter(
          (candidate) =>
            candidate.binding === wsdl.binding &&
            (wsdl.bindingNamespace === undefined || candidate.bindingNamespace === wsdl.bindingNamespace) &&
            (!wsdl.protocol || candidate.protocol === wsdl.protocol),
        );
        if (bindings.length > 1) {
          throw new Error(
            `The WSDL binding "${wsdl.binding}" is ambiguous. Specify bindingNamespace in the API operation.`,
          );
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
      const specification =
        isApiFile(api) && match.protocol && match.binding
          ? {
              protocol: match.protocol,
              binding: match.binding,
              ...(typed?.type === "wsdl" &&
                typed.bindingNamespace !== undefined && { bindingNamespace: match.bindingNamespace }),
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
      throw new Error(`Cannot extract schemas for operation ${operation.id}: ${message}`);
    }
    throw new Error(`Cannot extract schemas from "${root.path}" for operation ${operation.id}: ${message}`);
  }
}
