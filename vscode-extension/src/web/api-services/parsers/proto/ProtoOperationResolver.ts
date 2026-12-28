import {
  ProtoData,
  ResolvedProtoOperation,
  JsonSchema,
} from "./ProtoTypes";

export class ProtoOperationResolver {
  private readonly schemaBuilder: ProtoSchemaBuilder;

  constructor(private readonly protoData: ProtoData) {
    this.schemaBuilder = new ProtoSchemaBuilder(protoData.typeDefinitions);
  }

  resolve(selectedMethod?: string): ResolvedProtoOperation[] {
    const operations: ResolvedProtoOperation[] = [];
    for (const service of this.protoData.services) {
      const packageName = service.packageName ?? this.protoData.packageName;
      const javaPackage = service.javaPackage ?? this.protoData.javaPackage ?? packageName;
      const path = buildFullyQualifiedName(javaPackage, service.name);
      for (const method of service.methods) {
        if (selectedMethod && method.name.toLowerCase() !== selectedMethod.toLowerCase()) {
          continue;
        }
        const operationId = method.operationId;
        const requestSchema = this.schemaBuilder.buildSchema(
          method.requestType,
          "requests",
          packageName,
          operationId,
        );
        const responseSchema = this.schemaBuilder.buildSchema(
          method.responseType,
          "responses",
          packageName,
          operationId,
        );

        operations.push({
          operationId,
          rpcName: method.name,
          path,
          summary: method.comment,
          serviceName: service.name,
          packageName,
          javaPackage,
          requestStream: method.requestStream,
          responseStream: method.responseStream,
          requestType: method.requestType,
          responseType: method.responseType,
          requestSchema,
          responseSchema,
        });
      }
    }

    return operations;
  }
}

export function buildProtoOperationSpecification(
  operation: ResolvedProtoOperation,
  requestSchema: JsonSchema,
  responseSchema: JsonSchema,
): Record<string, unknown> {
  const specification: Record<string, unknown> = {
    operationId: operation.operationId,
  };

  if (operation.summary) {
    specification.summary = operation.summary;
  }

  specification.responses = {
    "200": {
      content: {
        "application/json": {
          schema: cloneSchema(responseSchema),
        },
      },
    },
  };

  specification.requestBody = {
    content: {
      "application/json": {
        schema: cloneSchema(requestSchema),
      },
    },
  };

  specification["x-grpc"] = {
    serviceName: operation.serviceName,
    methodName: operation.rpcName,
    servicePath: operation.path,
    requestType: operation.requestType,
    responseType: operation.responseType,
    requestStream: operation.requestStream,
    responseStream: operation.responseStream,
  };

  return specification;
}

class ProtoSchemaBuilder {
  constructor(private readonly typeDefinitions: Record<string, JsonSchema>) {}

  buildSchema(
    typeName: string,
    kind: "requests" | "responses",
    packageName: string,
    operationId: string,
  ): JsonSchema {
    const schema: Record<string, unknown> = {
      $id: `http://system.catalog/schemas/${kind}/${buildFullyQualifiedName(packageName, operationId)}`,
      $schema: "http://json-schema.org/draft-07/schema#",
      $ref: `#/definitions/${typeName}`,
      definitions: {},
    };

    const definitions: Record<string, JsonSchema> = {};
    this.collectRelatedTypes(definitions, typeName);
    schema.definitions = definitions;

    return schema as JsonSchema;
  }

  private collectRelatedTypes(
    target: Record<string, JsonSchema>,
    typeName: string,
  ): void {
    if (target[typeName]) {
      return;
    }

    const definition = this.typeDefinitions[typeName];
    if (!definition) {
      return;
    }

    target[typeName] = cloneSchema(definition);
    for (const referencedType of getReferencedTypeNames(definition)) {
      this.collectRelatedTypes(target, referencedType);
    }
  }
}

function getReferencedTypeNames(schema: JsonSchema | undefined): string[] {
  if (!schema || typeof schema !== "object") {
    return [];
  }

  const record = schema as Record<string, unknown>;
  if ("$ref" in record && typeof record["$ref"] === "string") {
    const reference = record["$ref"] as string;
    return [reference.substring(reference.lastIndexOf("/") + 1)];
  }

  if ("type" in record) {
    const typeValue = record.type;

    if (typeValue === "object") {
      const properties = record.properties as
        | Record<string, JsonSchema>
        | undefined;
      const additional = record.additionalProperties as JsonSchema | undefined;

      const referenced: string[] = [];

      if (properties) {
        for (const value of Object.values(properties)) {
          referenced.push(...getReferencedTypeNames(value));
        }
      }

      if (additional) {
        referenced.push(...getReferencedTypeNames(additional));
      }

      return referenced;
    }

    if (typeValue === "array") {
      const items = record.items as JsonSchema | undefined;
      return getReferencedTypeNames(items);
    }
  }

  return [];
}

function buildFullyQualifiedName(
  packageName: string | undefined,
  name: string,
): string {
  if (!packageName) {
    return name;
  }
  return `${packageName}.${name}`;
}

function cloneSchema<T extends JsonSchema>(schema: T): T {
  return JSON.parse(JSON.stringify(schema));
}
