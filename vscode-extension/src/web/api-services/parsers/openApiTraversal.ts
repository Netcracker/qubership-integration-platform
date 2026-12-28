import { SUBSCHEMA_KEYWORDS, SUBSCHEMA_MAP_KEYWORDS } from "./openApiSubschemaKeywords";

export type Document = Record<string, any>;
export type ScanContext =
  | "object"
  | "namedMap"
  | "schema"
  | "schemaMap"
  | "example"
  | "exampleMap"
  | "pathItem"
  | "pathMap"
  | "link"
  | "linkMap";
const VALUE_FIELDS = new Set(["example", "value", "default", "const", "enum"]);
const NAMED_OBJECTS = new Set([
  "callbacks",
  "content",
  "definitions",
  "$defs",
  "dependentSchemas",
  "encoding",
  "examples",
  "headers",
  "links",
  "parameters",
  "patternProperties",
  "properties",
  "requestBodies",
  "responses",
  "schemas",
  "securityDefinitions",
  "securitySchemes",
  "variables",
]);
const PATH_MAPS = new Set(["paths", "pathItems", "webhooks"]);
const SCHEMA_MAPS = new Set<string>(["schemas", ...SUBSCHEMA_MAP_KEYWORDS]);
const SUBSCHEMAS = new Set<string>(SUBSCHEMA_KEYWORDS);

function childContext(parent: ScanContext, key: string): ScanContext {
  if (parent === "schemaMap") {
    return "schema";
  }
  if (parent === "exampleMap" || parent === "example") {
    return "example";
  }
  if (parent === "pathMap") {
    return "pathItem";
  }
  if (parent === "linkMap") {
    return "link";
  }
  if (parent === "namedMap") {
    return "object";
  }
  if (key === "schema" || (parent === "schema" && SUBSCHEMAS.has(key))) {
    return "schema";
  }
  if (key === "schemas" || key === "definitions" || (parent === "schema" && SCHEMA_MAPS.has(key))) {
    return "schemaMap";
  }
  if (key === "examples") {
    return "exampleMap";
  }
  if (key === "links" && parent !== "schema") {
    return "linkMap";
  }
  if (PATH_MAPS.has(key)) {
    return "pathMap";
  }
  return NAMED_OBJECTS.has(key) ? "namedMap" : "object";
}

export function isNamedMap(context: ScanContext): boolean {
  return (
    context === "schemaMap" ||
    context === "namedMap" ||
    context === "exampleMap" ||
    context === "pathMap" ||
    context === "linkMap"
  );
}

export function* referenceChildren(node: object, context: ScanContext, swagger: boolean) {
  const namedMap = isNamedMap(context);
  let arrayContext: ScanContext | undefined;
  if (Array.isArray(node)) {
    arrayContext = context === "schema" ? "schema" : "object";
  }
  for (const [key, child] of Object.entries(node)) {
    yield {
      key,
      child,
      literal:
        !namedMap &&
        ((context === "link" && (key === "requestBody" || key === "parameters")) ||
          isLiteralField(key, child, swagger)),
      context: arrayContext ?? childContext(context, key),
    };
  }
}

function isLiteralField(key: string, value: unknown, swagger: boolean): boolean {
  return (
    key.startsWith("x-") || VALUE_FIELDS.has(key) || (key === "examples" && (swagger || Array.isArray(value)))
  );
}

export function alreadyVisited(
  node: object,
  context: ScanContext,
  visited: WeakMap<object, Set<ScanContext>>,
): boolean {
  const contexts = visited.get(node);
  if (!contexts) {
    visited.set(node, new Set([context]));
    return false;
  }
  if (contexts.has(context)) {
    return true;
  }
  contexts.add(context);
  return false;
}

export function readNode(document: Document, path: string[]): Document | undefined {
  return path.reduce<Document | undefined>(
    (node, key) => (node && Object.prototype.hasOwnProperty.call(node, key) ? node[key] : undefined),
    document,
  );
}

export function decodePointer(pointer: string): string[] {
  return decodeURIComponent(pointer.slice(2))
    .split("/")
    .map((key) => key.replace(/~1/g, "/").replace(/~0/g, "~"));
}
