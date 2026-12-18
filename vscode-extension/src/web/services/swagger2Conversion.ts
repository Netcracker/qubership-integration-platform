import { isNamedMap, referenceChildren, type ScanContext } from "../api-services/parsers/openApiTraversal";
import { createSchemaFromType, resolveReferencedObject } from "./openApiSchemaResolver";

import { OPENAPI_HTTP_METHODS, type OpenApiOperationLocation } from "../api-services/parsers/parserTypes";

/**
 * Converts Swagger 2.0 to OpenAPI 3.0
 */
export function convertSwagger2ToOpenApi3(swagger2Spec: any, selected?: OpenApiOperationLocation): any {
  const openApi3Spec: any = {
    openapi: "3.0.0",
    info: swagger2Spec.info || {},
    servers: createServersFromSwagger2(swagger2Spec),
    paths: {},
    components: {
      schemas: {},
      parameters: {},
      securitySchemes: convertSecurityDefinitions(swagger2Spec.securityDefinitions),
    },
  };

  if (swagger2Spec.parameters) {
    for (const [name, param] of Object.entries(swagger2Spec.parameters)) {
      const cloned = JSON.parse(JSON.stringify(param));
      convertRefsInSchema(cloned, "object");
      openApi3Spec.components.parameters[name] = cloned;
    }
  }

  // Convert paths and operations
  if (swagger2Spec.paths) {
    for (const [path, pathItem] of Object.entries(swagger2Spec.paths)) {
      if (selected && selected.path !== path) {
        continue;
      }
      const pathItemObj = resolveReferencedObject(pathItem, swagger2Spec);
      const openApiPathItem: any = {};

      const pathParameters = (pathItemObj.parameters ?? []).map((parameter: any) =>
        resolveReferencedObject(parameter, swagger2Spec),
      );
      if (pathParameters.length) {
        const pathParams = pathParameters
          .filter((param: any) => param.in !== "body" && param.in !== "formData")
          .map((param: any) => convertSwagger2Parameter(param));
        if (pathParams.length > 0) {
          openApiPathItem.parameters = pathParams;
        }
      }

      for (const [method, operation] of Object.entries(pathItemObj)) {
        const verb = method.toLowerCase();
        if (OPENAPI_HTTP_METHODS.has(verb) && (!selected || selected.method === verb)) {
          openApiPathItem[method] = convertSwagger2Operation(operation as any, swagger2Spec, pathParameters);
        }
      }

      openApi3Spec.paths[path] = openApiPathItem;
    }
  }

  // Convert definitions to components/schemas
  if (swagger2Spec.definitions) {
    for (const [name, definition] of Object.entries(swagger2Spec.definitions)) {
      const def = JSON.parse(JSON.stringify(definition)); // Deep copy
      convertRefsInSchema(def);
      (openApi3Spec.components.schemas as any)[name] = def;
    }
  }

  return openApi3Spec;
}

/**
 * Creates servers array from Swagger 2.0 host/schemes/basePath
 */
function createServersFromSwagger2(swagger2Spec: any): any[] {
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
function convertSwagger2Operation(operation: any, swagger2Spec: any, pathParameters: any[]): any {
  const openApiOperation: any = {
    ...operation,
    responses: {},
  };

  // Convert responses
  if (operation.responses) {
    for (const [statusCode, response] of Object.entries(operation.responses)) {
      const resolved = resolveReferencedObject(response, swagger2Spec);
      const openApiResponse: any = {
        description: resolved.description || "",
      };

      if (resolved.schema) {
        const schema = structuredClone(resolved.schema);
        convertRefsInSchema(schema);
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
    resolveReferencedObject(parameter, swagger2Spec),
  );
  const inheritedBody = pathParameters.filter(
    (parameter: any) =>
      (parameter.in === "body" || parameter.in === "formData") &&
      !parameters.some((own: any) => own.in === parameter.in && own.name === parameter.name),
  );
  if (parameters.length || inheritedBody.length) {
    convertParametersToRequestBody(
      { ...operation, parameters: [...parameters, ...inheritedBody] },
      openApiOperation,
    );
  }

  return openApiOperation;
}

/**
 * Converts Swagger 2.0 parameters to OpenAPI 3.0 requestBody
 */
function convertParametersToRequestBody(operation: any, openApiOperation: any): void {
  const bodyParams = operation.parameters.filter((p: any) => p.in === "body");
  const formParams = operation.parameters.filter((p: any) => p.in === "formData");
  const nonBodyParams = operation.parameters
    .filter((p: any) => p.in !== "body" && p.in !== "formData")
    .map((param: any) => convertSwagger2Parameter(param));

  if (bodyParams.length > 0) {
    convertBodyParameters(bodyParams, openApiOperation);
  } else if (formParams.length > 0) {
    convertFormParameters(formParams, openApiOperation);
  }

  // Keep only non-body parameters
  openApiOperation.parameters = nonBodyParams;
}

function convertSwagger2Parameter(parameter: any): any {
  const converted = JSON.parse(JSON.stringify(parameter));
  convertRefsInSchema(converted, "object");
  if (converted.type === "array") {
    converted.schema = createSchemaFromType(converted);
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
function convertBodyParameters(bodyParams: any[], openApiOperation: any): void {
  const bodySchema = structuredClone(bodyParams[0].schema);
  convertRefsInSchema(bodySchema);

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
function convertFormParameters(formParams: any[], openApiOperation: any): void {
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
  const hasFileParams = formParams.some((param: any) => param.type === "file");
  const contentType = hasFileParams ? "multipart/form-data" : "application/x-www-form-urlencoded";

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
function convertRefsInSchema(schema: any, context: ScanContext = "schema"): void {
  if (!schema || typeof schema !== "object") {
    return;
  }
  if (!isNamedMap(context) && typeof schema.$ref === "string") {
    schema.$ref = schema.$ref
      .replace(/^#\/definitions\//, "#/components/schemas/")
      .replace(/^#\/parameters\//, "#/components/parameters/")
      .replace(/^#\/responses\//, "#/components/responses/");
  }
  for (const entry of referenceChildren(schema, context, true)) {
    if (!entry.literal) {
      convertRefsInSchema(entry.child, entry.context);
    }
  }
}

/**
 * Converts security definitions
 */
function convertSecurityDefinitions(securityDefinitions: any): any {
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
