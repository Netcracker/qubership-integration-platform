import { convertSwagger2ToOpenApi3 } from "./swagger2Conversion";

import {
  createSchemaFromType,
  expandSchema,
  projectParameterSchema,
  resolveSchemaRoot,
  resolveReferencedObject,
} from "./openApiSchemaResolver";

import { OPENAPI_HTTP_METHODS, type OpenApiOperationLocation } from "../api-services/parsers/parserTypes";
import { CIP_SCHEMA_URLS } from "./cipSchemas";

function compareMediaTypes(left: string, right: string): number {
  if (left === right) {
    return 0;
  }
  return left < right ? -1 : 1;
}

export class CipSpecificationGenerator {
  private static buildSpecification(
    specId: string,
    name: string,
    version: string,
    operations: any[],
    fileName: string,
    sourceData: any,
    extraContent: Record<string, any> = {},
  ) {
    return {
      $schema: CIP_SCHEMA_URLS.SPECIFICATION,
      id: specId,
      name,
      content: {
        deprecated: false,
        version,
        source: "MANUAL",
        operations,
        specificationSources: this.buildSpecificationSources(specId, fileName, sourceData),
        ...extraContent,
      },
    };
  }

  private static buildSpecificationSources(specId: string, fileName: string, sourceData: any) {
    return [
      {
        id: this.generateId(),
        name: fileName,
        sourceHash: this.calculateHash(JSON.stringify(sourceData)),
        fileName: `source-${specId}/${fileName}`,
        mainSource: true,
      },
    ];
  }

  /**
   * Creates CIP specification from OpenAPI 3.0 or Swagger 2.0
   */
  static createCipSpecificationFromOpenApi(openApiSpec: any, fileName: string, specificationId: string): any {
    return this.buildSpecification(
      specificationId,
      openApiSpec.info?.version || "1.0.0",
      openApiSpec.info?.version || "1.0.0",
      this.buildOperationsFromOpenApi(openApiSpec, specificationId),
      fileName,
      openApiSpec,
    );
  }

  /**
   * The operations alone, for the import, which writes its own specification document around them.
   * Taking the whole specification for its `content.operations` also mints a
   * `specificationSources[].id` that reaches no file.
   */
  static buildOperationsFromOpenApi(
    openApiSpec: any,
    specificationId: string,
    selected?: OpenApiOperationLocation,
    metadataOnly = false,
  ): any[] {
    // Determine OpenAPI version and convert Swagger 2.0 to OpenAPI 3.0 if needed
    const isOpenApi3 = openApiSpec.openapi && openApiSpec.openapi.startsWith("3.");
    const isSwagger2 = openApiSpec.swagger && openApiSpec.swagger.startsWith("2.");

    if (!isOpenApi3 && !isSwagger2) {
      throw new Error("Invalid OpenAPI/Swagger specification");
    }

    // Convert Swagger 2.0 to OpenAPI 3.0 for unified processing
    let processedSpec = openApiSpec;
    if (isSwagger2) {
      processedSpec = convertSwagger2ToOpenApi3(openApiSpec, selected);
    }

    const operations: any[] = [];

    if (processedSpec.paths) {
      for (const [path, pathItem] of Object.entries(processedSpec.paths)) {
        if (selected && selected.path !== path) {
          continue;
        }
        const pathItemObj = resolveReferencedObject(pathItem, processedSpec);

        const pathParameters = (pathItemObj.parameters ?? []).map((parameter: any) =>
          resolveReferencedObject(parameter, processedSpec),
        );
        for (const [method, operation] of Object.entries(pathItemObj)) {
          const verb = method.toLowerCase();
          if (OPENAPI_HTTP_METHODS.has(verb) && (!selected || selected.method === verb)) {
            const operationObj = operation as any;
            const cipOperation = this.createCipOperation(
              operationObj,
              method.toUpperCase(),
              path,
              processedSpec,
              specificationId,
              pathParameters,
              metadataOnly,
            );
            operations.push(cipOperation);
          }
        }
      }
    }

    return operations;
  }

  /**
   * Creates CIP operation from OpenAPI operation
   */
  private static createCipOperation(
    operation: any,
    method: string,
    path: string,
    openApiSpec: any,
    specificationId: string,
    pathParameters: any[],
    metadataOnly: boolean,
  ): any {
    if (Array.isArray(operation.parameters)) {
      operation = {
        ...operation,
        parameters: operation.parameters.map((parameter: any) =>
          resolveReferencedObject(parameter, openApiSpec),
        ),
      };
    }
    const operationId = operation.operationId || this.generateOperationId(method, path);
    const parameters = [
      ...(operation.parameters ?? []),
      ...pathParameters.filter(
        (parameter) =>
          !operation.parameters?.some(
            (override: any) => override.in === parameter.in && override.name === parameter.name,
          ),
      ),
    ];
    if (metadataOnly) {
      this.validateBodies(operation, openApiSpec);
    }
    const effectiveOperation = parameters.length
      ? {
          ...operation,
          parameters: parameters.map((parameter) => projectParameterSchema(parameter, openApiSpec)),
        }
      : operation;

    return {
      id: `${specificationId}-${operationId}`,
      name: operationId,
      summary: operation.summary,
      isDeprecated: operation.deprecated,
      method: method,
      path: path,
      specification: this.reorderSpecificationFields(effectiveOperation),
      ...(metadataOnly
        ? {}
        : {
            requestSchema: this.createRequestSchema(effectiveOperation, openApiSpec),
            responseSchemas: this.createResponseSchemas(operation, openApiSpec),
          }),
    };
  }

