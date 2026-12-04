import { deepClone, isObject } from "./asyncJsonUtils";

type JsonValue = Record<string, any>;

const COMPONENTS_PREFIX = "#/components";
const SCHEMAS_PREFIX = "#/components/schemas/";
const MESSAGES_PREFIX = "#/components/messages/";
const DEFINITIONS_PREFIX = "#/definitions/";
const SCHEMA_ID_DOMAIN = "http://system.catalog/schemas/";
const PAYLOAD_FIELD_NAME = "payload";
const HEADERS_FIELD_NAME = "headers";
const TYPE_FIELD_NAME = "type";
const ITEMS_FIELD_NAME = "items";
const SCHEMA_VALUES = [
  "additionalProperties",
  "additionalItems",
  "contains",
  "if",
  "then",
  "else",
  "not",
  "propertyNames",
  "unevaluatedItems",
  "unevaluatedProperties",
  ITEMS_FIELD_NAME,
];
const SCHEMA_MAPS = ["properties", "patternProperties", "dependencies", "definitions"];
const SCHEMA_ARRAYS = ["allOf", "anyOf", "oneOf", ITEMS_FIELD_NAME];
const REF_FIELD_NAME = "$ref";
const DEFINITIONS_NODE_NAME = "definitions";
const SCHEMA_ID_NODE_NAME = "$id";
const SCHEMA_HEADER_NODE_NAME = "$schema";
const JSON_SCHEMA_DRAFT_URL = "http://json-schema.org/draft-07/schema#";

