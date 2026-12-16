import { OPENAPI_HTTP_METHODS, type OpenApiOperationLocation } from "./parserTypes";
import { parseStructuredContent } from "./structuredContentParser";

import { localPointer } from "./openApiSchemaReferences";
import {
  copyOpenApiSource,
  createOpenApiSourceCache,
  displayPath,
  findSchemaAnchor,
  indexSchemaResources,
  OpenApiSourceCache,
  sanitizeDisplayReference,
  schemaBase,
  SchemaResource,
  SourceDocument,
  sourceUrl,
  supportsReferenceSiblingsVersion,
} from "./openApiSourceDocuments";
import {
  alreadyVisited,
  decodePointer,
  Document,
  isNamedMap,
  readNode,
  referenceChildren,
  ScanContext,
} from "./openApiTraversal";
export function openApiSourceGroups(
  documents: SourceDocument[],
  candidatePaths: string[],
  cache: OpenApiSourceCache = createOpenApiSourceCache(documents),
  mode: "loose" | "archive" = "loose",
): Map<string, Set<string>> {
  const candidates = new Map(
    candidatePaths.map((path) => {
      const url = sourceUrl(path);
      const entry = cache.getParsed(url);
      const root = entry?.ok ? entry.value : parseStructuredContent(cache.files.get(url)!);
      const { sources, pathSources } = readReferencedSources(root, url, cache, Boolean(root.swagger), {
        discoverRoot: true,
        supportsReferenceSiblings: supportsReferenceSiblingsVersion(root.openapi),
      });
      const urls = new Set(sources.keys());
      const dependencies = mode === "archive" ? urls : pathSources;
      return [path, { version: root.info?.version, dependencies, url, urls }] as const;
    }),
  );
  const roots = candidatePaths.filter((path) => {
    const candidate = candidates.get(path)!;
    return !candidatePaths.some((other) => {
      const parent = candidates.get(other)!;
      return (
        other !== path &&
        (mode === "archive" || candidate.version === parent.version) &&
        parent.dependencies.has(candidate.url) &&
        !candidate.dependencies.has(parent.url)
      );
    });
  });
  const paths = new Map(documents.map(({ path }) => [sourceUrl(path), path]));
  return new Map(
    roots.map((root) => {
      const urls = candidates.get(root)!.urls;
      const sources = new Set<string>();
      for (const url of urls) {
        const path = paths.get(url);
        if (path !== undefined) {
          sources.add(path);
        }
      }
      return [root, sources];
    }),
  );
}

export function readReferencedSources(
  root: Document,
  rootUrl: string,
  cache: OpenApiSourceCache,
  swagger: boolean,
  {
    discoverRoot = false,
    supportsReferenceSiblings = false,
    operation,
  }: {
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
    {
      node: initialNode,
      url: rootUrl,
      context: initialContext,
      path: discoverRoot ? [] : operation ? ["paths", operation.path] : ["paths"],
    },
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
        if (
          context === "pathItem" &&
          operation &&
          OPENAPI_HTTP_METHODS.has(key) &&
          key !== operation.method
        ) {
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
          const base = context === "schema" ? (resource ?? url) : url;
          let destination: URL;
          try {
            destination = new URL(child, base);
          } catch {
            const pointer = childPath.map((part) => part.replace(/~/g, "~0").replace(/\//g, "~1")).join("/");
            throw new Error(
              `Invalid OpenAPI reference at "/${pointer}" in "${displayPath(url)}". Correct the reference and retry.`,
            );
          }
          const fragment = destination.hash.slice(1);
          destination.hash = "";
          const location = destination.href;
          const embedded =
            supportsReferenceSiblings && context === "schema"
              ? (resources.get(location) ?? companionResources?.get(location))
              : undefined;
          const sourceUrl = embedded?.url ?? location;
          const external = sourceUrl !== url;
          if (!sources.has(sourceUrl)) {
            const entry = cache.getParsed(sourceUrl);
            if (entry === undefined) {
              if (!discoverRoot) {
                if (context !== "example") {
                  throw new Error(
                    `Referenced file "${displayPath(sourceUrl)}" is missing from the API sources. Restore it or correct the reference in "${displayPath(url)}".`,
                  );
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
              throw new Error(
                `OpenAPI source "${displayPath(sourceUrl)}", referenced by "${displayPath(url)}", is invalid JSON or YAML. Fix its syntax or correct the reference.`,
              );
            }
            if (entry.value === null || entry.value === undefined) {
              if (!discoverRoot && context !== "example") {
                throw new Error(
                  `Referenced file "${displayPath(sourceUrl)}" is empty. Restore its contents or correct the reference in "${displayPath(url)}".`,
                );
              }
              if (!discoverRoot) {
                unresolvedExamples.add(value);
              }
              continue;
            }
            const indexingError = supportsReferenceSiblings
              ? companionResourceErrors?.get(sourceUrl)
              : undefined;
            if (indexingError) {
              if (discoverRoot || context === "example") {
                if (!discoverRoot) {
                  unresolvedExamples.add(value);
                }
                continue;
              }
              throw indexingError;
            }
            const source: Document = discoverRoot
              ? entry.value
              : supportsReferenceSiblings
                ? copyOpenApiSource(entry.value, sourceUrl)
                : structuredClone(entry.value);
            sources.set(sourceUrl, source);
            if (supportsReferenceSiblings) {
              indexSchemaResources(
                source,
                source.openapi || source.swagger ? "object" : context,
                sourceUrl,
                swagger,
                resources,
              );
            }
            if (discoverRoot) {
              pending.push({ node: source, url: sourceUrl, context: "object", path: [] });
            }
          }
          const sourceDoc = sources.get(sourceUrl);
          let target = embedded && sourceDoc ? readNode(sourceDoc, embedded.path) : sourceDoc;
          let targetResource: string | undefined = embedded ? location : undefined;
          const namedAnchor =
            supportsReferenceSiblings &&
            context === "schema" &&
            Boolean(fragment) &&
            !fragment.startsWith("/");
          let pointer: string[] | undefined;
          try {
            if (namedAnchor) {
              pointer = findSchemaAnchor(
                target,
                decodeURIComponent(fragment),
                sourceUrl,
                swagger,
                targetResource,
              );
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
              target =
                target && Object.prototype.hasOwnProperty.call(target, segment) ? target[segment] : undefined;
              if (target && typeof target === "object") {
                targets.add(target);
              }
            }
            if (!discoverRoot && (embedded || namedAnchor || base !== url)) {
              const fullPath = [...(embedded?.path ?? []), ...pointer];
              (value as Document).$ref =
                (external ? sourceUrl : "") + (fullPath.length ? localPointer(fullPath) : "#");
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
              throw new Error(
                `Cannot resolve OpenAPI reference "${sanitizeDisplayReference(child)}" in "${displayPath(url)}". Define the target or correct the reference in that file.`,
              );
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
              indexSchemaResources(
                target,
                context,
                sourceUrl,
                swagger,
                resources,
                [...(embedded?.path ?? []), ...(pointer ?? [])],
                targetResource,
                new WeakSet(),
                entryResourceResolved,
              );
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
      return new Set(
        (Array.isArray(parameters) ? parameters : [])
          .map((parameter) => parameterIdentity(parameter, documentUrl, readDocument))
          .filter((identity): identity is string => identity !== undefined),
      );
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
