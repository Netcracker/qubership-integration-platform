import { CIP_SCHEMA_URLS } from "./cipSchemas";
import { OPENAPI_HTTP_METHODS, type OpenApiOperationLocation } from "../api-services/parsers/parserTypes";
import { SUBSCHEMA_KEYWORDS, SUBSCHEMA_MAP_KEYWORDS } from "../api-services/parsers/openApiSubschemaKeywords";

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
        specificationSources: this.buildSpecificationSources(
          specId,
          fileName,
          sourceData,
        ),
        ...extraContent,
      },
    };
  }

  private static buildSpecificationSources(
    specId: string,
    fileName: string,
    sourceData: any,
  ) {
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
  static createCipSpecificationFromOpenApi(
    openApiSpec: any,
    fileName: string,
    specificationId: string,
  ): any {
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
  ): any[] {
    // Determine OpenAPI version and convert Swagger 2.0 to OpenAPI 3.0 if needed
    const isOpenApi3 =
      openApiSpec.openapi && openApiSpec.openapi.startsWith("3.");
    const isSwagger2 =
      openApiSpec.swagger && openApiSpec.swagger.startsWith("2.");

    if (!isOpenApi3 && !isSwagger2) {
      throw new Error("Invalid OpenAPI/Swagger specification");
    }

    // Convert Swagger 2.0 to OpenAPI 3.0 for unified processing
    let processedSpec = openApiSpec;
    if (isSwagger2) {
      processedSpec = this.convertSwagger2ToOpenApi3(openApiSpec, selected);
    }

    const operations: any[] = [];

    if (processedSpec.paths) {
      for (const [path, pathItem] of Object.entries(processedSpec.paths)) {
        if (selected && selected.path !== path) {
          continue;
        }
        const pathItemObj = this.resolveReferencedObject(
          pathItem,
          processedSpec,
        );

        const pathParameters = (pathItemObj.parameters ?? []).map((parameter: any) =>
          this.resolveReferencedObject(parameter, processedSpec),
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
  ): any {
    if (Array.isArray(operation.parameters)) {
      operation = {
        ...operation,
        parameters: operation.parameters.map((parameter: any) =>
          this.resolveReferencedObject(parameter, openApiSpec),
        ),
      };
    }
    const operationId =
      operation.operationId || this.generateOperationId(method, path);
    const parameters = [...(operation.parameters ?? []), ...pathParameters.filter(
      (parameter) => !operation.parameters?.some(
        (override: any) => override.in === parameter.in && override.name === parameter.name,
      ),
    )];
    const effectiveOperation = parameters.length ? {
      ...operation,
      parameters: parameters.map((parameter) => this.projectParameterSchema(parameter, openApiSpec)),
    } : operation;

    return {
      id: `${specificationId}-${operationId}`,
      name: operationId,
      summary: operation.summary,
      isDeprecated: operation.deprecated,
      method: method,
      path: path,
      specification: this.reorderSpecificationFields(effectiveOperation),
      requestSchema: this.createRequestSchema(effectiveOperation, openApiSpec),
      responseSchemas: this.createResponseSchemas(operation, openApiSpec),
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
          orderedSpec[field] = this.processParametersForSpecification(
            operation[field],
          );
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

  private static projectParameterSchema(parameter: any, openApiSpec: any): any {
    const schema = parameter.schema;
    return this.hasDocumentSchemaRef(schema, openApiSpec)
      ? { ...parameter, schema: this.expandSchema(schema, openApiSpec) }
      : parameter;
  }

  private static hasDocumentSchemaRef(schema: any, openApiSpec: any): boolean {
    if (!schema || typeof schema !== "object") {
      return false;
    }
    if (Array.isArray(schema)) {
      return schema.some((child) => this.hasDocumentSchemaRef(child, openApiSpec));
    }
    return typeof schema.$ref === "string" && this.findRef(schema.$ref, openApiSpec) !== undefined
      || SUBSCHEMA_KEYWORDS.some((key) => this.hasDocumentSchemaRef(schema[key], openApiSpec))
      || SUBSCHEMA_MAP_KEYWORDS.some((key) => Object.values(schema[key] ?? {}).some(
        (child) => this.hasDocumentSchemaRef(child, openApiSpec),
      ));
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
      paramObj.schema = this.createSchemaFromType(param);
    } else {
      paramObj.schema = {};
    }

    const defaultStyle = param.in === "path" || param.in === "header" ? "simple" : "form";
    paramObj.style = param.style ?? defaultStyle;
    paramObj.explode = param.explode ?? (paramObj.style === "form");
    paramObj.required = param.required ?? (param.in === "path");
    if (param.description !== undefined) {
      paramObj.description = param.description;
    }

    return paramObj;
  }

  /**
   * Creates schema from type and format
   */
  private static createSchemaFromType(param: any): any {
    const schema: any = {
      type: param.type,
      format: param.format,
    };

    // Add additional properties to schema if they exist
    const additionalProps = [
      "minimum",
      "maximum",
      "minLength",
      "maxLength",
      "pattern",
      "enum",
      "items",
      "minItems",
      "maxItems",
      "uniqueItems",
      "default",
      "multipleOf",
      "exclusiveMinimum",
      "exclusiveMaximum",
    ];
    for (const prop of additionalProps) {
      if (param[prop] !== undefined) {
        schema[prop] = param[prop];
      }
    }

    return schema;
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
        requestSchema.parameters = nonBodyParams.map((param: any) =>
          this.processParameter(param),
        );
      }
    }

    // Handle requestBody (OpenAPI 3.0)
    const requestBody = this.resolveReferencedObject(
      operation.requestBody,
      openApiSpec,
    );
    if (requestBody?.content) {
      // Sort content types for consistent order
      const sortedContentTypes = Object.keys(requestBody.content).sort(compareMediaTypes);

      for (const contentType of sortedContentTypes) {
        const content = requestBody.content[contentType] as any;
        if (content.schema || content.schema === false) {
          // For requestSchema always do full expansion
          requestSchema[contentType] = this.expandSchema(
            content.schema,
            openApiSpec,
          );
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
      const sortedStatusCodes = Object.keys(operation.responses).sort(
        (a, b) => {
          // First numeric codes, then default
          if (a === "default") {
            return 1;
          }
          if (b === "default") {
            return -1;
          }
          return parseInt(a) - parseInt(b);
        },
      );

      for (const statusCode of sortedStatusCodes) {
        const response = this.resolveReferencedObject(
          operation.responses[statusCode],
          openApiSpec,
        );
        responseSchemas[statusCode] = {};

        if (response.content) {
          // Sort content types for consistent order
          const sortedContentTypes = Object.keys(response.content).sort(compareMediaTypes);

          for (const contentType of sortedContentTypes) {
            const content = response.content[contentType] as any;
            if (content.schema || content.schema === false) {
              // For responseSchemas always do full expansion
              responseSchemas[statusCode][contentType] = this.expandSchema(
                content.schema,
                openApiSpec,
              );
            }
          }
        }
      }
    }

    return responseSchemas;
  }

  /**
   * Expands schema, resolving references and creating full JSON Schema
   * while collecting referenced definitions for backward compatibility.
   */
  private static expandSchema(
    schema: any,
    openApiSpec: any,
    schemaName?: string,
    visited: Set<string> = new Set(),
    definitions: Record<string, any> = Object.create(null),
  ): any {
    if (schema === false) {
      schema = { not: {} };
    } else if (!schema) {
      return {};
    }

    if (schema.$ref) {
      if (visited.has(schema.$ref)) {
        throw new Error(`Circular OpenAPI reference "${schema.$ref}"`);
      }
      const resolvedSchema = this.resolveRef(schema.$ref, openApiSpec);
      const refSchemaName = this.extractSchemaNameFromRef(schema.$ref);
      const newVisited = new Set(visited);
      newVisited.add(schema.$ref);
      return this.expandSchema(
        resolvedSchema,
        openApiSpec,
        refSchemaName,
        newVisited,
        definitions,
      );
    }

    if (schema.type === "array" && schema.items?.$ref && Object.keys(schema.items).length === 1) {
      const itemRef = schema.items.$ref;
      schema = { ...schema, items: this.resolveRef(itemRef, openApiSpec) };
      schemaName = this.extractSchemaNameFromRef(itemRef) ?? "Schema";
    }

    const expandedSchema = this.expandSchemaInternal(
      schema,
      openApiSpec,
      schemaName,
      new Set(),
      definitions,
      true,
    );

    expandedSchema.definitions =
      Object.keys(definitions).length > 0 ? definitions : {};

    return expandedSchema;
  }

  private static expandSchemaInternal(
    schema: any,
    openApiSpec: any,
    schemaName: string | undefined,
    visited: Set<string>,
    definitions: Record<string, any>,
    isRoot: boolean,
  ): any {
    if (!schema) {
      return {};
    }

    if (schema.$ref) {
      return this.convertRefToDefinition(
        schema.$ref,
        openApiSpec,
        visited,
        definitions,
      );
    }

    const expanded: any = { ...schema };

    if (!isRoot) {
      delete expanded.$id;
    }
    delete expanded.$anchor;
    if (isRoot) {
      expanded.$id ??= `http://system.catalog/schemas/#/components/schemas/${schemaName || schema.title || "Schema"}`;
      expanded.$schema = "http://json-schema.org/draft-07/schema#";
    }

    if (expanded.required && Array.isArray(expanded.required)) {
      expanded.required = expanded.required.map((item: any) =>
        typeof item === "string" ? `${item}` : item,
      );
    }

    for (const key of SUBSCHEMA_MAP_KEYWORDS) {
      if (schema[key]) {
        expanded[key] = Object.fromEntries(Object.entries(schema[key]).map(([name, property]) => [
          name,
          this.expandProperty(property, openApiSpec, visited, definitions),
        ]));
      }
    }

    for (const keyword of SUBSCHEMA_KEYWORDS) {
      if (schema[keyword] !== undefined) {
        expanded[keyword] = this.expandProperty(
          schema[keyword],
          openApiSpec,
          visited,
          definitions,
        );
      }
    }

    if (expanded.dependentSchemas) {
      const dependencies = Object.entries(expanded.dependentSchemas).map(([name, dependency]) => ({
        if: { type: "object", required: [name] },
        then: dependency,
      }));
      expanded.allOf = [...(expanded.allOf ?? []), ...dependencies];
      delete expanded.dependentSchemas;
    }

    return expanded;
  }

  private static expandProperty(
    prop: any,
    openApiSpec: any,
    visited: Set<string>,
    definitions: Record<string, any>,
  ): any {
    if (!prop || typeof prop !== "object") {
      return prop;
    }

    if (Array.isArray(prop)) {
      return prop.map((item: unknown) =>
        this.expandProperty(item, openApiSpec, visited, definitions),
      );
    }

    return this.expandSchemaInternal(prop, openApiSpec, undefined, visited, definitions, false);
  }

  private static convertRefToDefinition(
    ref: string,
    openApiSpec: any,
    visited: Set<string>,
    definitions: Record<string, any>,
  ): { $ref: string } {
    const schemaName = this.extractSchemaNameFromRef(ref);
    if (!schemaName) {
      return { $ref: ref };
    }

    const pointer = `#/definitions/${encodeURIComponent(
      schemaName.replace(/~/g, "~0").replace(/\//g, "~1"),
    )}`;
    if (!Object.prototype.hasOwnProperty.call(definitions, schemaName)) {
      if (visited.has(ref)) {
        return { $ref: pointer };
      }

      const newVisited = new Set(visited);
      newVisited.add(ref);

      const isDefinitionRef = ref.startsWith("#/definitions/");
      const resolvedSchema = this.findRef(ref, openApiSpec) ?? (isDefinitionRef
        ? this.findRef(ref.replace("#/definitions/", "#/components/schemas/"), openApiSpec)
        : undefined);

      if (resolvedSchema === undefined || resolvedSchema === null) {
        return { $ref: pointer };
      }

      definitions[schemaName] = typeof resolvedSchema === "boolean" ? resolvedSchema : this.expandSchemaInternal(
        resolvedSchema,
        openApiSpec,
        schemaName,
        newVisited,
        definitions,
        false,
      );
    }

    return { $ref: pointer };
  }

  /**
   * Extracts schema name from reference
   */
  private static extractSchemaNameFromRef(ref: string): string | undefined {
    if (!ref.startsWith("#/")) {
      return undefined;
    }

    const path = decodeURIComponent(ref.substring(2))
      .split("/")
      .map((segment) => segment.replace(/~1/g, "/").replace(/~0/g, "~"));
    let start = 0;
    if (path[0] === "components" && path[1] === "schemas") {
      start = 2;
    } else if (path[0] === "definitions") {
      start = 1;
    }
    return path.length > start ? path.slice(start).join("/") : undefined;
  }

  private static resolveReferencedObject(value: any, openApiSpec: any): any {
    const visited = new Set<string>();
    while (typeof value?.$ref === "string" && value.$ref.startsWith("#/")) {
      const { $ref, ...fields } = value;
      if (visited.has($ref)) {
        throw new Error(`Circular OpenAPI reference "${$ref}"`);
      }
      visited.add($ref);
      const target = this.findRef($ref, openApiSpec);
      if (!target || typeof target !== "object") {
        throw new Error(`Cannot resolve OpenAPI reference "${$ref}"`);
      }
      value = { ...target, ...fields };
    }
    return value;
  }

  /**
   * Resolves schema reference
   */
  private static resolveRef(ref: string, openApiSpec: any): any {
    return this.findRef(ref, openApiSpec) ?? {};
  }

  private static findRef(ref: string, openApiSpec: any): any {
    if (!ref.startsWith("#/")) {
      return undefined;
    }

    const path = decodeURIComponent(ref.substring(2)).split("/");
    let current = openApiSpec;

    for (const segment of path) {
      const key = segment.replace(/~1/g, "/").replace(/~0/g, "~");
      if (
        current &&
        typeof current === "object" &&
        Object.prototype.hasOwnProperty.call(current, key)
      ) {
        current = current[key];
      } else {
        return undefined;
      }
    }

    return current;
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
    const pathParts = path
      .split("/")
      .filter((part) => part && !part.startsWith("{"));
    const operationName =
      pathParts.length > 0 ? pathParts[pathParts.length - 1] : "operation";
    return `${method.toLowerCase()}${operationName.charAt(0).toUpperCase()}${operationName.slice(1)}`;
  }

  /**
   * Converts Swagger 2.0 to OpenAPI 3.0
   */
  private static convertSwagger2ToOpenApi3(swagger2Spec: any, selected?: OpenApiOperationLocation): any {
    const openApi3Spec: any = {
      openapi: "3.0.0",
      info: swagger2Spec.info || {},
      servers: this.createServersFromSwagger2(swagger2Spec),
      paths: {},
      components: {
        schemas: {},
        parameters: {},
        securitySchemes: this.convertSecurityDefinitions(
          swagger2Spec.securityDefinitions,
        ),
      },
    };

    if (swagger2Spec.parameters) {
      for (const [name, param] of Object.entries(swagger2Spec.parameters)) {
        const cloned = JSON.parse(JSON.stringify(param));
        this.convertRefsInSchema(cloned);
        openApi3Spec.components.parameters[name] = cloned;
      }
    }

    // Convert paths and operations
    if (swagger2Spec.paths) {
      for (const [path, pathItem] of Object.entries(swagger2Spec.paths)) {
        if (selected && selected.path !== path) {
          continue;
        }
        const pathItemObj = this.resolveReferencedObject(pathItem, swagger2Spec);
        const openApiPathItem: any = {};

        const pathParameters = (pathItemObj.parameters ?? []).map((parameter: any) =>
          this.resolveReferencedObject(parameter, swagger2Spec),
        );
        if (pathParameters.length) {
          const pathParams = pathParameters
            .filter((param: any) => param.in !== "body" && param.in !== "formData")
            .map((param: any) => this.convertSwagger2Parameter(param));
          if (pathParams.length > 0) {
            openApiPathItem.parameters = pathParams;
          }
        }

        for (const [method, operation] of Object.entries(pathItemObj)) {
          const verb = method.toLowerCase();
          if (OPENAPI_HTTP_METHODS.has(verb) && (!selected || selected.method === verb)) {
            openApiPathItem[method] = this.convertSwagger2Operation(
              operation as any,
              swagger2Spec,
              pathParameters,
            );
          }
        }

        openApi3Spec.paths[path] = openApiPathItem;
      }
    }

    // Convert definitions to components/schemas
    if (swagger2Spec.definitions) {
      for (const [name, definition] of Object.entries(
        swagger2Spec.definitions,
      )) {
        const def = JSON.parse(JSON.stringify(definition)); // Deep copy
        this.convertRefsInSchema(def);
        (openApi3Spec.components.schemas as any)[name] = def;
      }
    }

    return openApi3Spec;
  }

  /**
   * Creates servers array from Swagger 2.0 host/schemes/basePath
   */
  private static createServersFromSwagger2(swagger2Spec: any): any[] {
    if (!swagger2Spec.host) {
      return [];
    }

    const scheme = swagger2Spec.schemes?.[0] || "https";
    const basePath = swagger2Spec.basePath || "";
    const url = `${scheme}://${swagger2Spec.host}${basePath}`;

    return [{ url }];
  }

  /**
   * Converts Swagger 2.0 operation to OpenAPI 3.0
   */
  private static convertSwagger2Operation(
    operation: any,
    swagger2Spec: any,
    pathParameters: any[],
  ): any {
    const openApiOperation: any = {
      ...operation,
      responses: {},
    };

    // Convert responses
    if (operation.responses) {
      for (const [statusCode, response] of Object.entries(
        operation.responses,
      )) {
        const resolved = this.resolveReferencedObject(response, swagger2Spec);
        const openApiResponse: any = {
          description: resolved.description || "",
        };

        if (resolved.schema) {
          const schema = structuredClone(resolved.schema);
          this.convertRefsInSchema(schema);
          openApiResponse.content = {
            "application/json": {
              schema: schema,
            },
          };
        }

        openApiOperation.responses[statusCode] = openApiResponse;
      }
    }

    // Convert parameters to requestBody
    const parameters = (operation.parameters ?? []).map((parameter: any) =>
      this.resolveReferencedObject(parameter, swagger2Spec),
    );
    const inheritedBody = pathParameters.filter((parameter: any) =>
      (parameter.in === "body" || parameter.in === "formData") &&
      !parameters.some((own: any) => own.in === parameter.in && own.name === parameter.name),
    );
    if (parameters.length || inheritedBody.length) {
      this.convertParametersToRequestBody(
        { ...operation, parameters: [...parameters, ...inheritedBody] },
        openApiOperation,
      );
    }

    return openApiOperation;
  }

  /**
   * Converts Swagger 2.0 parameters to OpenAPI 3.0 requestBody
   */
  private static convertParametersToRequestBody(
    operation: any,
    openApiOperation: any,
  ): void {
    const bodyParams = operation.parameters.filter((p: any) => p.in === "body");
    const formParams = operation.parameters.filter(
      (p: any) => p.in === "formData",
    );
    const nonBodyParams = operation.parameters
      .filter((p: any) => p.in !== "body" && p.in !== "formData")
      .map((param: any) => this.convertSwagger2Parameter(param));

    if (bodyParams.length > 0) {
      this.convertBodyParameters(bodyParams, openApiOperation);
    } else if (formParams.length > 0) {
      this.convertFormParameters(formParams, openApiOperation);
    }

    // Keep only non-body parameters
    openApiOperation.parameters = nonBodyParams;
  }

  private static convertSwagger2Parameter(parameter: any): any {
    const converted = JSON.parse(JSON.stringify(parameter));
    this.convertRefsInSchema(converted);
    if (converted.type === "array") {
      converted.schema = this.createSchemaFromType(converted);
      const format = converted.collectionFormat ?? "csv";
      if (converted.in === "query") {
        converted.style = format === "ssv" ? "spaceDelimited" : format === "pipes" ? "pipeDelimited" : "form";
      } else {
        converted.style = "simple";
      }
      converted.explode = format === "multi";
    }
    return converted;
  }

  /**
   * Converts body parameters to requestBody
   */
  private static convertBodyParameters(
    bodyParams: any[],
    openApiOperation: any,
  ): void {
    const bodySchema = bodyParams[0].schema;
    // Convert #/definitions to #/components/schemas for OpenAPI 3.0
    if (
      bodySchema &&
      bodySchema.$ref &&
      bodySchema.$ref.startsWith("#/definitions/")
    ) {
      bodySchema.$ref = bodySchema.$ref.replace(
        "#/definitions/",
        "#/components/schemas/",
      );
    }

    openApiOperation.requestBody = {
      content: {
        "application/json": {
          schema: bodySchema,
        },
        "application/xml": {
          schema: bodySchema,
        },
      },
      required: bodyParams[0].required || false,
      description: bodyParams[0].description || "Request body",
    };

    // Add x-codegen-request-body-name
    openApiOperation["x-codegen-request-body-name"] = "body";
  }

  /**
   * Converts form parameters to requestBody
   */
  private static convertFormParameters(
    formParams: any[],
    openApiOperation: any,
  ): void {
    const formSchema = {
      type: "object",
      properties: {},
      required: [],
    };

    formParams.forEach((param: any) => {
      const propSchema: any = {
        type: param.type === "file" ? "string" : param.type,
        description: param.description,
      };

      // Add format for file types
      if (param.type === "file") {
        propSchema.format = "binary";
      } else if (param.format) {
        propSchema.format = param.format;
      }

      // Handle array types
      if (param.type === "array") {
        propSchema.type = "array";
        propSchema.items = {
          type: param.items?.type || "string",
        };
        if (param.collectionFormat) {
          propSchema.collectionFormat = param.collectionFormat;
        }
      }

      // Handle enum values
      if (param.enum && param.enum.length > 0) {
        propSchema.enum = param.enum;
      }

      // Handle minimum/maximum values
      if (param.minimum !== undefined) {
        propSchema.minimum = param.minimum;
      }
      if (param.maximum !== undefined) {
        propSchema.maximum = param.maximum;
      }

      (formSchema.properties as any)[param.name] = propSchema;

      if (param.required) {
        (formSchema.required as any[]).push(param.name);
      }
    });

    // Determine content type based on file parameters presence
    const hasFileParams = formParams.some(
      (param: any) => param.type === "file",
    );
    const contentType = hasFileParams
      ? "multipart/form-data"
      : "application/x-www-form-urlencoded";

    // Remove empty required array
    if (formSchema.required.length === 0) {
      delete (formSchema as any).required;
    }

    openApiOperation.requestBody = {
      content: {
        [contentType]: {
          schema: formSchema,
        },
      },
      required: formParams.some((param: any) => param.required),
      description: "Form data",
    };
  }

  /**
   * Converts $ref links in schema
   */
  private static convertRefsInSchema(schema: any): void {
    if (!schema || typeof schema !== "object") {
      return;
    }

    // Convert #/definitions to #/components/schemas for OpenAPI 3.0
    if (schema.$ref && schema.$ref.startsWith("#/definitions/")) {
      schema.$ref = schema.$ref.replace(
        "#/definitions/",
        "#/components/schemas/",
      );
    }

    // Convert #/parameters to #/components/parameters for OpenAPI 3.0
    if (schema.$ref && schema.$ref.startsWith("#/parameters/")) {
      schema.$ref = schema.$ref.replace(
        "#/parameters/",
        "#/components/parameters/",
      );
    }

    // Convert #/responses to #/components/responses for OpenAPI 3.0
    if (schema.$ref && schema.$ref.startsWith("#/responses/")) {
      schema.$ref = schema.$ref.replace(
        "#/responses/",
        "#/components/responses/",
      );
    }

    // Recursively process nested objects
    for (const key in schema) {
      if (schema[key] && typeof schema[key] === "object") {
        this.convertRefsInSchema(schema[key]);
      }
    }
  }

  /**
   * Converts security definitions
   */
  private static convertSecurityDefinitions(securityDefinitions: any): any {
    if (!securityDefinitions) {
      return {};
    }

    const securitySchemes: any = {};
    for (const [name, scheme] of Object.entries(securityDefinitions)) {
      const schemeObj = scheme as any;
      securitySchemes[name] = {
        type: schemeObj.type,
        scheme: schemeObj.scheme,
        bearerFormat: schemeObj.bearerFormat,
        name: schemeObj.name,
        in: schemeObj.in,
      };
    }
    return securitySchemes;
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
