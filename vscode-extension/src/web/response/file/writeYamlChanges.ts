import { Uri, window } from "vscode";
import { isAlias, isMap, isNode, isPair, isScalar, isSeq, parseDocument, type CST, type Document, type YAMLMap, type YAMLSeq } from "yaml";
import type { FileApi } from "./fileApi";
import { fileApi } from "./fileApiProvider";
import { FileCacheService } from "../../services/FileCacheService";
import { isObject } from "./serviceFiles";

export type YamlUpdate = object | ((document: any) => void);
type YamlFiles = Pick<FileApi, "readFileContent" | "readFileBytes" | "writeFile">;

export function createWriteQueue() {
  const pendingWrites = new Map<string, Promise<void>>();

  return async <T>(uri: Uri, apply: () => Promise<T>): Promise<T> => {
    const key = uri.toString();
    const previous = pendingWrites.get(key) ?? Promise.resolve();
    const write = previous.then(apply);
    const completion = write.then(() => undefined, () => undefined);
    pendingWrites.set(key, completion);
    try {
      return await write;
    } finally {
      if (pendingWrites.get(key) === completion) {
        pendingWrites.delete(key);
      }
    }
  };
}

const queueYamlWrite = createWriteQueue();
const queueServiceChange = createWriteQueue();

export function withServiceChange<T>(file: Uri, apply: () => Promise<T>): Promise<T> {
  return queueServiceChange(Uri.joinPath(file, ".."), apply);
}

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
  const source = files.readFileBytes
    ? new TextDecoder("utf-8", { ignoreBOM: true }).decode(
        await files.readFileBytes(uri),
      )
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
  await files.writeFile(uri, new TextEncoder().encode(bom + result));
  return true;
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

type YamlPath = Array<string | number>;
type YamlEdit = { start: number; end: number; text: string };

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

