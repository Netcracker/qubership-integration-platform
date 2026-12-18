import { isBlockScalar, yamlEdit, type YamlPath } from "./yamlEdits";

import { Uri, window } from "vscode";
import { isAlias, isMap, isScalar, isSeq, parseDocument, type Document } from "yaml";
import { FileCacheService } from "../../services/FileCacheService";
import type { FileApi } from "./fileApi";
import { fileApi } from "./fileApiProvider";
import { FILE_EXTENSIONS, hasFileExtension } from "./fileExtensions";
import { isObject } from "./serviceFiles";
import { queueYamlWrite } from "./writeQueue";

export { createWriteQueue,withServiceChange } from "./writeQueue";

export type YamlUpdate = object | ((document: any) => void);
type YamlFiles = Pick<FileApi, "readFileContent" | "readFileBytes" | "writeFile">;

export async function writeMainServiceChanges(uri: Uri, update: YamlUpdate, files: YamlFiles): Promise<void> {
  if (await writeYamlChanges(uri, update, files)) {
    FileCacheService.getInstance().invalidateByUri(uri);
    window.showInformationMessage("Service has been updated.");
  }
}

export async function writeYamlChanges(
  uri: Uri,
  update: YamlUpdate,
  files: YamlFiles = fileApi,
): Promise<boolean> {
  return await queueYamlWrite(uri, () => patchYaml(uri, update, files));
}

