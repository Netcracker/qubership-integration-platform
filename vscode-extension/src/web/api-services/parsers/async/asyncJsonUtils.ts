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

export function resolveAsyncReference<T>(root: unknown, value: T): T | undefined {
  const visited = new Set<string>();
  let current: unknown = value;
  while (isObject(current) && typeof current.$ref === "string") {
    const ref = current.$ref;
    if (!ref.startsWith("#/") || visited.has(ref)) {
      return undefined;
    }
    visited.add(ref);
    let node: unknown = root;
    for (const raw of ref.slice(2).split("/")) {
      const segment = decodeURIComponent(raw).replace(/~1/g, "/").replace(/~0/g, "~");
      if (!isObject(node) || !Object.prototype.hasOwnProperty.call(node, segment)) {
        return undefined;
      }
      node = node[segment];
    }
    current = node;
  }
  return isObject(current) ? current as T : undefined;
}

export function resolveAsyncV3Operations(root: AsyncApiV3Data): Array<[string, AsyncApiV3Operation]> {
  return Object.entries(root.operations ?? {}).flatMap(([name, value]) => {
    const operation = resolveAsyncReference(root, value);
    return operation ? [[name, {
      ...operation,
      reply: resolveAsyncReference(root, operation.reply),
    }]] : [];
  });
}
