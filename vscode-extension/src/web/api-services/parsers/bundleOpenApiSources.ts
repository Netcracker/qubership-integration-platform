import SwaggerParser = require("@apidevtools/swagger-parser");
import { parseStructuredContent } from "./structuredContentParser";
import { OPENAPI_HTTP_METHODS, type OpenApiData, type OpenApiOperationLocation } from "./parserTypes";
import { SUBSCHEMA_KEYWORDS } from "./openApiSubschemaKeywords";

type Document = Record<string, any>;
type ScanContext = "object" | "namedMap" | "schema" | "schemaMap" | "example" | "exampleMap" | "pathItem" | "pathMap" | "link" | "linkMap";
type SourceDocument = { path: string; text: string };

const VALUE_FIELDS = new Set(["example", "value", "default", "const", "enum"]);
const NAMED_OBJECTS = new Set([
  "callbacks", "content", "definitions", "$defs", "dependentSchemas", "encoding", "examples",
  "headers", "links", "parameters", "patternProperties", "properties",
  "requestBodies", "responses", "schemas", "securityDefinitions", "securitySchemes", "variables",
]);
const PATH_MAPS = new Set(["paths", "pathItems", "webhooks"]);
const SCHEMA_MAPS = new Set(["schemas", "definitions", "$defs", "dependentSchemas", "patternProperties", "properties"]);
const SUBSCHEMAS = new Set<string>(SUBSCHEMA_KEYWORDS);

const WORKSPACE_URL = "https://cip-workspace.invalid/";
const sourceUrl = (path: string) =>
  new URL(path.split("/").map(encodeURIComponent).join("/"), WORKSPACE_URL).href;
const displayPath = (url: string) => url.startsWith(WORKSPACE_URL)
  ? decodeURIComponent(new URL(url).pathname.slice(1))
  : url;

export function openApiRootPaths(
  documents: SourceDocument[],
  candidatePaths: string[],
): Set<string> {
  const files = new Map(documents.map(({ path, text }) => [sourceUrl(path), text]));
  const candidates = new Map(candidatePaths.map((path) => {
    const url = sourceUrl(path);
    const root = parseStructuredContent(files.get(url)!);
    const { pathSources } = readReferencedSources(root, url, files, Boolean(root.swagger), {
      discoverRoot: true,
      supportsReferenceSiblings: /^3\.[12]\./.test(String(root.openapi ?? "")),
    });
    return [path, { version: root.info?.version, pathSources }] as const;
  }));
  return new Set(candidatePaths.filter((path) => {
    const candidate = candidates.get(path)!;
    return !candidatePaths.some((other) => {
      const parent = candidates.get(other)!;
      return other !== path && candidate.version === parent.version &&
        parent.pathSources.has(sourceUrl(path)) && !candidate.pathSources.has(sourceUrl(other));
    });
  }));
}

export async function bundleOpenApiSources(
  spec: OpenApiData,
  rootPath: string,
  documents: SourceDocument[],
  operation?: OpenApiOperationLocation,
): Promise<OpenApiData> {
  const supportsReferenceSiblings = String(spec.openapi ?? "").startsWith("3.1");
  const files = new Map(documents.map(({ path, text }) => [sourceUrl(path), text]));
  const rootUrl = sourceUrl(rootPath);
  const swagger = Boolean(spec.swagger);
  const { sources, targets, hasExternal, reachable, unresolvedExamples, schemaResourceRefs, scopedExternalRefs } = readReferencedSources(
    spec, rootUrl, files, swagger, { supportsReferenceSiblings, operation },
  );
  if (!hasExternal) {
    return spec;
  }
  const literalValues = new WeakMap<object, object>();
  const hiddenRefs = new WeakMap<object, string>();
  const ignored = { reachable, unresolvedExamples, schemaResourceRefs, hiddenRefs };
  for (const [url, source] of sources) {
    if (unresolvedExamples.has(source)) {
      sources.set(url, {});
      continue;
    }
    if (source.openapi && source.webhooks) {
      source.webhooks = Object.fromEntries(
        Object.entries(source.webhooks).filter(([, entry]) => entry && typeof entry === "object" && targets.has(entry)),
      );
    }
    hideLiteralValues(source, "object", swagger, literalValues, targets, ignored);
  }
  const schemaRefs = schemaReferences(spec, swagger, isExternalRef, scopedExternalRefs);
  const restorePathReferences = separatePathReferences(spec);
  const bundled = await new SwaggerParser().bundle(rootUrl, spec as any, {
    resolve: {
      file: false,
      http: false,
      workspace: {
        order: 1,
        canRead: () => true,
        read: (file: { url: string }) => {
          if (!sources.has(file.url)) {
            throw new Error(
              `Referenced file "${displayPath(file.url)}" is missing from the API sources`,
            );
          }
          return sources.get(file.url);
        },
      },
    },
  });
  promoteComponentSchemas(bundled as Document, schemaRefs, swagger, targets);
  restoreLiteralValues(bundled, literalValues, hiddenRefs);
  restorePathReferences(bundled);
  return bundled as OpenApiData;
}