async function patchYaml(
  uri: Uri,
  update: YamlUpdate,
  files: YamlFiles,
): Promise<boolean> {
  const originalBytes = await files.readFileBytes?.(uri);
  const source = originalBytes
    ? new TextDecoder("utf-8", { ignoreBOM: true }).decode(originalBytes)
    : await files.readFileContent(uri);
  const original = source.startsWith("\uFEFF") ? source.slice(1) : source;
  const document = parseDocument(original, { keepSourceTokens: true });
  if (document.errors.length) {
    throw new Error(`Cannot update "${uri.path}". Correct the YAML and retry. ${document.errors[0].message}`);
  }
  const before = document.toJS();
  const updated = typeof update === "function" ? copyYamlValue(before) : update;
  if (typeof update === "function") {
    update(updated);
  }
  const changes = collapseAliasEdits(
    document,
    changedPaths(before, updated),
    updated,
  );
  if (changes.length === 0) {
    return false;
  }
  const updatedDocument = document.clone();
  for (const { path, value } of changes) {
    if (value === undefined) {
      updatedDocument.deleteIn(path);
    } else {
      const before = document.getIn(path, true);
      if (isAlias(before)) {
        const node = updatedDocument.createNode(value);
        node.comment = before.comment;
        if (isMap(node) || isSeq(node)) {
          node.flow = true;
        }
        updatedDocument.setIn(path, node);
      } else {
        updatedDocument.setIn(path, value);
      }
      const after = updatedDocument.getIn(path, true);
      if ((isScalar(before) || isAlias(before)) && isScalar(after) && typeof value === "string" &&
          (isScalar(before) && isBlockScalar(before) ? value === "" : value.includes("\n"))) {
        after.type = "QUOTE_DOUBLE";
      }
    }
  }
  // Editing an anchor can change the value of untouched aliases.
  const preserved = preserveAliasValues(updatedDocument, updated);
  const indentlessSequence = /^( *)[^\s:][^\n]*:[ \t]*(?:#[^\n]*)?\r?\n\1- /m;
  const serialized = updatedDocument.toString({
    lineWidth: 0,
    indentSeq: !indentlessSequence.test(original),
  });
  const rendered = parseDocument(serialized);
  const edits = [...changes.map(({ path }) => path), ...preserved].flatMap((path) =>
    yamlEdit(original, document, serialized, rendered, path),
  );
  const lineEnding = original.includes("\r\n") ? "\r\n" : "\n";
  const fallback = restoreNumericVersionSpelling(document, rendered, serialized, changes);
  let result = fallback.replace(/\n/g, lineEnding);
  if (edits.every((edit) => edit !== undefined)) {
    const sortedEdits = [...edits].sort((a, b) => a.start - b.start);
    const patched = sortedEdits
      .reduceRight(
        (source, { start, end, text }) =>
          source.slice(0, start) + text.replace(/\n/g, lineEnding) + source.slice(end),
        original,
      );
    const patchedDocument = parseDocument(patched);
    try {
      if (!patchedDocument.errors.length &&
          !changedPaths(patchedDocument.toJS(), updated).length) {
        result = patched;
      }
    } catch (error) {
      if (!(error instanceof ReferenceError)) {
        throw error;
      }
    }
  }
  if (!original.endsWith("\n")) {
    result = result.replace(/\r?\n$/, "");
  }
  const bom = source === original ? "" : "\uFEFF";
  const bytes = new TextEncoder().encode(bom + result);
  try {
    await files.writeFile(uri, bytes);
  } catch (error) {
    if (originalBytes && hasFileExtension(uri, FILE_EXTENSIONS.service)) {
      await restoreServiceWrite(files, uri, originalBytes, bytes);
    }
    throw error;
  }
  return true;
}

// Replacing an open file by rename closes its editor. Restore only bytes from this failed write.
async function restoreServiceWrite(files: YamlFiles, uri: Uri, original: Uint8Array, attempted: Uint8Array) {
  const current = await files.readFileBytes?.(uri);
  if (!current || (current.length === original.length && current.every((byte, i) => byte === original[i]))) {
    return;
  }
  if (current.length <= attempted.length && current.every((byte, i) => byte === attempted[i])) {
    await files.writeFile(uri, original);
  }
}

function restoreNumericVersionSpelling(
  document: Document,
  rendered: Document,
  serialized: string,
  changes: Array<{ path: YamlPath; value: any }>,
): string {
  const versionChanged = changes.some(
    ({ path }) =>
      path.length === 0 ||
      (path[0] === "content" && (path.length === 1 || path[1] === "version")),
  );
  if (versionChanged) {
    return serialized;
  }
  const originalVersion = document.getIn(["content", "version"], true);
  if (
    !isScalar(originalVersion) ||
    typeof originalVersion.value !== "number" ||
    typeof originalVersion.source !== "string"
  ) {
    return serialized;
  }
  const renderedVersion = rendered.getIn(["content", "version"], true);
  if (!isScalar(renderedVersion) || !renderedVersion.range) {
    return serialized;
  }
  const [start, end] = renderedVersion.range;
  if (serialized.slice(start, end) === originalVersion.source) {
    return serialized;
  }
  return (
    serialized.slice(0, start) +
    originalVersion.source +
    serialized.slice(end)
  );
}

export function copyYamlValue(value: any): any {
  if (Array.isArray(value)) {
    return value.map(copyYamlValue);
  }
  if (isObject(value) && Object.getPrototypeOf(value) === Object.prototype) {
    return Object.fromEntries(
      Object.entries(value).map(([key, child]) => [key, copyYamlValue(child)]),
    );
  }
  return value;
}

function collapseAliasEdits(
  document: Document,
  changes: ReturnType<typeof changedPaths>,
  updated: object,
): ReturnType<typeof changedPaths> {
  const unique = new Map<string, { path: YamlPath; value: any }>();
  for (const change of changes) {
    const alias = aliasPath(document, change.path);
    const path = alias ?? change.path;
    const value = alias ? valueAt(updated, alias) : change.value;
    unique.set(JSON.stringify(path), { path, value });
  }
  return [...unique.values()];
}

function aliasPath(document: Document, path: YamlPath): YamlPath | undefined {
  for (let length = 1; length <= path.length; length++) {
    const prefix = path.slice(0, length);
    if (isAlias(document.getIn(prefix, true))) {
      return prefix;
    }
  }
}

function valueAt(value: object, path: YamlPath): any {
  return path.reduce<any>((node, key) => node[key], value);
}

function preserveAliasValues(document: Document, updated: object): YamlPath[] {
  const paths = new Map<string, YamlPath>();
  function replace(path: YamlPath) {
    const key = JSON.stringify(path);
    if (paths.has(key)) {
      return;
    }
    const alias = document.getIn(path, true);
    const value = valueAt(updated, path);
    const replacement = document.createNode(value);
    if (isAlias(alias)) {
      replacement.comment = alias.comment;
    }
    if (isScalar(replacement) && typeof value === "string" && value.includes("\n")) {
      replacement.type = "QUOTE_DOUBLE";
    }
    document.setIn(path, replacement);
    paths.set(key, path);
  }

  function replaceUnresolved(node: unknown, path: YamlPath) {
    if (isAlias(node) && !node.resolve(document)) {
      replace(path);
    } else if (isMap(node)) {
      for (const { key, value } of node.items) {
        if (isScalar(key) && (typeof key.value === "string" || typeof key.value === "number")) {
          replaceUnresolved(value, [...path, key.value]);
        }
      }
    } else if (isSeq(node)) {
      node.items.forEach((value, index) => replaceUnresolved(value, [...path, index]));
    }
  }

  replaceUnresolved(document.contents, []);
  for (const { path } of changedPaths(document.toJS(), updated)) {
    const prefix = aliasPath(document, path);
    if (prefix) {
      replace(prefix);
    }
  }
  return [...paths.values()];
}

function changedPaths(
  before: any,
  after: any,
  path: Array<string | number> = [],
): Array<{ path: Array<string | number>; value: any }> {
  if (before === after) {
    return [];
  }
  if (
    Array.isArray(before) &&
    Array.isArray(after) &&
    after.length >= before.length
  ) {
    return after.flatMap((entry, index) =>
      changedPaths(before[index], entry, [...path, index]),
    );
  }
  if (isObject(before) && isObject(after)) {
    return [
      ...new Set([...Object.keys(before), ...Object.keys(after)]),
    ].flatMap((key) => changedPaths(before[key], after[key], [...path, key]));
  }
  return [{ path, value: after }];
}
