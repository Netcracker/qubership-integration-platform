import type {
  APIOperation,
  AsyncAPIAPIOperation,
  GraphQLOperation,
  OpenAPIOperation,
} from "@netcracker/qip-schemas";
import type { SystemOperation } from "@netcracker/qip-ui";

export type WritableOperation = Partial<SystemOperation> & {
  id: string;
  name: string;
  summary?: string;
  isDeprecated?: boolean;
  channel?: string;
  operationType?: string;
  sdl?: string;
  package?: string;
  service?: string;
  rpcMethod?: string;
  javaPackage?: string;
  protocol?: string;
  binding?: string;
  bindingNamespace?: string;
  specification?: unknown;
  requestSchema?: unknown;
  responseSchemas?: unknown;
};

const openApiMethods: readonly OpenAPIOperation["method"][] = [
  "get", "put", "post", "delete", "options", "head", "patch", "trace",
];
const asyncApiMethods: readonly AsyncAPIAPIOperation["method"][] = ["subscribe", "publish", "send", "receive"];
const graphqlOperationTypes: readonly GraphQLOperation["operationType"][] = ["query", "mutation", "subscription"];

export function toTypedApiOperation(
  operation: WritableOperation,
  specificationType: APIOperation["type"],
): APIOperation {
  const { id, name, description, specification } = operation;
  const base = { id, name, type: specificationType, description: description || undefined };
  switch (specificationType) {
    case "openapi":
      return {
        ...base,
        type: specificationType,
        specification: specification ?? undefined,
        summary: operation.summary,
        path: requiredField(operation.path, "path", id),
        method: enumField(operation.method?.toLowerCase(), openApiMethods, "method", id),
        isDeprecated: operation.isDeprecated,
      };
    case "asyncapi":
      return {
        ...base,
        type: specificationType,
        specification: specification ?? undefined,
        summary: operation.summary,
        channel: requiredField(operation.channel ?? operation.path, "channel", id),
        method: enumField(operation.method, asyncApiMethods, "method", id),
      };
    case "graphql":
      return {
        ...base,
        type: specificationType,
        specification: specification ?? undefined,
        operationType: enumField(operation.operationType ?? operation.method, graphqlOperationTypes, "operationType", id),
        sdl: operation.sdl ?? operation.path,
      };
    case "protobuf":
      return {
        ...base,
        type: specificationType,
        specification: specification ?? undefined,
        package: operation.package ?? "",
        service: requiredField(operation.service, "service", id),
        rpcMethod: requiredField(operation.rpcMethod ?? operation.method, "rpcMethod", id),
        javaPackage: operation.javaPackage,
      };
    case "wsdl": {
      const { protocol, binding, method, path } = operation;
      if ((protocol !== "SOAP" && protocol !== "HTTP") || !binding) {
        throw new Error(`WSDL operation "${id}" must have a SOAP or HTTP binding`);
      }
      return {
        ...base,
        type: specificationType,
        protocol,
        binding,
        bindingNamespace: operation.bindingNamespace,
        method: method === "POST" ? undefined : method,
        path: path || undefined,
      };
    }
  }
}

function requiredField(value: string | undefined, field: string, operationId: string): string {
  if (value === undefined) {
    throw new Error(`API operation "${operationId}" is missing "${field}"`);
  }
  return value;
}

function enumField<T extends string>(
  value: string | undefined,
  allowed: readonly T[],
  field: string,
  operationId: string,
): T {
  const match = allowed.find((entry) => entry === value);
  if (match === undefined) {
    throw new Error(`API operation "${operationId}" has an invalid "${field}"`);
  }
  return match;
}
