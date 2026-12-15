import * as vscode from "vscode";
import {
  isMap,
  isScalar,
  isSeq,
  parseDocument,
  type Scalar,
  type YAMLMap,
} from "yaml";
import {
  extractFilename,
  FILE_EXTENSIONS,
  RESOURCES_FOLDER,
} from "./file/fileExtensions";

function* elementResourceFilenames(
  type: unknown,
  properties: YAMLMap,
): Iterable<Scalar> {
  const filename = properties.get("propertiesFilename", true);
  if (
    properties.get("propertiesToExportInSeparateFile") &&
    isScalar(filename)
  ) {
    yield filename;
  }

  if (type !== "service-call") {
    return;
  }

  const before = properties.get("before");
  const after = properties.get("after");
  for (const block of [before, ...(isSeq(after) ? after.items : [])]) {
    if (!isMap(block)) {
      continue;
    }

    const blockFilename = block.get("propertiesFilename", true);
    if (isScalar(blockFilename)) {
      yield blockFilename;
    }
  }
}

function* resourceFilenames(elements: unknown): Iterable<Scalar> {
  if (!isSeq(elements)) {
    return;
  }

  for (const element of elements.items) {
    if (!isMap(element)) {
      continue;
    }

    const properties = element.get("properties");
    if (isMap(properties)) {
      yield* elementResourceFilenames(element.get("type"), properties);
    }

    yield* resourceFilenames(element.get("children"));
  }
}

function filenameEdits(text: string, names: ReadonlyMap<string, string>) {
  const chain = parseDocument(text);
  if (chain.errors.length > 0) {
    return [];
  }

  const edits: { start: number; end: number; replacement: string }[] = [];
  for (const filename of resourceFilenames(
    chain.getIn(["content", "elements"]),
  )) {
    if (typeof filename.value !== "string" || !filename.range) {
      continue;
    }

    const replacement = names.get(filename.value);
    if (replacement !== undefined) {
      const [start, valueEnd] = filename.range;
      const end = start + text.slice(start, valueEnd).trimEnd().length;
      edits.push({ start, end, replacement: JSON.stringify(replacement) });
    }
  }
  return edits.sort((first, second) => second.start - first.start);
}

async function rewriteChain(
  uri: vscode.Uri,
  names: ReadonlyMap<string, string>,
): Promise<boolean> {
  const document = vscode.workspace.textDocuments.find(
    (each) => each.uri.toString() === uri.toString(),
  );
  if (document?.isDirty) {
    const edits = filenameEdits(document.getText(), names);
    if (edits.length === 0) {
      return false;
    }

    const workspaceEdit = new vscode.WorkspaceEdit();
    for (const { start, end, replacement } of edits) {
      workspaceEdit.replace(
        uri,
        new vscode.Range(document.positionAt(start), document.positionAt(end)),
        replacement,
      );
    }
    if (!(await vscode.workspace.applyEdit(workspaceEdit))) {
      throw new Error("Could not update " + extractFilename(uri));
    }
    void vscode.window.showWarningMessage(
      "Save " +
        extractFilename(uri) +
        " to keep the updated resource reference.",
    );
    return false;
  }

  const bytes = await vscode.workspace.fs.readFile(uri);
  const text = new TextDecoder("utf-8", { ignoreBOM: true }).decode(bytes);
  const edits = filenameEdits(text, names);
  if (edits.length === 0) {
    return false;
  }

  const updated = edits.reduce(
    (content, { start, end, replacement }) =>
      content.slice(0, start) + replacement + content.slice(end),
    text,
  );
  await vscode.workspace.fs.writeFile(uri, new TextEncoder().encode(updated));
  return true;
}

export async function relinkMissingResource(
  chainUri: vscode.Uri,
  filename: string,
): Promise<boolean | undefined> {
  const directory = vscode.Uri.joinPath(chainUri, "..");
  const [resource] = (await vscode.window.showOpenDialog({
    title: `Find missing resource: ${filename}`,
    openLabel: "Relink Resource",
    defaultUri: vscode.Uri.joinPath(directory, RESOURCES_FOLDER),
    canSelectFiles: true,
    canSelectFolders: false,
    canSelectMany: false,
  })) ?? [];
  if (!resource) {
    return undefined;
  }

  const prefix = directory.path.endsWith("/") ? directory.path : directory.path + "/";
  if (
    resource.scheme !== directory.scheme ||
    resource.authority !== directory.authority ||
    !resource.path.startsWith(prefix) ||
    resource.path === chainUri.path
  ) {
    await vscode.window.showWarningMessage(
      "Select a resource file in the chain folder.",
      { modal: true },
    );
    return undefined;
  }

  const replacement = resource.path.slice(prefix.length);
  return rewriteChain(chainUri, new Map([[filename, replacement]]));
}

async function updateChainDirectory(
  directory: vscode.Uri,
  oldName: string,
  newName: string,
  inResources: boolean,
): Promise<void> {
  const entries = await vscode.workspace.fs.readDirectory(directory);
  const names = new Map<string, string>();
  if (inResources) {
    const oldPath = RESOURCES_FOLDER + "/" + oldName;
    const newPath = RESOURCES_FOLDER + "/" + newName;
    names.set(oldPath, newPath);
    // A bare filename resolves next to the chain YAML before looking in resources/.
    if (!entries.some(([name]) => name === oldName)) {
      names.set(
        oldName,
        entries.some(([name]) => name === newName) ? newPath : newName,
      );
    }
  } else {
    names.set(oldName, newName);
  }

  for (const [name, type] of entries) {
    const isFile = (type & vscode.FileType.File) !== 0;
    if (
      isFile &&
      name.endsWith(FILE_EXTENSIONS.chain) &&
      (inResources || name !== newName)
    ) {
      await rewriteChain(vscode.Uri.joinPath(directory, name), names);
    }
  }
}

export async function updateRenamedResourceReferences(
  files: vscode.FileRenameEvent["files"],
): Promise<void> {
  for (const { oldUri, newUri } of files) {
    const directory = vscode.Uri.joinPath(oldUri, "..");
    if (directory.toString() !== vscode.Uri.joinPath(newUri, "..").toString()) {
      continue;
    }

    const oldName = extractFilename(oldUri);
    const newName = extractFilename(newUri);
    if (extractFilename(directory) === RESOURCES_FOLDER) {
      const parent = vscode.Uri.joinPath(directory, "..");
      if (vscode.workspace.getWorkspaceFolder(parent)) {
        await updateChainDirectory(parent, oldName, newName, true);
      }
    }
    await updateChainDirectory(directory, oldName, newName, false);
  }
}
