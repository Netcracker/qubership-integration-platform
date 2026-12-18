import { parseStructuredContent } from "./structuredContentParser";

import { Document, referenceChildren, ScanContext } from "./openApiTraversal";
export type SourceDocument = { path: string; text: string; parsed?: Document };

export const supportsReferenceSiblingsVersion = (version: unknown) =>
  typeof version === "string" && /^3\.[12]\./.test(version);

const WORKSPACE_URL = "https://cip-workspace.invalid/";
export const sourceUrl = (path: string) =>
  new URL(path.split("/").map(encodeURIComponent).join("/"), WORKSPACE_URL).href;
export const sanitizeDisplayReference = (raw: string): string => {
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
export const displayPath = (url: string) => sanitizeDisplayReference(url);

export interface OpenApiSourceCache {
  readonly files: Map<string, string>;
  getParsed(
    url: string,
  ): { ok: true; value: any } | { ok: false; error: unknown; unreadable?: true } | undefined;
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
  for (const document of documents) {
    if (document.parsed) {
      parsed.set(sourceUrl(document.path), { ok: true, value: document.parsed });
    }
  }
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

export function copyOpenApiSource<T>(document: T, url: string): T {
  try {
    return JSON.parse(JSON.stringify(document)) as T;
  } catch {
    throw new Error(
      `Cannot read OpenAPI source "${displayPath(url)}". Replace recursive YAML aliases with schema references and retry.`,
    );
  }
}

function invalidSchemaIdError(url: string, error: unknown): Error {
  if (error instanceof Error && error.message.includes(displayPath(url))) {
    return error;
  }
  const detail = error instanceof Error ? error.message : String(error);
  return new Error(`OpenAPI schema "${displayPath(url)}" contains an invalid $id: ${detail}`);
}

export function schemaBase(node: Document, resource: string | undefined, url: string): string | undefined {
  if (typeof node.$id !== "string") {
    return resource;
  }
  try {
    return new URL(node.$id, resource ?? url).href.split("#", 1)[0];
  } catch (error) {
    throw invalidSchemaIdError(url, error);
  }
}

export type SchemaResource = { url: string; path: string[] };

export function indexSchemaResources(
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
      indexSchemaResources(
        child,
        next,
        url,
        swagger,
        resources,
        [...path, key],
        next === "schema" || next === "schemaMap" ? resource : undefined,
        ancestors,
      );
    }
  }
  ancestors.delete(node);
}

export function findSchemaAnchor(
  document: Document | undefined,
  anchor: string,
  url: string,
  swagger: boolean,
  resource?: string,
): string[] | undefined {
  const rootContext = document?.openapi || document?.swagger ? "object" : "schema";
  const rootResource =
    resource ?? (rootContext === "schema" && document ? schemaBase(document, undefined, url) : undefined);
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