function separatePathReferences(document: Document): (bundle: Document) => void {
  let referenceKey = "x-cip-external-path-items";
  while (Object.prototype.hasOwnProperty.call(document, referenceKey)) {
    referenceKey += "-";
  }

  const references: Document = {};
  for (const [path, item] of Object.entries<Document>(document.paths ?? {})) {
    if (item && isExternalRef(item.$ref) && Object.keys(item).length > 1) {
      // The bundler skips references inside the sibling fields of an external Path Item.
      references[path] = { $ref: item.$ref };
      delete item.$ref;
    }
  }
  const paths = Object.keys(references);
  if (paths.length) {
    document[referenceKey] = references;
  }
  return (bundle) => {
    for (const path of paths) {
      bundle.paths[path].$ref = localPointer([referenceKey, path]);
    }
  };
}

function schemaBase(node: Document, resource: string | undefined, url: string): string | undefined {
  return typeof node.$id === "string" ? new URL(node.$id, resource ?? url).href.split("#", 1)[0] : resource;
}

function indexSchemaResources(
  node: unknown,
  context: ScanContext,
  url: string,
  swagger: boolean,
  ids: Set<string>,
  visited: WeakMap<object, Set<ScanContext>>,
  resource?: string,
): void {
  if (!node || typeof node !== "object" || alreadyVisited(node, context, visited)) {
    return;
  }
  if (context === "schema" && typeof (node as Document).$id === "string") {
    resource = schemaBase(node as Document, resource, url)!;
    ids.add(resource);
  }
  for (const { child, literal, context: next } of referenceChildren(node, context, swagger)) {
    if (!literal) {
      indexSchemaResources(child, next, url, swagger, ids, visited,
        next === "schema" || next === "schemaMap" ? resource : undefined);
    }
  }
}

function findSchemaAnchor(
  document: Document | undefined,
  anchor: string,
  url: string,
  swagger: boolean,
): string[] | undefined {
  const rootContext = document?.openapi || document?.swagger ? "object" : "schema";
  const rootResource = rootContext === "schema" && document ? schemaBase(document, undefined, url) : undefined;
  function find(node: unknown, context: ScanContext, path: string[]): string[] | undefined {
    if (!node || typeof node !== "object") {
      return undefined;
    }
    if (context === "schema" && !Array.isArray(node)) {
      const schema = node as Document;
      if (path.length && schemaBase(schema, rootResource, url) !== rootResource) {
        return undefined;
      }
      if (schema.$anchor === anchor) {
        return path;
      }
    }
    for (const { key, child, literal, context: next } of referenceChildren(node, context, swagger)) {
      if (!literal) {
        const match = find(child, next, [...path, key]);
        if (match) {
          return match;
        }
      }
    }
  }
  return find(document, rootContext, []);
}