function yamlEdit(
  original: string,
  document: Document,
  serialized: string,
  rendered: Document,
  path: YamlPath,
): YamlEdit | YamlEdit[] | undefined {
  const before = document.getIn(path, true);
  const after = rendered.getIn(path, true);
  if (isSeq(before) && isSeq(after) && before.items.length > after.items.length) {
    return deleteSequenceItems(original, document, path, before, after);
  }
  if ((isScalar(before) || isAlias(before)) && before.range && after &&
      (isScalar(after) || (isAlias(before) && (isMap(after) || isSeq(after)) && after.flow)) &&
      after.range) {
    const [start, end] = before.range;
    const [newStart, newEnd] = after.range;
    const value = serialized.slice(newStart, newEnd);
    const oldValue = original.slice(start, end);
    if ((!isScalar(before) || !isBlockScalar(before)) && !value.includes("\n")) {
      const prefix = start === end && original[start - 1] === ":" ? " " : "";
      const suffix = start === end && original[end] === "#" ? " " : "";
      return { start, end, text: prefix + value + suffix };
    }
    if (isScalar(before) && isBlockScalar(before) && isScalar(after) && !isBlockScalar(after)) {
      const line = serialized.slice(newStart, after.range[2]).replace(/\n$/, "");
      return { start, end, text: line + (oldValue.endsWith("\n") ? "\n" : "") };
    }
    if (isScalar(before) && isBlockScalar(before) && isScalar(after) && isBlockScalar(after)) {
      const indentAt = (source: string, offset: number) =>
        /^ */.exec(source.slice(source.lastIndexOf("\n", offset - 1) + 1))![0];
      const beforeIndent = indentAt(original, start);
      const afterIndent = indentAt(serialized, newStart);
      const text = value.replace(
        new RegExp(`\n${afterIndent}(?= )`, "g"),
        "\n" + beforeIndent,
      );
      return { start, end, text };
    }
  }
  if (before !== undefined || !isNode(after) || !after.range) {
    return undefined;
  }

  const fieldName = path[path.length - 1];
  const parentPath = path.slice(0, -1);
  const parent = document.getIn(parentPath, true);
  const newParent = rendered.getIn(parentPath, true);
  let entryStart;
  if (isMap(parent) && isMap(newParent) && typeof fieldName === "string") {
    const pair = newParent.items.find(({ key }) => isScalar(key) && key.value === fieldName);
    if (isNode(pair?.key)) {
      entryStart = pair.key.range?.[0];
    }
  } else if (isSeq(parent) && typeof fieldName === "number" && fieldName >= parent.items.length) {
    const [valueStart] = after.range;
    if (parent.flow) {
      entryStart = valueStart;
    } else {
      const lineStart = serialized.lastIndexOf("\n", valueStart - 1) + 1;
      if (/^ *- /.test(serialized.slice(lineStart, valueStart))) {
        entryStart = serialized.indexOf("-", lineStart);
      }
    }
  }
  if (entryStart === undefined || (!isMap(parent) && !isSeq(parent)) || !parent.range) {
    return undefined;
  }
  const field = serialized.slice(entryStart, after.range[1]).replace(/\n$/, "");

  if (parent.flow) {
    const last = parent.items[parent.items.length - 1];
    const lastNode = isPair(last) ? last.value ?? last.key : last;
    const lastKey = isPair(last) ? last.key : last;
    if (isNode(lastNode) && lastNode.range && isNode(lastKey) && lastKey.range) {
      let index = 0;
      let itemCount = 1;
      if (typeof fieldName === "number" && isSeq(newParent)) {
        index = fieldName - parent.items.length;
        itemCount = newParent.items.length - parent.items.length;
      } else if (isMap(parent) && isMap(newParent)) {
        const addedKeys = newParent.items.map(({ key }) => isScalar(key) ? key.value : undefined)
          .filter((key) => key !== undefined && !parent.has(key));
        index = addedKeys.indexOf(fieldName);
        itemCount = addedKeys.length;
      }
      const appended = appendMultilineFlowItem(
        original, parent, lastKey.range[0], lastNode.range[1], field, index < itemCount - 1, index === 0,
      );
      if (appended) {
        return appended;
      }
    }
    const start = isNode(lastNode) && lastNode.range
      ? lastNode.range[1]
      : parent.range[0] + 1;
    return { start, end: start, text: (last ? ", " : "") + field };
  }

  const start = parent.range[1];
  const indent = entryStart - serialized.lastIndexOf("\n", entryStart - 1) - 1;
  const oldKeyStart = parent.range[0];
  const oldIndent = oldKeyStart - original.lastIndexOf("\n", oldKeyStart - 1) - 1;
  const padding = " ".repeat(oldIndent);
  const normalized = field.replace(new RegExp(`\n {${indent}}`, "g"), "\n" + padding);
  const prefix = start && original[start - 1] !== "\n" ? "\n" : "";
  const suffix = start < original.length || original.endsWith("\n") ? "\n" : "";
  return { start, end: start, text: prefix + padding + normalized + suffix };
}

function appendMultilineFlowItem(
  original: string,
  collection: YAMLMap | YAMLSeq,
  entryStart: number,
  valueEnd: number,
  field: string,
  moreItems: boolean,
  firstAppend: boolean,
): YamlEdit[] | undefined {
  const token = collection.srcToken;
  const close = token?.type === "flow-collection"
    ? token.end.find((entry) => entry.type === "flow-seq-end" || entry.type === "flow-map-end")
    : undefined;
  const closeLine = close ? original.lastIndexOf("\n", close.offset - 1) + 1 : 0;
  if (!close || closeLine <= valueEnd || !/^ *$/.test(original.slice(closeLine, close.offset))) {
    return undefined;
  }
  const lastLine = original.lastIndexOf("\n", entryStart - 1) + 1;
  const indent = /^ */.exec(original.slice(lastLine, entryStart))![0];
  const hasComma = /^\s*,/.test(original.slice(valueEnd, close.offset));
  const comma = hasComma || moreItems ? "," : "";
  const edits = [{ start: closeLine, end: closeLine, text: indent + field + comma + "\n" }];
  if (!hasComma && firstAppend) {
    edits.push({ start: valueEnd, end: valueEnd, text: "," });
  }
  return edits;
}

