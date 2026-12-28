import SwaggerParser = require("@apidevtools/swagger-parser");
import { type OpenApiData, type OpenApiOperationLocation } from "./parserTypes";

import { readReferencedSources } from "./openApiReferences";
import {
  isExternalRef,
  localPointer,
  promoteComponentSchemas,
  schemaReferences,
} from "./openApiSchemaReferences";
import {
  copyOpenApiSource,
  createOpenApiSourceCache,
  displayPath,
  OpenApiSourceCache,
  SourceDocument,
  sourceUrl,
  supportsReferenceSiblingsVersion,
} from "./openApiSourceDocuments";
import { alreadyVisited, Document, isNamedMap, referenceChildren, ScanContext } from "./openApiTraversal";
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
  const { sources, targets, hasExternal, reachable, unresolvedExamples, scopedExternalRefs } =
    readReferencedSources(spec, rootUrl, cache, swagger, { supportsReferenceSiblings, operation });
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
        Object.entries(source.webhooks).filter(
          ([, entry]) => entry && typeof entry === "object" && targets.has(entry),
        ),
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
            throw new Error(`Referenced file "${displayPath(file.url)}" is missing from the API sources`);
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
  if (!isNamedMap(context) && typeof ref === "string" && targets.has(node) && !ignored.reachable.has(node)) {
    // Keep the pointer target addressable while hiding references the bundler must not follow.
    ignored.hiddenRefs.set(node, ref);
    delete (node as Document).$ref;
  }
  for (const { key, child, literal, context: next } of referenceChildren(node, context, swagger)) {
    const inactiveRef =
      child &&
      typeof child === "object" &&
      !isNamedMap(next) &&
      typeof child.$ref === "string" &&
      !ignored.reachable.has(child);
    if (
      child &&
      typeof child === "object" &&
      (ignored.unresolvedExamples.has(child) ||
        (inactiveRef && !targets.has(child)) ||
        (literal && !targets.has(child)))
    ) {
      // The bundler resolves references even outside the requested operations.
      const placeholder = {};
      values.set(placeholder, child);
      (node as Document)[key] = placeholder;
    } else {
      hideLiteralValues(child, next, swagger, values, targets, ignored, visited);
    }
  }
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

export {
  createOpenApiSourceCache,
  supportsReferenceSiblingsVersion,
  type OpenApiSourceCache,
} from "./openApiSourceDocuments";
