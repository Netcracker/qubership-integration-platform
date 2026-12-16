import { SUBSCHEMA_KEYWORDS, SUBSCHEMA_MAP_KEYWORDS } from "../api-services/parsers/openApiSubschemaKeywords";

export function projectParameterSchema(parameter: any, openApiSpec: any): any {
  const schema = parameter.schema;
  return hasDocumentSchemaRef(schema, openApiSpec)
    ? { ...parameter, schema: expandSchema(schema, openApiSpec) }
    : parameter;
}

function hasDocumentSchemaRef(schema: any, openApiSpec: any): boolean {
  if (!schema || typeof schema !== "object") {
    return false;
  }
  if (Array.isArray(schema)) {
    return schema.some((child) => hasDocumentSchemaRef(child, openApiSpec));
  }
  return (
    (typeof schema.$ref === "string" && findRef(schema.$ref, openApiSpec) !== undefined) ||
    SUBSCHEMA_KEYWORDS.some((key) => hasDocumentSchemaRef(schema[key], openApiSpec)) ||
    SUBSCHEMA_MAP_KEYWORDS.some((key) =>
      Object.values(schema[key] ?? {}).some((child) => hasDocumentSchemaRef(child, openApiSpec)),
    )
  );
}

/**
 * Creates schema from type and format
 */
export function createSchemaFromType(param: any): any {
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

export function resolveSchemaRoot(schema: any, openApiSpec: any) {
  const visited = new Set<string>();
  let schemaName: string | undefined;
  while (schema?.$ref) {
    const ref = schema.$ref;
    if (visited.has(ref)) {
      throw new Error(`Circular OpenAPI reference "${ref}"`);
    }
    visited.add(ref);
    schemaName = extractSchemaNameFromRef(ref);
    schema = resolveRef(ref, openApiSpec);
  }
  return { schema, schemaName };
}

/**
 * Expands schema, resolving references and creating full JSON Schema
 * while collecting referenced definitions for backward compatibility.
 */
export function expandSchema(schema: any, openApiSpec: any): any {
  const definitions = Object.create(null);
  let schemaName: string | undefined;
  if (schema?.$ref) {
    ({ schema, schemaName } = resolveSchemaRoot(schema, openApiSpec));
  }
  if (schema === false) {
    schema = { not: {} };
  } else if (!schema) {
    return {};
  }

  if (schema.type === "array" && schema.items?.$ref && Object.keys(schema.items).length === 1) {
    const itemRef = schema.items.$ref;
    schema = { ...schema, items: resolveRef(itemRef, openApiSpec) };
    schemaName = extractSchemaNameFromRef(itemRef) ?? "Schema";
  }

  const expandedSchema = expandSchemaInternal(schema, openApiSpec, schemaName, new Set(), definitions, true);

  expandedSchema.definitions = Object.keys(definitions).length > 0 ? definitions : {};

  return expandedSchema;
}

function expandSchemaInternal(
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
    return convertRefToDefinition(schema.$ref, openApiSpec, visited, definitions);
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
    expanded.required = expanded.required.map((item: any) => (typeof item === "string" ? `${item}` : item));
  }

  for (const key of SUBSCHEMA_MAP_KEYWORDS) {
    if (schema[key]) {
      expanded[key] = Object.fromEntries(
        Object.entries(schema[key]).map(([name, property]) => [
          name,
          expandProperty(property, openApiSpec, visited, definitions),
        ]),
      );
    }
  }

  for (const keyword of SUBSCHEMA_KEYWORDS) {
    if (schema[keyword] !== undefined) {
      expanded[keyword] = expandProperty(schema[keyword], openApiSpec, visited, definitions);
    }
  }

  if (Array.isArray(expanded.prefixItems)) {
    // Draft 7 uses items for tuple positions and additionalItems for the rest.
    expanded.additionalItems = expanded.items ?? true;
    expanded.items = expanded.prefixItems;
    delete expanded.prefixItems;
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

function expandProperty(
  prop: any,
  openApiSpec: any,
  visited: Set<string>,
  definitions: Record<string, any>,
): any {
  if (!prop || typeof prop !== "object") {
    return prop;
  }

  if (Array.isArray(prop)) {
    return prop.map((item: unknown) => expandProperty(item, openApiSpec, visited, definitions));
  }

  return expandSchemaInternal(prop, openApiSpec, undefined, visited, definitions, false);
}

function convertRefToDefinition(
  ref: string,
  openApiSpec: any,
  visited: Set<string>,
  definitions: Record<string, any>,
): { $ref: string } {
  const schemaName = extractSchemaNameFromRef(ref);
  if (!schemaName) {
    return { $ref: ref };
  }

  const pointer = `#/definitions/${encodeURIComponent(schemaName.replace(/~/g, "~0").replace(/\//g, "~1"))}`;
  if (!Object.prototype.hasOwnProperty.call(definitions, schemaName)) {
    if (visited.has(ref)) {
      return { $ref: pointer };
    }

    const newVisited = new Set(visited);
    newVisited.add(ref);

    const isDefinitionRef = ref.startsWith("#/definitions/");
    const resolvedSchema =
      findRef(ref, openApiSpec) ??
      (isDefinitionRef
        ? findRef(ref.replace("#/definitions/", "#/components/schemas/"), openApiSpec)
        : undefined);

    if (resolvedSchema === undefined || resolvedSchema === null) {
      return { $ref: pointer };
    }

    definitions[schemaName] =
      typeof resolvedSchema === "boolean"
        ? resolvedSchema
        : expandSchemaInternal(resolvedSchema, openApiSpec, schemaName, newVisited, definitions, false);
  }

  return { $ref: pointer };
}

/**
 * Extracts schema name from reference
 */
function extractSchemaNameFromRef(ref: string): string | undefined {
  if (!ref.startsWith("#/")) {
    return undefined;
  }

  const path = decodeURIComponent(ref.substring(2)).split("/");
  let start = 0;
  if (path[0] === "components" && path[1] === "schemas") {
    start = 2;
  } else if (path[0] === "definitions") {
    start = 1;
  }
  return path.length > start ? path.slice(start).join("/") : undefined;
}

export function resolveReferencedObject(value: any, openApiSpec: any): any {
  const visited = new Set<string>();
  while (typeof value?.$ref === "string" && value.$ref.startsWith("#/")) {
    const { $ref, ...fields } = value;
    if (visited.has($ref)) {
      throw new Error(`Circular OpenAPI reference "${$ref}"`);
    }
    visited.add($ref);
    const target = findRef($ref, openApiSpec);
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
function resolveRef(ref: string, openApiSpec: any): any {
  return findRef(ref, openApiSpec) ?? {};
}

function findRef(ref: string, openApiSpec: any): any {
  if (!ref.startsWith("#/")) {
    return undefined;
  }

  const path = decodeURIComponent(ref.substring(2)).split("/");
  let current = openApiSpec;

  for (const segment of path) {
    const key = segment.replace(/~1/g, "/").replace(/~0/g, "~");
    if (current && typeof current === "object" && Object.prototype.hasOwnProperty.call(current, key)) {
      current = current[key];
    } else {
      return undefined;
    }
  }

  return current;
}
