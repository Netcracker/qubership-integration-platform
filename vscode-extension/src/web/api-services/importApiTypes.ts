import type { APIOperation } from "@netcracker/qip-schemas";
export type ImportSpecificationResult = {
  id: string;
  errorMessage?: string;
  warningMessage?: string;
  done: boolean;
  specificationGroupId: string;
};

export type SerializedFile = {
  name: string;
  size: number;
  type: string;
  lastModified: number;
  content: ArrayBuffer;
};

export type ImportSpecificationGroupRequest = {
  systemId: string;
  name: string;
  protocol?: string;
  files: SerializedFile[];
};

export enum ApiSpecificationType {
  HTTP = "HTTP",
  SOAP = "SOAP",
  GRAPHQL = "GRAPHQL",
  GRPC = "GRPC",
  ASYNC = "ASYNC",
  AMQP = "AMQP",
  MQTT = "MQTT",
  KAFKA = "KAFKA",
  REDIS = "REDIS",
  NATS = "NATS",
}

export const protocolByFormat: Record<APIOperation["type"], ApiSpecificationType> = {
  openapi: ApiSpecificationType.HTTP,
  asyncapi: ApiSpecificationType.ASYNC,
  graphql: ApiSpecificationType.GRAPHQL,
  protobuf: ApiSpecificationType.GRPC,
  wsdl: ApiSpecificationType.SOAP,
};

export function sourceFormat(protocol: ApiSpecificationType): APIOperation["type"] | undefined {
  const formats = Object.keys(protocolByFormat) as APIOperation["type"][];
  return formats.find((format) => protocolByFormat[format] === protocol);
}
