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

type RenameResource = (filename: string) => string | undefined;

function filenameEdits(text: string, rename: RenameResource) {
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

    const replacement = rename(filename.value);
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
  rename: RenameResource,
): Promise<boolean> {
  const document = vscode.workspace.textDocuments.find(
    (each) => each.uri.toString() === uri.toString(),
  );
  if (document?.isDirty) {
    const edits = filenameEdits(document.getText(), rename);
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
  const edits = filenameEdits(text, rename);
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
  return rewriteChain(chainUri, (name) =>
    name === filename ? replacement : undefined,
  );
}

async function updateChainDirectory(
  directory: vscode.Uri,
  oldName: string,
  newName: string,
  isFolder: boolean,
  prefix = "",
): Promise<void> {
  const entries = new Map(await vscode.workspace.fs.readDirectory(directory));
  const oldPath = prefix + oldName;
  const newPath = prefix + newName;
  const names = new Map<string, string>();

  // A bare filename resolves next to the chain YAML before looking in resources/.
  if (isFolder && oldPath === RESOURCES_FOLDER) {
    const children = await vscode.workspace.fs.readDirectory(
      vscode.Uri.joinPath(directory, newName),
    );
    for (const [name, type] of children) {
      if ((type & vscode.FileType.File) !== 0 && !entries.has(name)) {
        names.set(name, newPath + "/" + name);
      }
    }
  } else if (!isFolder) {
    names.set(oldPath, newPath);
    if (prefix === RESOURCES_FOLDER + "/" && !entries.has(oldName)) {
      names.set(oldName, entries.has(newName) ? newPath : newName);
    }
  }

  const rename = (filename: string) =>
    isFolder && filename.startsWith(oldPath + "/")
      ? newPath + filename.slice(oldPath.length)
      : names.get(filename);

  for (const [name, type] of entries) {
    const isFile = (type & vscode.FileType.File) !== 0;
    if (isFile && name.endsWith(FILE_EXTENSIONS.chain) && name !== newPath) {
      await rewriteChain(vscode.Uri.joinPath(directory, name), rename);
    }
  }
}

export async function updateRenamedResourceReferences(
  files: vscode.FileRenameEvent["files"],
): Promise<void> {
  for (const { oldUri, newUri } of files) {
    let directory = vscode.Uri.joinPath(oldUri, "..");
    if (directory.toString() !== vscode.Uri.joinPath(newUri, "..").toString()) {
      continue;
    }

    const oldName = extractFilename(oldUri);
    const newName = extractFilename(newUri);
    const { type } = await vscode.workspace.fs.stat(newUri);
    const isFolder = type === vscode.FileType.Directory;
    await updateChainDirectory(directory, oldName, newName, isFolder);

    const root = vscode.workspace.getWorkspaceFolder(directory)?.uri;
    let prefix = "";
    while (root && directory.path.length > root.path.length) {
      prefix = extractFilename(directory) + "/" + prefix;
      directory = vscode.Uri.joinPath(directory, "..");
      await updateChainDirectory(directory, oldName, newName, isFolder, prefix);
    }
  }
}
