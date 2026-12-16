import type { AsyncApiV3Data, AsyncApiV3Operation } from "../parserTypes";

/** Shared helpers for the AsyncAPI parser/resolver/normalizer modules. */

export function isObject(value: unknown): value is Record<string, any> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

export function deepClone<T>(value: T): T {
  if (value === undefined || value === null) {
    return value;
  }
  return JSON.parse(JSON.stringify(value));
}

export function resolveAsyncReference<T>(
  root: unknown,
  value: T,
  source?: string,
  path?: string,
): T | undefined {
  return resolveAddressedAsyncReference(root, value, source, path)?.value;
}

export function resolveAddressedAsyncReference<T>(
  root: unknown,
  value: T,
  source?: string,
  path?: string,
): { value: T; path?: string } | undefined {
  const visited = new Set<string>();
  let current: unknown = value;
  while (isObject(current) && typeof current.$ref === "string") {
    const ref = current.$ref;
    if (!ref.startsWith("#/") || visited.has(ref)) {
      return undefined;
    }
    visited.add(ref);
    let node: unknown = root;
    const pointer: string[] = [];
    for (const raw of ref.slice(2).split("/")) {
      let segment: string;
      try {
        segment = decodeAsyncPointerSegment(raw);
      } catch {
        const field = path ? ` at "${path}/$ref"` : "";
        const document = source ? ` in "${source}"` : "";
        throw new Error(
          `Invalid AsyncAPI reference${field}${document}. Correct the percent escape in the reference and retry.`,
        );
      }
      pointer.push(asyncPointerSegment(segment));
      if (!isObject(node) || !Object.prototype.hasOwnProperty.call(node, segment)) {
        return undefined;
      }
      node = node[segment];
    }
    current = node;
    path = "/" + pointer.join("/");
  }
  return isObject(current) ? { value: current as T, path } : undefined;
}

export function decodeAsyncPointerSegment(segment: string): string {
  return decodeURIComponent(segment).replace(/~1/g, "/").replace(/~0/g, "~");
}

export function asyncPointerSegment(name: string): string {
  return name.replace(/~/g, "~0").replace(/\//g, "~1");
}

export function resolveAsyncV3Operations(
  root: AsyncApiV3Data,
  source?: string,
): Array<[string, AsyncApiV3Operation]> {
  return Object.entries(root.operations ?? {}).flatMap(([name, value]) => {
    const path = `/operations/${asyncPointerSegment(name)}`;
    const operation = resolveAsyncReference(root, value, source, path);
    return operation
      ? [
          [
            name,
            {
              ...operation,
              reply: resolveAsyncReference(root, operation.reply, source, `${path}/reply`),
            },
          ],
        ]
      : [];
  });
}

export const schemaMapKeys = ["properties", "patternProperties", "dependencies", "definitions", "$defs"];
export const schemaListKeys = ["allOf", "anyOf", "oneOf"];
export const schemaValueKeys = [
  "additionalProperties",
  "additionalItems",
  "contains",
  "if",
  "then",
  "else",
  "not",
  "propertyNames",
  "items",
];
