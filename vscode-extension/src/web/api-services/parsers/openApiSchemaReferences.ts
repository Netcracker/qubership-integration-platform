import {
  alreadyVisited,
  decodePointer,
  Document,
  isNamedMap,
  readNode,
  referenceChildren,
  ScanContext,
} from "./openApiTraversal";
export function isExternalRef(value: unknown): value is string {
  return typeof value === "string" && value.length > 0 && !value.startsWith("#");
}

export function schemaReferences(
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

export function promoteComponentSchemas(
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

  function addComponent(target: { node: Document; path: string[] }, baseName: string): string | undefined {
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
      ? (decodePointer("#" + fragment).pop() ?? "")
      : decodeURIComponent((fragment || file).split("/").pop() ?? "");
    const name = last.replace(/\.(?:ya?ml|json)$/i, "");
    const pointer = addComponent(target, name);
    if (pointer) {
      replacements.push({ path, pointer });
    }
  }

  // External Path Items and Responses can bring in schemas that were absent from the root document.
  const directLocations = [...movedPointers.keys()];
  const isLocalRef = (value: unknown): value is string => typeof value === "string" && value.startsWith("#/");
  for (const { ref } of schemaReferences(bundle, swagger, isLocalRef)) {
    const target = findBundledSchema(bundle, decodePointer(ref));
    if (!target) {
      continue;
    }
    const pointer = localPointer(target.path);
    if (
      pointer.startsWith(prefix) ||
      directLocations.some((location) => pointer === location || pointer.startsWith(location + "/"))
    ) {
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
      !isNamedMap(context) &&
      "$ref" in node &&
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

export function localPointer(path: string[]): string {
  return "#/" + path.map((key) => encodeURIComponent(key.replace(/~/g, "~0").replace(/\//g, "~1"))).join("/");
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