function readReferencedSources(
  root: Document,
  rootUrl: string,
  files: Map<string, string>,
  swagger: boolean,
  { discoverRoot = false, supportsReferenceSiblings = false, operation }: {
    discoverRoot?: boolean;
    supportsReferenceSiblings?: boolean;
    operation?: OpenApiOperationLocation;
  },
) {
  const sources = new Map<string, Document>([[rootUrl, root]]);
  const pathSources = new Set<string>();
  const targets = new WeakSet<object>();
  const reachable = new WeakSet<object>();
  const unresolvedExamples = new WeakSet<object>();
  const schemaResourceRefs = new WeakSet<object>();
  const scopedExternalRefs = new WeakSet<object>();
  const visited = new WeakMap<object, Set<ScanContext>>();
  const indexed = new WeakMap<object, Set<ScanContext>>();
  const resourceIds = new Map<string, Set<string>>();
  const pending: Array<{ node: unknown; url: string; context: ScanContext; resource?: string }> = [
    { node: discoverRoot ? root : operation ? root.paths?.[operation.path] : root.paths,
      url: rootUrl, context: discoverRoot ? "object" : operation ? "pathItem" : "pathMap" },
  ];
  let hasExternal = false;
  for (const { node, url, context, resource } of pending) {
    const ids = resourceIds.get(url) ?? new Set<string>();
    if (supportsReferenceSiblings) {
      if (!resourceIds.has(url)) {
        resourceIds.set(url, ids);
        indexSchemaResources(sources.get(url), "object", url, swagger, ids, indexed);
      }
      indexSchemaResources(node, context, url, swagger, ids, indexed, resource);
    }
    function scan(value: unknown, context: ScanContext, resource?: string): void {
      if (!value || typeof value !== "object" || alreadyVisited(value, context, visited)) {
        return;
      }
      if (supportsReferenceSiblings && context === "schema" && !Array.isArray(value)) {
        const object = value as Document;
        resource = schemaBase(object, resource, url);
        const reference = typeof object.$ref === "string" ? object.$ref : undefined;
        const referenceId = reference === undefined ? undefined : new URL(reference, resource ?? url).href.split("#", 1)[0];
        if (reference !== undefined && resource && referenceId === resource) {
          if (!discoverRoot) {
            object.$ref = "#" + (reference.split("#", 2)[1] ?? "");
          }
          schemaResourceRefs.add(value);
        } else if (referenceId && ids.has(referenceId)) {
          schemaResourceRefs.add(value);
        }
        if (!discoverRoot && reference !== undefined && Object.keys(object).length > 1) {
          // Append the reference so JSON Pointers into allOf keep their targets.
          object.allOf = [...(object.allOf ?? []), { $ref: object.$ref }];
          delete object.$ref;
        }
      }
      for (const { key, child, literal, context: next } of referenceChildren(value, context, swagger)) {
        if (context === "pathItem" && operation && OPENAPI_HTTP_METHODS.has(key) && key !== operation.method) {
          continue;
        }
        if (!isNamedMap(context) && key === "$ref" && typeof child === "string") {
          if (schemaResourceRefs.has(value)) {
            continue;
          }
          const [path, fragment] = child.split("#", 2);
          const base = context === "schema" ? resource ?? url : url;
          const sourceUrl = path ? new URL(path, base).href : url;
          if (path && base !== url && sourceUrl.startsWith(WORKSPACE_URL) && !discoverRoot) {
            (value as Document).$ref = sourceUrl + (fragment === undefined ? "" : "#" + fragment);
            scopedExternalRefs.add(value);
          }
          if (!sources.has(sourceUrl)) {
            const sourceText = files.get(sourceUrl);
            if (sourceText === undefined) {
              if (!discoverRoot) {
                if (context !== "example") {
                  throw new Error(`Referenced file "${displayPath(sourceUrl)}" is missing from the API sources. Restore it or correct the reference in "${displayPath(url)}".`);
                }
                unresolvedExamples.add(value);
              }
              continue;
            }
            let source: Document;
            try {
              source = parseStructuredContent(sourceText);
            } catch {
              if (discoverRoot || context === "example") {
                if (!discoverRoot) {
                  unresolvedExamples.add(value);
                }
                continue;
              }
              throw new Error(`OpenAPI source "${displayPath(sourceUrl)}", referenced by "${displayPath(url)}", is invalid JSON or YAML. Fix its syntax or correct the reference.`);
            }
            if (source === null || source === undefined) {
              if (!discoverRoot && context !== "example") {
                throw new Error(`Referenced file "${displayPath(sourceUrl)}" is empty. Restore its contents or correct the reference in "${displayPath(url)}".`);
              }
              if (!discoverRoot) {
                unresolvedExamples.add(value);
              }
              continue;
            }
            sources.set(sourceUrl, source);
            if (discoverRoot) {
              pending.push({ node: source, url: sourceUrl, context: "object" });
            }
          }
          let target = sources.get(sourceUrl);
          let targetResource: string | undefined;
          const namedAnchor = supportsReferenceSiblings && context === "schema" &&
            fragment && !fragment.startsWith("/");
          const pointer = namedAnchor
            ? findSchemaAnchor(target, decodeURIComponent(fragment), sourceUrl, swagger)
            : fragment?.startsWith("/") ? decodePointer("#" + fragment) : undefined;
          if (namedAnchor && !pointer) {
            target = undefined;
          }
          if (namedAnchor && pointer && !discoverRoot) {
            const externalPath = path && base !== url ? sourceUrl : path;
            (value as Document).$ref = externalPath + (pointer.length ? localPointer(pointer) : "");
          }
          if (pointer) {
            for (const segment of pointer) {
              if (supportsReferenceSiblings && context === "schema" && target) {
                targetResource = schemaBase(target, targetResource, sourceUrl);
              }
              target = target && Object.prototype.hasOwnProperty.call(target, segment) ? target[segment] : undefined;
              if (target && typeof target === "object") {
                targets.add(target);
              }
            }
          }
          if (target === undefined || target === null) {
            if (discoverRoot) {
              continue;
            }
            if (context !== "example") {
              throw new Error(`Cannot resolve OpenAPI reference "${child}" in "${displayPath(url)}". Define the target or correct the reference in that file.`);
            }
            unresolvedExamples.add(value);
            continue;
          }
          reachable.add(value);
          hasExternal ||= Boolean(path) || Boolean(namedAnchor);
          if (path && context === "pathItem") {
            pathSources.add(sourceUrl);
          }
          if (pointer || path) {
            pending.push({ node: target, url: sourceUrl, context, resource: targetResource });
          }
        } else if (!literal) {
          scan(child, next, next === "schema" || next === "schemaMap" ? resource : undefined);
        }
      }
    }
    scan(node, context, resource);
  }
  return { sources, pathSources, targets, hasExternal, reachable, unresolvedExamples, schemaResourceRefs, scopedExternalRefs };
}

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
  if (key === "schema" || parent === "schema" && SUBSCHEMAS.has(key)) {
    return "schema";
  }
  if (key === "schemas" || key === "definitions" || parent === "schema" && SCHEMA_MAPS.has(key)) {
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

function isNamedMap(context: ScanContext): boolean {
  return context === "schemaMap" || context === "namedMap" || context === "exampleMap" || context === "pathMap" ||
    context === "linkMap";
}

function* referenceChildren(node: object, context: ScanContext, swagger: boolean) {
  const namedMap = isNamedMap(context);
  const arrayContext: ScanContext | undefined = Array.isArray(node)
    ? context === "schema" ? "schema" : "object"
    : undefined;
  for (const [key, child] of Object.entries(node)) {
    yield {
      key,
      child,
      literal: !namedMap && (context === "link" && key === "requestBody" || isLiteralField(key, child, swagger)),
      context: arrayContext ?? childContext(context, key),
    };
  }
}

function isLiteralField(key: string, value: unknown, swagger: boolean): boolean {
  return key.startsWith("x-") || VALUE_FIELDS.has(key) ||
    key === "examples" && (swagger || Array.isArray(value));
}

function hideLiteralValues(
  node: unknown,
  context: ScanContext,
  swagger: boolean,
  values: WeakMap<object, object>,
  targets: WeakSet<object>,
  ignored: {
    reachable: WeakSet<object>;
    unresolvedExamples: WeakSet<object>;
    schemaResourceRefs: WeakSet<object>;
    hiddenRefs: WeakMap<object, string>;
  },
  visited = new WeakMap<object, Set<ScanContext>>(),
): void {
  if (!node || typeof node !== "object" || alreadyVisited(node, context, visited)) {
    return;
  }
  const ref = (node as Document).$ref;
  if (!isNamedMap(context) && typeof ref === "string" &&
      (ignored.schemaResourceRefs.has(node) || targets.has(node) && !ignored.reachable.has(node))) {
    // Keep the pointer target addressable while hiding references the bundler must not follow.
    ignored.hiddenRefs.set(node, ref);
    delete (node as Document).$ref;
  }
  for (const { key, child, literal, context: next } of referenceChildren(node, context, swagger)) {
    const inactiveRef = child && typeof child === "object" && !isNamedMap(next)
      && typeof child.$ref === "string" && !ignored.reachable.has(child);
    if (child && typeof child === "object" &&
        (ignored.unresolvedExamples.has(child) || inactiveRef && !targets.has(child) || literal && !targets.has(child))) {
      // The bundler resolves references even outside the requested operations.
      const placeholder = {};
      values.set(placeholder, child);
      (node as Document)[key] = placeholder;
    } else {
      hideLiteralValues(child, next, swagger, values, targets, ignored, visited);
    }
  }
}

function alreadyVisited(node: object, context: ScanContext, visited: WeakMap<object, Set<ScanContext>>): boolean {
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

function restoreLiteralValues(
  node: unknown,
  values: WeakMap<object, object>,
  hiddenRefs: WeakMap<object, string>,
  visited = new WeakSet<object>(),
): void {
  if (!node || typeof node !== "object" || visited.has(node)) {
    return;
  }
  visited.add(node);
  const ref = hiddenRefs.get(node);
  if (ref !== undefined) {
    (node as Document).$ref = ref;
  }
  for (const [key, child] of Object.entries(node)) {
    const literal = child && typeof child === "object" ? values.get(child) : undefined;
    if (literal) {
      (node as Document)[key] = literal;
    } else {
      restoreLiteralValues(child, values, hiddenRefs, visited);
    }
  }
}

function isExternalRef(value: unknown): value is string {
  return (
    typeof value === "string" && value.length > 0 && !value.startsWith("#")
  );
}

function schemaReferences(
  root: Document,
  swagger: boolean,
  matches: (value: unknown) => value is string,
  ignoredRefs?: WeakSet<object>,
): Array<{ path: string[]; ref: string }> {
  const references: Array<{ path: string[]; ref: string }> = [];
  const ancestors = new WeakSet<object>();
  function scan(node: unknown, context: ScanContext, path: string[]): void {
    if (!node || typeof node !== "object" || ancestors.has(node)) {
      return;
    }
    const ref = "$ref" in node ? node.$ref : undefined;
    if (context === "schema" && matches(ref) && !ignoredRefs?.has(node)) {
      references.push({ path, ref });
      return;
    }
    ancestors.add(node);
    for (const { key, child, literal, context: next } of referenceChildren(node, context, swagger)) {
      if (!literal) {
        scan(child, next, [...path, key]);
      }
    }
    ancestors.delete(node);
  }
  scan(root, "object", []);
  return references;
}

function readNode(document: Document, path: string[]): Document | undefined {
  return path.reduce<Document | undefined>(
    (node, key) =>
      node && Object.prototype.hasOwnProperty.call(node, key)
        ? node[key]
        : undefined,
    document,
  );
}

function promoteComponentSchemas(
  bundle: Document,
  references: Array<{ path: string[]; ref: string }>,
  swagger: boolean,
  targets: WeakSet<object>,
): void {
  const components = bundle.openapi ? (bundle.components ??= {}) : bundle;
  const bucket = bundle.openapi ? "schemas" : "definitions";
  const prefix = bundle.openapi ? "#/components/schemas/" : "#/definitions/";
  const schemas = components[bucket] ?? {};
  const movedPointers = new Map<string, string>();
  const replacements: Array<{ path: string[]; pointer: string }> = [];

  function addComponent(
    target: { node: Document; path: string[] },
    baseName: string,
  ): string | undefined {
    const originalPointer = localPointer(target.path);
    const existing = movedPointers.get(originalPointer);
    if (existing) {
      return existing;
    }
    if (!baseName || baseName.includes("__proto__") || baseName.includes("/")) {
      return undefined;
    }
    let name = baseName;
    for (let i = 2; Object.prototype.hasOwnProperty.call(schemas, name); i++) {
      name = `${baseName}_${i}`;
    }
    schemas[name] = target.node;
    components[bucket] = schemas;
    const pointer = prefix + name.replace(/~/g, "~0");
    movedPointers.set(originalPointer, pointer);
    return pointer;
  }

  for (const { path, ref } of references) {
    const target = findBundledSchema(bundle, path);
    if (!target) {
      continue;
    }
    const [file, fragment] = ref.split("#");
    const last = (fragment || file).split("/").pop() ?? "";
    const name = decodeURIComponent(last).replace(/\.(?:ya?ml|json)$/i, "");
    const pointer = addComponent(target, name);
    if (pointer) {
      replacements.push({ path, pointer });
    }
  }

  // External Path Items and Responses can bring in schemas that were absent from the root document.
  const directLocations = [...movedPointers.keys()];
  const isLocalRef = (value: unknown): value is string =>
    typeof value === "string" && value.startsWith("#/");
  for (const { ref } of schemaReferences(bundle, swagger, isLocalRef)) {
    const target = findBundledSchema(bundle, decodePointer(ref));
    if (!target) {
      continue;
    }
    const pointer = localPointer(target.path);
    if (pointer.startsWith(prefix) ||
        directLocations.some((location) => pointer === location || pointer.startsWith(location + "/"))) {
      continue;
    }
    addComponent(target, target.path[target.path.length - 1] ?? "");
  }

  const originalLocations = [...movedPointers.keys()];
  // Bundling points recursive references at the inline copy. That copy is
  // about to become an alias to the component, so update its references first.
  const visited = new WeakMap<object, Set<ScanContext>>();
  function followMovedSchemas(node: unknown, context: ScanContext): void {
    if (!node || typeof node !== "object" || alreadyVisited(node, context, visited)) {
      return;
    }
    if (
      !isNamedMap(context) && "$ref" in node &&
      typeof node.$ref === "string" &&
      node.$ref.startsWith("#/")
    ) {
      const path = decodePointer(node.$ref);
      const reference = localPointer(path);
      let destination = movedPointers.get(reference);
      if (!destination && !reference.startsWith(prefix)) {
        const target = findBundledSchema(bundle, path);
        if (target) {
          const pointer = localPointer(target.path);
          destination = pointer.startsWith(prefix) ? pointer : movedPointers.get(pointer);
          if (!destination && originalLocations.some((location) => pointer.startsWith(location + "/"))) {
            destination = addComponent(target, target.path[target.path.length - 1] ?? "");
            followMovedSchemas(target.node, "schema");
          }
        }
      }
      if (destination) {
        node.$ref = destination;
      }
    }
    for (const { child, literal, context: next } of referenceChildren(node, context, swagger)) {
      if (!literal || targets.has(child)) {
        followMovedSchemas(child, next);
      }
    }
  }
  followMovedSchemas(bundle, "object");
  for (const { path, pointer } of replacements) {
    const parent = readNode(bundle, path.slice(0, -1));
    if (parent) {
      parent[path[path.length - 1]] = { $ref: pointer };
    }
  }
}

function localPointer(path: string[]): string {
  return "#/" + path.map((key) => key.replace(/~/g, "~0").replace(/\//g, "~1")).join("/");
}

function findBundledSchema(document: Document, initialPath: string[]) {
  const visited = new Set<string>();
  let path = initialPath;
  let node = readNode(document, path);
  while (typeof node?.$ref === "string" && node.$ref.startsWith("#/")) {
    if (visited.has(node.$ref)) {
      return undefined;
    }
    visited.add(node.$ref);
    path = decodePointer(node.$ref);
    node = readNode(document, path);
  }
  return node && { node, path };
}

function decodePointer(pointer: string): string[] {
  return decodeURIComponent(pointer.slice(2)).split("/")
    .map((key) => key.replace(/~1/g, "/").replace(/~0/g, "~"));
}
