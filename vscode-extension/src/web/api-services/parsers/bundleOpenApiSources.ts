import SwaggerParser = require("@apidevtools/swagger-parser");
import { parseStructuredContent } from "./structuredContentParser";
import { OPENAPI_HTTP_METHODS, type OpenApiData, type OpenApiOperationLocation } from "./parserTypes";
import { SUBSCHEMA_KEYWORDS, SUBSCHEMA_MAP_KEYWORDS } from "./openApiSubschemaKeywords";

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
const SCHEMA_MAPS = new Set<string>(["schemas", ...SUBSCHEMA_MAP_KEYWORDS]);
const SUBSCHEMAS = new Set<string>(SUBSCHEMA_KEYWORDS);

const supportsReferenceSiblingsVersion = (version: unknown) =>
  typeof version === "string" && /^3\.[12]\./.test(version);

const WORKSPACE_URL = "https://cip-workspace.invalid/";
const sourceUrl = (path: string) =>
  new URL(path.split("/").map(encodeURIComponent).join("/"), WORKSPACE_URL).href;
const sanitizeDisplayReference = (raw: string): string => {
  if (raw.startsWith(WORKSPACE_URL)) {
    return decodeURIComponent(new URL(raw).pathname.slice(1));
  }
  try {
    const parsed = new URL(raw);
    parsed.username = "";
    parsed.password = "";
    parsed.search = "";
    return parsed.href;
  } catch {
    return raw.replace(/\?[^#]*/, "");
  }
};
const displayPath = (url: string) => sanitizeDisplayReference(url);

export interface OpenApiSourceCache {
  readonly files: Map<string, string>;
  getParsed(url: string): { ok: true; value: any } | { ok: false; error: unknown; unreadable?: true } | undefined;
  getCompanionResources(swagger: boolean): {
    resources: Map<string, SchemaResource>;
    errors: Map<string, Error>;
  };
}

export function createOpenApiSourceCache(
  documents: SourceDocument[],
  readErrors: ReadonlyMap<string, unknown> = new Map(),
): OpenApiSourceCache {
  const files = new Map(documents.map(({ path, text }) => [sourceUrl(path), text]));
  const parsed = new Map<string, NonNullable<ReturnType<OpenApiSourceCache["getParsed"]>>>();
  for (const [path, error] of readErrors) {
    parsed.set(sourceUrl(path), { ok: false, error, unreadable: true });
  }
  const companionResourcesByMode = new Map<
    boolean,
    { resources: Map<string, SchemaResource>; errors: Map<string, Error> }
  >();

  const getParsed = (url: string) => {
    const cached = parsed.get(url);
    if (cached) {
      return cached;
    }
    const text = files.get(url);
    if (text === undefined) {
      return undefined;
    }
    try {
      const entry = { ok: true as const, value: parseStructuredContent(text) };
      parsed.set(url, entry);
      return entry;
    } catch (error) {
      const entry = { ok: false as const, error };
      parsed.set(url, entry);
      return entry;
    }
  };

  const getCompanionResources = (swagger: boolean) => {
    const cached = companionResourcesByMode.get(swagger);
    if (cached) {
      return cached;
    }
    const resources = new Map<string, SchemaResource>();
    const errors = new Map<string, Error>();
    for (const fileUrl of files.keys()) {
      const entry = getParsed(fileUrl);
      if (!entry?.ok || !entry.value || typeof entry.value !== "object") {
        continue;
      }
      if (entry.value.openapi || entry.value.swagger) {
        continue;
      }
      const fileResources = new Map<string, SchemaResource>();
      try {
        indexSchemaResources(entry.value, "schema", fileUrl, swagger, fileResources);
        for (const [id, location] of fileResources) {
          if (!resources.has(id)) {
            resources.set(id, location);
          }
        }
      } catch (error) {
        errors.set(fileUrl, invalidSchemaIdError(fileUrl, error));
      }
    }
    const result = { resources, errors };
    companionResourcesByMode.set(swagger, result);
    return result;
  };

  return { files, getParsed, getCompanionResources };
}

export function openApiRootPaths(
  documents: SourceDocument[],
  candidatePaths: string[],
  cache: OpenApiSourceCache = createOpenApiSourceCache(documents),
  mode: "loose" | "archive" = "loose",
): Set<string> {
  const candidates = new Map(candidatePaths.map((path) => {
    const url = sourceUrl(path);
    const entry = cache.getParsed(url);
    const root = entry?.ok ? entry.value : parseStructuredContent(cache.files.get(url)!);
    const { sources, pathSources } = readReferencedSources(root, url, cache, Boolean(root.swagger), {
      discoverRoot: true,
      supportsReferenceSiblings: supportsReferenceSiblingsVersion(root.openapi),
    });
    const dependencies = mode === "archive" ? new Set(sources.keys()) : pathSources;
    return [path, { version: root.info?.version, dependencies }] as const;
  }));
  return new Set(candidatePaths.filter((path) => {
    const candidate = candidates.get(path)!;
    return !candidatePaths.some((other) => {
      const parent = candidates.get(other)!;
      return other !== path && (mode === "archive" || candidate.version === parent.version) &&
        parent.dependencies.has(sourceUrl(path)) && !candidate.dependencies.has(sourceUrl(other));
    });
  }));
}

export async function bundleOpenApiSources(
  spec: OpenApiData,
  rootPath: string,
  documents: SourceDocument[],
  operation?: OpenApiOperationLocation,
  cache: OpenApiSourceCache = createOpenApiSourceCache(documents),
): Promise<OpenApiData> {
  const supportsReferenceSiblings = supportsReferenceSiblingsVersion(spec.openapi);
  const rootUrl = sourceUrl(rootPath);
  if (supportsReferenceSiblings) {
    spec = copyOpenApiSource(spec, rootUrl);
  }
  const swagger = Boolean(spec.swagger);
  const { sources, targets, hasExternal, reachable, unresolvedExamples, scopedExternalRefs } = readReferencedSources(
    spec, rootUrl, cache, swagger, { supportsReferenceSiblings, operation },
  );
  if (!hasExternal) {
    return spec;
  }
  const literalValues = new WeakMap<object, object>();
  const hiddenRefs = new WeakMap<object, string>();
  const ignored = { reachable, unresolvedExamples, hiddenRefs };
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

function copyOpenApiSource<T>(document: T, url: string): T {
  try {
    return JSON.parse(JSON.stringify(document)) as T;
  } catch {
    throw new Error(`Cannot read OpenAPI source "${displayPath(url)}". Replace recursive YAML aliases with schema references and retry.`);
  }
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

function invalidSchemaIdError(url: string, error: unknown): Error {
  if (error instanceof Error && error.message.includes(displayPath(url))) {
    return error;
  }
  const detail = error instanceof Error ? error.message : String(error);
  return new Error(`OpenAPI schema "${displayPath(url)}" contains an invalid $id: ${detail}`);
}

function schemaBase(node: Document, resource: string | undefined, url: string): string | undefined {
  if (typeof node.$id !== "string") {
    return resource;
  }
  try {
    return new URL(node.$id, resource ?? url).href.split("#", 1)[0];
  } catch (error) {
    throw invalidSchemaIdError(url, error);
  }
}

type SchemaResource = { url: string; path: string[] };

function indexSchemaResources(
  node: unknown,
  context: ScanContext,
  url: string,
  swagger: boolean,
  resources: Map<string, SchemaResource>,
  path: string[] = [],
  resource?: string,
  ancestors = new WeakSet<object>(),
  resourceResolved = false,
): void {
  if (!node || typeof node !== "object" || ancestors.has(node)) {
    return;
  }
  ancestors.add(node);
  if (context === "schema" && typeof (node as Document).$id === "string" && !resourceResolved) {
    try {
      resource = schemaBase(node as Document, resource, url)!;
      if (!resources.has(resource)) {
        resources.set(resource, { url, path });
      }
    } catch {
      ancestors.delete(node);
      return;
    }
  }
  for (const { key, child, literal, context: next } of referenceChildren(node, context, swagger)) {
    if (!literal) {
      indexSchemaResources(child, next, url, swagger, resources, [...path, key],
        next === "schema" || next === "schemaMap" ? resource : undefined, ancestors);
    }
  }
  ancestors.delete(node);
}

function findSchemaAnchor(
  document: Document | undefined,
  anchor: string,
  url: string,
  swagger: boolean,
  resource?: string,
): string[] | undefined {
  const rootContext = document?.openapi || document?.swagger ? "object" : "schema";
  const rootResource = resource ?? (rootContext === "schema" && document ? schemaBase(document, undefined, url) : undefined);
  const ancestors = new WeakSet<object>();
  function find(node: unknown, context: ScanContext, path: string[]): string[] | undefined {
    if (!node || typeof node !== "object" || ancestors.has(node)) {
      return undefined;
    }
    if (context === "schema" && !Array.isArray(node)) {
      const schema = node as Document;
      if (path.length) {
        try {
          if (schemaBase(schema, rootResource, url) !== rootResource) {
            return undefined;
          }
        } catch {
          return undefined;
        }
      }
      if (schema.$anchor === anchor) {
        return path;
      }
    }
    ancestors.add(node);
    try {
      for (const { key, child, literal, context: next } of referenceChildren(node, context, swagger)) {
        if (!literal) {
          const match = find(child, next, [...path, key]);
          if (match) {
            return match;
          }
        }
      }
    } finally {
      ancestors.delete(node);
    }
  }
  return find(document, rootContext, []);
}

function readReferencedSources(
  root: Document,
  rootUrl: string,
  cache: OpenApiSourceCache,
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
  const scopedExternalRefs = new WeakSet<object>();
  const visited = new WeakMap<object, Set<ScanContext>>();
  const resources = new Map<string, SchemaResource>();
  let companionResources: Map<string, SchemaResource> | undefined;
  let companionResourceErrors: Map<string, Error> | undefined;
  if (supportsReferenceSiblings) {
    indexSchemaResources(root, "object", rootUrl, swagger, resources);
    const companion = cache.getCompanionResources(swagger);
    companionResources = companion.resources;
    companionResourceErrors = companion.errors;
  }
  let initialNode: unknown;
  let initialContext: ScanContext;
  if (discoverRoot) {
    initialNode = root;
    initialContext = "object";
  } else if (operation) {
    initialNode = root.paths?.[operation.path];
    initialContext = "pathItem";
  } else {
    initialNode = root.paths;
    initialContext = "pathMap";
  }
  const pending: Array<{
    node: unknown;
    url: string;
    context: ScanContext;
    resource?: string;
    resourceResolved?: boolean;
    path: string[];
  }> = [
    { node: initialNode, url: rootUrl, context: initialContext,
      path: discoverRoot ? [] : operation ? ["paths", operation.path] : ["paths"] },
  ];
  const readDocument = (url: string): Document | undefined => {
    const source = sources.get(url);
    if (source !== undefined) {
      return source;
    }
    const entry = cache.getParsed(url);
    return entry?.ok ? entry.value : undefined;
  };
  const overrides = operation
    ? effectiveParameterOverrides(root.paths?.[operation.path], rootUrl, operation.method, readDocument)
    : new Set<string>();
  const shadowedParameters = new Map<Document, string>();
  let hasExternal = false;
  for (const { node, url, context, resource, resourceResolved, path } of pending) {
    function scan(
      value: unknown,
      context: ScanContext,
      path: string[],
      resource?: string,
      entryResourceResolved = false,
    ): void {
      if (!value || typeof value !== "object" || alreadyVisited(value, context, visited)) {
        return;
      }
      if (supportsReferenceSiblings && context === "schema" && !Array.isArray(value)) {
        const object = value as Document;
        if (!entryResourceResolved) {
          resource = schemaBase(object, resource, url);
        }
        const reference = typeof object.$ref === "string" ? object.$ref : undefined;
        if (!discoverRoot && reference !== undefined && Object.keys(object).length > 1) {
          // Append the reference so JSON Pointers into allOf keep their targets.
          object.allOf = [...(object.allOf ?? []), { $ref: object.$ref }];
          delete object.$ref;
        }
      }
      for (const { key, child, literal, context: next } of referenceChildren(value, context, swagger)) {
        const childPath = [...path, key];
        if (context === "pathItem" && operation && OPENAPI_HTTP_METHODS.has(key) && key !== operation.method) {
          continue;
        }
        if (context === "pathItem" && key === "parameters" && operation && Array.isArray(child)) {
          child.forEach((parameter, index) => {
            const identity = parameterIdentity(parameter, url, readDocument);
            if (identity === undefined || !overrides.has(identity)) {
              scan(parameter, "object", [...childPath, String(index)]);
            } else if (typeof parameter.$ref === "string") {
              shadowedParameters.set(parameter, identity);
            }
          });
          continue;
        }
        if (!isNamedMap(context) && key === "$ref" && typeof child === "string") {
          const base = context === "schema" ? resource ?? url : url;
          let destination: URL;
          try {
            destination = new URL(child, base);
          } catch {
            const pointer = childPath.map((part) => part.replace(/~/g, "~0").replace(/\//g, "~1")).join("/");
            throw new Error(`Invalid OpenAPI reference at "/${pointer}" in "${displayPath(url)}". Correct the reference and retry.`);
          }
          const fragment = destination.hash.slice(1);
          destination.hash = "";
          const location = destination.href;
          const embedded = supportsReferenceSiblings && context === "schema"
            ? resources.get(location) ?? companionResources?.get(location)
            : undefined;
          const sourceUrl = embedded?.url ?? location;
          const external = sourceUrl !== url;
          if (!sources.has(sourceUrl)) {
            const entry = cache.getParsed(sourceUrl);
            if (entry === undefined) {
              if (!discoverRoot) {
                if (context !== "example") {
                  throw new Error(`Referenced file "${displayPath(sourceUrl)}" is missing from the API sources. Restore it or correct the reference in "${displayPath(url)}".`);
                }
                unresolvedExamples.add(value);
              }
              continue;
            }
            if (!entry.ok) {
              if (discoverRoot || context === "example") {
                if (!discoverRoot) {
                  unresolvedExamples.add(value);
                }
                continue;
              }
              if (entry.unreadable) {
                throw entry.error;
              }
              throw new Error(`OpenAPI source "${displayPath(sourceUrl)}", referenced by "${displayPath(url)}", is invalid JSON or YAML. Fix its syntax or correct the reference.`);
            }
            if (entry.value === null || entry.value === undefined) {
              if (!discoverRoot && context !== "example") {
                throw new Error(`Referenced file "${displayPath(sourceUrl)}" is empty. Restore its contents or correct the reference in "${displayPath(url)}".`);
              }
              if (!discoverRoot) {
                unresolvedExamples.add(value);
              }
              continue;
            }
            const indexingError = supportsReferenceSiblings ? companionResourceErrors?.get(sourceUrl) : undefined;
            if (indexingError) {
              if (discoverRoot || context === "example") {
                if (!discoverRoot) {
                  unresolvedExamples.add(value);
                }
                continue;
              }
              throw indexingError;
            }
            const source: Document = discoverRoot ? entry.value : supportsReferenceSiblings
              ? copyOpenApiSource(entry.value, sourceUrl) : structuredClone(entry.value);
            sources.set(sourceUrl, source);
            if (supportsReferenceSiblings) {
              indexSchemaResources(source, source.openapi || source.swagger ? "object" : context,
                sourceUrl, swagger, resources);
            }
            if (discoverRoot) {
              pending.push({ node: source, url: sourceUrl, context: "object", path: [] });
            }
          }
          const sourceDoc = sources.get(sourceUrl);
          let target = embedded && sourceDoc ? readNode(sourceDoc, embedded.path) : sourceDoc;
          let targetResource: string | undefined = embedded ? location : undefined;
          const namedAnchor = supportsReferenceSiblings && context === "schema" &&
            Boolean(fragment) && !fragment.startsWith("/");
          let pointer: string[] | undefined;
          try {
            if (namedAnchor) {
              pointer = findSchemaAnchor(target, decodeURIComponent(fragment), sourceUrl, swagger, targetResource);
            } else if (fragment.startsWith("/")) {
              pointer = decodePointer("#" + fragment);
            } else {
              pointer = [];
            }
          } catch (error) {
            if (!(error instanceof URIError)) {
              throw error;
            }
            throw new Error(
              `Invalid OpenAPI reference "${sanitizeDisplayReference(child)}" in "${displayPath(url)}". Correct the percent escape in the reference and retry.`,
            );
          }
          if (!pointer) {
            target = undefined;
          } else {
            for (let index = 0; index < pointer.length; index++) {
              const segment = pointer[index];
              if (supportsReferenceSiblings && context === "schema" && target && !(embedded && index === 0)) {
                targetResource = schemaBase(target, targetResource, sourceUrl);
              }
              target = target && Object.prototype.hasOwnProperty.call(target, segment) ? target[segment] : undefined;
              if (target && typeof target === "object") {
                targets.add(target);
              }
            }
            if (!discoverRoot && (embedded || namedAnchor || base !== url)) {
              const fullPath = [...(embedded?.path ?? []), ...pointer];
              (value as Document).$ref = (external ? sourceUrl : "") + (fullPath.length ? localPointer(fullPath) : "#");
              if (external && base !== url && !embedded) {
                scopedExternalRefs.add(value);
              }
            }
          }
          if (target === undefined || target === null) {
            if (discoverRoot) {
              continue;
            }
            if (context !== "example") {
              throw new Error(`Cannot resolve OpenAPI reference "${sanitizeDisplayReference(child)}" in "${displayPath(url)}". Define the target or correct the reference in that file.`);
            }
            unresolvedExamples.add(value);
            continue;
          }
          reachable.add(value);
          hasExternal ||= external;
          if (external && context === "pathItem") {
            pathSources.add(sourceUrl);
          }
          if (pointer?.length || external || embedded) {
            const entryResourceResolved = Boolean(embedded && (pointer?.length ?? 0) === 0);
            if (supportsReferenceSiblings && context === "schema") {
              indexSchemaResources(target, context, sourceUrl, swagger, resources,
                [...(embedded?.path ?? []), ...(pointer ?? [])], targetResource, new WeakSet(), entryResourceResolved);
            }
            pending.push({
              node: target,
              url: sourceUrl,
              context,
              resource: targetResource,
              resourceResolved: entryResourceResolved,
              path: [...(embedded?.path ?? []), ...(pointer ?? [])],
            });
          }
        } else if (!literal) {
          scan(child, next, childPath, next === "schema" || next === "schemaMap" ? resource : undefined);
        }
      }
    }
    scan(node, context, path, resource, Boolean(resourceResolved));
  }
  for (const [parameter, identity] of shadowedParameters) {
    if (!reachable.has(parameter)) {
      const [location, name] = JSON.parse(identity) as [string, string];
      delete parameter.$ref;
      parameter.in = location;
      parameter.name = name;
    }
  }
  return { sources, pathSources, targets, hasExternal, reachable, unresolvedExamples, scopedExternalRefs };
}

type StructuralSourceReader = (url: string) => Document | undefined;

function* structuralReferenceChain(
  node: Document | undefined,
  url: string,
  readDocument: StructuralSourceReader,
): Generator<{ node: Document; url: string }> {
  const visited = new Set<string>();
  while (node && typeof node === "object") {
    yield { node, url };
    if (typeof node.$ref !== "string") {
      return;
    }
    try {
      const target = new URL(node.$ref, url);
      if (visited.has(target.href)) {
        return;
      }
      visited.add(target.href);
      const pointer = target.hash ? decodePointer(target.hash) : [];
      target.hash = "";
      url = target.href;
      const source = readDocument(url);
      node = source && readNode(source, pointer);
    } catch {
      return;
    }
  }
}

function effectiveParameterOverrides(
  pathItem: Document | undefined,
  url: string,
  method: string,
  readDocument: StructuralSourceReader,
): Set<string> {
  for (const { node, url: documentUrl } of structuralReferenceChain(pathItem, url, readDocument)) {
    if (node[method]) {
      const parameters = node[method].parameters;
      return new Set((Array.isArray(parameters) ? parameters : [])
        .map((parameter) => parameterIdentity(parameter, documentUrl, readDocument))
        .filter((identity): identity is string => identity !== undefined));
    }
  }
  return new Set();
}

function parameterIdentity(
  parameter: Document | undefined,
  url: string,
  readDocument: StructuralSourceReader,
): string | undefined {
  for (const { node } of structuralReferenceChain(parameter, url, readDocument)) {
    if (typeof node.$ref !== "string" && typeof node.in === "string" && typeof node.name === "string") {
      return JSON.stringify([node.in, node.name]);
    }
  }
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
  let arrayContext: ScanContext | undefined;
  if (Array.isArray(node)) {
    arrayContext = context === "schema" ? "schema" : "object";
  }
  for (const [key, child] of Object.entries(node)) {
    yield {
      key,
      child,
      literal: !namedMap && (context === "link" && (key === "requestBody" || key === "parameters") || isLiteralField(key, child, swagger)),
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
    hiddenRefs: WeakMap<object, string>;
  },
  visited = new WeakMap<object, Set<ScanContext>>(),
): void {
  if (!node || typeof node !== "object" || alreadyVisited(node, context, visited)) {
    return;
  }
  const ref = (node as Document).$ref;
  if (!isNamedMap(context) && typeof ref === "string" &&
      targets.has(node) && !ignored.reachable.has(node)) {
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
  let components: Document;
  if (bundle.openapi) {
    bundle.components ??= {};
    components = bundle.components;
  } else {
    components = bundle;
  }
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
    let i = 1;
    while (Object.prototype.hasOwnProperty.call(schemas, name)) {
      name = `${baseName}_${i}`;
      i++;
    }
    schemas[name] = target.node;
    components[bucket] = schemas;
    const pointer = localPointer(bundle.openapi ? ["components", bucket, name] : [bucket, name]);
    movedPointers.set(originalPointer, pointer);
    return pointer;
  }

  for (const { path, ref } of references) {
    const target = findBundledSchema(bundle, path);
    if (!target) {
      continue;
    }
    const [file, fragment] = ref.split("#");
    const last = fragment?.startsWith("/")
      ? decodePointer("#" + fragment).pop() ?? ""
      : decodeURIComponent((fragment || file).split("/").pop() ?? "");
    const name = last.replace(/\.(?:ya?ml|json)$/i, "");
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
  return "#/" + path
    .map((key) => encodeURIComponent(key.replace(/~/g, "~0").replace(/\//g, "~1")))
    .join("/");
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
  return node === undefined || node === null ? undefined : { node, path };
}

function decodePointer(pointer: string): string[] {
  return decodeURIComponent(pointer.slice(2)).split("/")
    .map((key) => key.replace(/~1/g, "/").replace(/~0/g, "~"));
}