  /**
   * Reorders fields in specification object according to backend order
   */
  private static reorderSpecificationFields(operation: any): any {
    const orderedSpec: any = {};

    // Field order as in backend
    const fieldOrder = [
      "tags",
      "summary",
      "security",
      "responses",
      "operationId",
      "requestBody",
      "x-codegen-request-body-name",
      "description",
      "parameters",
      "deprecated",
    ];

    // Add fields in correct order
    for (const field of fieldOrder) {
      if (operation[field] !== undefined) {
        if (field === "parameters") {
          // Handle parameters specially - wrap in schema
          orderedSpec[field] = this.processParametersForSpecification(operation[field]);
        } else {
          orderedSpec[field] = operation[field];
        }
      }
    }

    // Add remaining fields not in the list
    for (const key in operation) {
      if (!fieldOrder.includes(key) && operation[key] !== undefined) {
        orderedSpec[key] = operation[key];
      }
    }

    return orderedSpec;
  }

  /**
   * Processes parameters for specification object - wraps in schema
   */
  private static processParametersForSpecification(parameters: any[]): any[] {
    if (!parameters || !Array.isArray(parameters)) {
      return parameters;
    }

    return parameters.map((param: any) => this.processParameter(param));
  }

  /**
   * Processes single parameter
   */
  private static processParameter(param: any): any {
    const paramObj: any = {
      in: param.in,
      name: param.name,
    };

    // If there's a schema, use it, otherwise create from type/format
    if (param.schema) {
      paramObj.schema = param.schema;
    } else if (param.type) {
      paramObj.schema = createSchemaFromType(param);
    } else {
      paramObj.schema = {};
    }

    const defaultStyle = param.in === "path" || param.in === "header" ? "simple" : "form";
    paramObj.style = param.style ?? defaultStyle;
    paramObj.explode = param.explode ?? paramObj.style === "form";
    paramObj.required = param.required ?? param.in === "path";
    if (param.description !== undefined) {
      paramObj.description = param.description;
    }

    return paramObj;
  }

  private static validateBodies(operation: any, openApiSpec: any): void {
    for (const body of [operation.requestBody, ...Object.values(operation.responses ?? {})]) {
      const resolved = resolveReferencedObject(body, openApiSpec);
      for (const media of Object.values<any>(resolved?.content ?? {})) {
        if (media.schema?.$ref) {
          resolveSchemaRoot(media.schema, openApiSpec);
        }
      }
    }
  }

  /**
   * Creates request schema
   */
  private static createRequestSchema(operation: any, openApiSpec: any): any {
    const requestSchema: any = {};

    // Handle parameters (only path, query, header parameters)
    if (operation.parameters && operation.parameters.length > 0) {
      const nonBodyParams = operation.parameters.filter((parameter: any) =>
        ["path", "query", "header"].includes(parameter.in),
      );
      if (nonBodyParams.length > 0) {
        requestSchema.parameters = nonBodyParams.map((param: any) => this.processParameter(param));
      }
    }

    // Handle requestBody (OpenAPI 3.0)
    const requestBody = resolveReferencedObject(operation.requestBody, openApiSpec);
    if (requestBody?.content) {
      // Sort content types for consistent order
      const sortedContentTypes = Object.keys(requestBody.content).sort(compareMediaTypes);

      for (const contentType of sortedContentTypes) {
        const content = requestBody.content[contentType] as any;
        if (content.schema || content.schema === false) {
          // For requestSchema always do full expansion
          requestSchema[contentType] = expandSchema(content.schema, openApiSpec);
        }
      }
    }

    return requestSchema;
  }

  /**
   * Creates response schemas
   */
  private static createResponseSchemas(operation: any, openApiSpec: any): any {
    const responseSchemas: any = {};

    if (operation.responses) {
      // Sort status codes for consistent order
      const sortedStatusCodes = Object.keys(operation.responses).sort((a, b) => {
        // First numeric codes, then default
        if (a === "default") {
          return 1;
        }
        if (b === "default") {
          return -1;
        }
        return parseInt(a) - parseInt(b);
      });

      for (const statusCode of sortedStatusCodes) {
        const response = resolveReferencedObject(operation.responses[statusCode], openApiSpec);
        responseSchemas[statusCode] = {};

        if (response.content) {
          // Sort content types for consistent order
          const sortedContentTypes = Object.keys(response.content).sort(compareMediaTypes);

          for (const contentType of sortedContentTypes) {
            const content = response.content[contentType] as any;
            if (content.schema || content.schema === false) {
              // For responseSchemas always do full expansion
              responseSchemas[statusCode][contentType] = expandSchema(content.schema, openApiSpec);
            }
          }
        }
      }
    }

    return responseSchemas;
  }

  /**
   * Generates ID
   */
  private static generateId(): string {
    return crypto.randomUUID();
  }

  /**
   * Generates operation ID
   */
  private static generateOperationId(method: string, path: string): string {
    const pathParts = path.split("/").filter((part) => part && !part.startsWith("{"));
    const operationName = pathParts.length > 0 ? pathParts[pathParts.length - 1] : "operation";
    return `${method.toLowerCase()}${operationName.charAt(0).toUpperCase()}${operationName.slice(1)}`;
  }

  /**
   * Calculates string hash
   */
  private static calculateHash(str: string): string {
    let hash = 0;
    for (let i = 0; i < str.length; i++) {
      const char = str.charCodeAt(i);
      hash = (hash << 5) - hash + char;
      hash = hash & hash; // Convert to 32bit integer
    }
    return Math.abs(hash).toString(16);
  }
}