function deleteSequenceItems(
  original: string,
  document: Document,
  path: YamlPath,
  before: YAMLSeq,
  after: YAMLSeq,
): YamlEdit[] | undefined {
  const items = before.items;
  const retainedItems = after.items;
  if (!items.every(isScalar) || !retainedItems.every(isScalar)) {
    return undefined;
  }
  const ranges = items.map((item) => isBlockScalar(item) ? undefined : item.range);
  if (!ranges.every((range) => range !== undefined && range !== null)) {
    return undefined;
  }

  let kept = 0;
  const removed: number[] = [];
  items.forEach((item, index) => {
    if (kept < retainedItems.length && item.value === retainedItems[kept].value) {
      kept++;
    } else {
      removed.push(index);
    }
  });
  if (kept !== retainedItems.length) {
    return undefined;
  }

  const tokens = before.srcToken;
  if (tokens?.type === "flow-collection") {
    return deleteFlowItems(original, tokens, ranges, removed);
  }
  if (tokens?.type !== "block-seq") {
    return undefined;
  }

  const edits = removed.map((index) => {
    const [offset, , end] = ranges[index];
    const start = original.lastIndexOf("\n", offset - 1) + 1;
    return { start, end, text: "" };
  });
  if (kept === 0) {
    const parent = document.getIn(path.slice(0, -1), true);
    const field = path[path.length - 1];
    const key = isMap(parent)
      ? parent.items.find(({ key }) => isScalar(key) && key.value === field)?.key
      : undefined;
    if (!isNode(key) || !key.range) {
      return undefined;
    }
    const keyColumn = key.range[0] - original.lastIndexOf("\n", key.range[0] - 1) - 1;
    const indent = Math.max(tokens.indent, keyColumn + 2);
    edits[0].text = " ".repeat(indent) + "[]" + (original[edits[0].end - 1] === "\n" ? "\n" : "");
  }
  return edits;
}

function deleteFlowItems(
  original: string,
  sequence: CST.FlowCollection,
  ranges: Array<[number, number, number]>,
  removed: number[],
): YamlEdit[] {
  const edits: YamlEdit[] = [];
  for (let index = 0; index < removed.length; index++) {
    const first = removed[index];
    let last = first;
    while (removed[index + 1] === last + 1) {
      last = removed[++index];
    }
    const leading = sequence.items[first].start;
    const following = sequence.items[last + 1]?.start ?? [];
    const commaBefore = leading.find((token) => token.type === "comma");
    const commaAfter = following.find((token) => token.type === "comma");
    const start = flowItemStart(leading, commaBefore ? commaBefore.offset + 1 : sequence.offset + 1);
    const [, valueEnd, itemEnd] = ranges[last];
    const commentPattern = original[start - 1] === "\n"
      ? /^[ \t]+#[^\r\n]*(?:\r?\n)?/
      : /^[ \t]+#[^\r\n]*/;
    const inlineComment = commentPattern.exec(original.slice(valueEnd, itemEnd))?.[0];
    const end = commaAfter
      ? flowItemStart(following, commaAfter.offset + 1)
      : valueEnd + (inlineComment?.length ?? 0);
    edits.push({ start, end, text: "" });
    if (!commaAfter && commaBefore) {
      edits.push({ start: commaBefore.offset, end: commaBefore.offset + 1, text: "" });
    }
  }
  return edits;
}

function flowItemStart(leading: CST.SourceToken[], fallback: number): number {
  const newline = leading.find((token) => token.type === "newline");
  return newline ? newline.offset + newline.source.length : fallback;
}

function isBlockScalar(node: { type?: string }): boolean {
  return node.type === "BLOCK_LITERAL" || node.type === "BLOCK_FOLDED";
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