// The name becomes part of the $id URI, and a message name is free text. Encodes everything outside
// the RFC 3986 unreserved set, as the backend does.
function encodeName(name: string): string {
  return encodeURIComponent(name).replace(
    /[!'()*]/g,
    (c) => `%${c.charCodeAt(0).toString(16).toUpperCase()}`,
  );
}

export interface ResolvedSchema {
  name: string;
  schema: JsonValue;
}

export class AsyncApiSchemaResolver {
  resolveRef(schemaRef: string, components: JsonValue): ResolvedSchema | null {
    if (!schemaRef.startsWith(COMPONENTS_PREFIX) || !components) {
      return null;
    }

    const clonedComponents = deepClone(components);
    const schemaNode = this.getSchemaNode(schemaRef, clonedComponents);
    // A message that aliases another message, directly or through other
    // aliases, is replaced with the message it names before its payload is
    // read. A reference already followed ends a cycle of aliases.
    const followed = new Set<string>();
    while (
      typeof schemaNode[REF_FIELD_NAME] === "string" &&
      !followed.has(schemaNode[REF_FIELD_NAME])
    ) {
      followed.add(schemaNode[REF_FIELD_NAME]);
      this.resolveInlineRef(schemaNode, clonedComponents);
    }
    this.convertPayloadToSchemaNode(schemaNode);

    return this.resolveSchemaNode(schemaRef, schemaNode, clonedComponents);
  }

  // The walk reads the components and never changes them, so they are not copied.
  resolveSchema(
    name: string,
    schema: JsonValue,
    components: JsonValue,
  ): ResolvedSchema {
    return this.resolveSchemaNode(
      encodeName(name),
      deepClone(schema),
      components,
    );
  }

  private resolveSchemaNode(
    schemaRef: string,
    schemaNode: JsonValue,
    componentsNode: JsonValue,
  ): ResolvedSchema {
    this.resolveInlineRef(schemaNode, componentsNode);
    // A message that is an alias of another message has its payload only now.
    this.convertPayloadToSchemaNode(schemaNode);

    const schemaRefs = this.getNestedRefs(schemaNode, componentsNode);
    const resolvedSchema = this.getResolvedSchema(
      schemaRef,
      schemaNode,
      schemaRefs,
    );

    return {
      name: schemaRef.replace(MESSAGES_PREFIX, "").replace(SCHEMAS_PREFIX, ""),
      schema: resolvedSchema,
    };
  }

  private resolveInlineRef(
    schemaNode: JsonValue,
    componentsNode: JsonValue,
  ): void {
    const ref = schemaNode[REF_FIELD_NAME];
    if (
      typeof ref !== "string" ||
      !ref.startsWith(`${COMPONENTS_PREFIX}/`) ||
      TYPE_FIELD_NAME in schemaNode
    ) {
      return;
    }
    const resolved = this.findComponent(ref, componentsNode);
    if (!isObject(resolved)) {
      return;
    }
    for (const key of Object.keys(schemaNode)) {
      delete schemaNode[key];
    }
    Object.assign(schemaNode, deepClone(resolved));
  }

  private getSchemaNode(
    schemaRef: string,
    componentsNode: JsonValue,
  ): JsonValue {
    const path = schemaRef.replace(COMPONENTS_PREFIX, "");
    const segments = path.split("/").filter(Boolean);

    let current: any = componentsNode;
    for (const segment of segments) {
      if (isObject(current) && segment in current) {
        current = current[segment];
      } else {
        return {};
      }
    }

    if (!isObject(current)) {
      return {};
    }

    return deepClone(current);
  }

  private convertPayloadToSchemaNode(componentNode: JsonValue): void {
    if (!isObject(componentNode)) {
      return;
    }

    const payloadNode = componentNode[PAYLOAD_FIELD_NAME];
    if (isObject(payloadNode)) {
      delete componentNode.name;
      delete componentNode.contentType;
      for (const [key, value] of Object.entries(payloadNode)) {
        componentNode[key] = value;
      }
      delete componentNode[PAYLOAD_FIELD_NAME];
    }
    if (componentNode[HEADERS_FIELD_NAME] !== undefined) {
      delete componentNode[HEADERS_FIELD_NAME];
    }
  }

  private getResolvedSchema(
    schemaRef: string,
    schemaNode: JsonValue,
    schemaRefs: Map<string, JsonValue>,
  ): JsonValue {
    const resolvedSchema = deepClone(schemaNode);

    // A schema's own definitions stay beside the components it references.
    const definitions: JsonValue = isObject(schemaNode[DEFINITIONS_NODE_NAME])
      ? { ...schemaNode[DEFINITIONS_NODE_NAME] }
      : {};
    for (const [key, value] of schemaRefs.entries()) {
      definitions[key] = value;
    }

    resolvedSchema[DEFINITIONS_NODE_NAME] = definitions;
    resolvedSchema[SCHEMA_ID_NODE_NAME] = SCHEMA_ID_DOMAIN.concat(
      schemaRef.replace(MESSAGES_PREFIX, "").replace(SCHEMAS_PREFIX, ""),
    );
    resolvedSchema[SCHEMA_HEADER_NODE_NAME] = JSON_SCHEMA_DRAFT_URL;

    return resolvedSchema;
  }

  private getNestedRefs(
    schemaNode: JsonValue,
    componentsNode: JsonValue,
  ): Map<string, JsonValue> {
    const result = new Map<string, JsonValue>();
    const pending = [schemaNode];
    while (pending.length > 0) {
      const schema = pending.pop()!;
      this.addSubschemas(schema, pending);
      const ref = schema[REF_FIELD_NAME];
      if (!this.isComponentRef(ref)) {
        continue;
      }

      const rewritten = this.rewriteRef(ref);
      schema[REF_FIELD_NAME] = rewritten;
      const definitionName = rewritten.slice(DEFINITIONS_PREFIX.length);
      if (result.has(definitionName)) {
        continue;
      }

      const definition = this.getSchemaNodeFromComponents(ref, componentsNode);
      this.convertPayloadToSchemaNode(definition);
      result.set(definitionName, definition);
      pending.push(definition);
    }
    return result;
  }

  private addSubschemas(schema: JsonValue, pending: JsonValue[]): void {
    for (const keyword of SCHEMA_MAPS) {
      const map = schema[keyword];
      if (isObject(map)) {
        Object.values(map).forEach(addSchema);
      }
    }
    for (const keyword of SCHEMA_ARRAYS) {
      const list = schema[keyword];
      if (Array.isArray(list)) {
        list.forEach(addSchema);
      }
    }
    for (const keyword of SCHEMA_VALUES) {
      addSchema(schema[keyword]);
    }

    function addSchema(value: unknown): void {
      if (isObject(value)) {
        pending.push(value);
      }
    }
  }

  private getSchemaNodeFromComponents(
    ref: string,
    componentsNode: JsonValue,
  ): JsonValue {
    const component = this.findComponent(ref, componentsNode);
    return isObject(component) ? deepClone(component) : {};
  }

  private findComponent(ref: string, componentsNode: JsonValue): unknown {
    // Resolve against the original `#/components/...` path so a messages ref and
    // a same-named schema do not collide, and nested segments still navigate.
    const sanitizedRef = ref.replace(COMPONENTS_PREFIX, "");
    const segments = sanitizedRef.split("/").filter(Boolean);
    let current: any = componentsNode;
    for (const segment of segments) {
      if (isObject(current) && segment in current) {
        current = current[segment];
      } else {
        return undefined;
      }
    }
    return current;
  }

  // A reference to an external document, a URL, or a local definition stays as written.
  private isComponentRef(ref: unknown): ref is string {
    return (
      typeof ref === "string" &&
      (ref.startsWith(SCHEMAS_PREFIX) || ref.startsWith(MESSAGES_PREFIX))
    );
  }

  private rewriteRef(currentRef: string): string {
    if (currentRef.includes(SCHEMAS_PREFIX)) {
      return currentRef.replace(SCHEMAS_PREFIX, DEFINITIONS_PREFIX);
    }
    if (currentRef.includes(MESSAGES_PREFIX)) {
      return currentRef.replace(MESSAGES_PREFIX, DEFINITIONS_PREFIX);
    }
    return currentRef;
  }
}
