import {
  isAlias,
  isMap,
  isNode,
  isPair,
  isScalar,
  isSeq,
  type CST,
  type Document,
  type YAMLMap,
  type YAMLSeq,
} from "yaml";
export type YamlPath = Array<string | number>;
type YamlEdit = { start: number; end: number; text: string };

export function yamlEdit(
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
  if (
    (isScalar(before) || isAlias(before)) &&
    before.range &&
    after &&
    (isScalar(after) || (isAlias(before) && (isMap(after) || isSeq(after)) && after.flow)) &&
    after.range
  ) {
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
      const text = value.replace(new RegExp(`\n${afterIndent}(?= )`, "g"), "\n" + beforeIndent);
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
    const lastNode = isPair(last) ? (last.value ?? last.key) : last;
    const lastKey = isPair(last) ? last.key : last;
    if (isNode(lastNode) && lastNode.range && isNode(lastKey) && lastKey.range) {
      let index = 0;
      let itemCount = 1;
      if (typeof fieldName === "number" && isSeq(newParent)) {
        index = fieldName - parent.items.length;
        itemCount = newParent.items.length - parent.items.length;
      } else if (isMap(parent) && isMap(newParent)) {
        const addedKeys = newParent.items
          .map(({ key }) => (isScalar(key) ? key.value : undefined))
          .filter((key) => key !== undefined && !parent.has(key));
        index = addedKeys.indexOf(fieldName);
        itemCount = addedKeys.length;
      }
      const appended = appendMultilineFlowItem(
        original,
        parent,
        lastKey.range[0],
        lastNode.range[1],
        field,
        index < itemCount - 1,
        index === 0,
      );
      if (appended) {
        return appended;
      }
    }
    const start = isNode(lastNode) && lastNode.range ? lastNode.range[1] : parent.range[0] + 1;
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
  const close =
    token?.type === "flow-collection"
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
  const ranges = items.map((item) => (isBlockScalar(item) ? undefined : item.range));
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
    const commentPattern = original[start - 1] === "\n" ? /^[ \t]+#[^\r\n]*(?:\r?\n)?/ : /^[ \t]+#[^\r\n]*/;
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

export function isBlockScalar(node: { type?: string }): boolean {
  return node.type === "BLOCK_LITERAL" || node.type === "BLOCK_FOLDED";
}
