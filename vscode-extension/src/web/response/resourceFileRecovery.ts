import * as vscode from "vscode";
import { deleteElements } from "./chainApiModify";
import { getMainChain } from "./chainApiRead";
import { extractFilename } from "./file/fileExtensions";
import { MissingElementResourceError } from "./missingChainResourceError";
import { relinkMissingResource } from "./resourceFileRename";

export class ResourceRecoveryCancelledError extends Error {
  constructor(filename: string) {
    super(
      `Resource "${filename}" is missing. Choose a recovery action to open the chain.`,
    );
    this.name = "ResourceRecoveryCancelledError";
  }
}

async function recreateResource({
  resource: { chainUri, resourceUri, filename },
  initialContent,
}: MissingElementResourceError): Promise<void> {
  const directory = vscode.Uri.joinPath(chainUri, "..");
  const prefix = directory.path.endsWith("/")
    ? directory.path
    : directory.path + "/";
  if (
    !resourceUri.path.startsWith(prefix) ||
    resourceUri.path === chainUri.path
  ) {
    throw new Error(`Cannot recreate "${filename}" in the chain folder.`);
  }

  await vscode.workspace.fs.createDirectory(
    vscode.Uri.joinPath(resourceUri, ".."),
  );
  const edit = new vscode.WorkspaceEdit();
  edit.createFile(resourceUri, {
    ignoreIfExists: true,
    contents: new TextEncoder().encode(initialContent),
  });
  if (!(await vscode.workspace.applyEdit(edit))) {
    throw new Error(`Could not recreate resource "${filename}".`);
  }
}

async function deleteElementWithMissingResource(
  chainUri: vscode.Uri,
  elementId: string,
): Promise<boolean> {
  const document = vscode.workspace.textDocuments.find(
    (each) => each.uri.toString() === chainUri.toString(),
  );
  if (document?.isDirty) {
    void vscode.window.showWarningMessage(
      `Save "${extractFilename(chainUri)}" before deleting the element.`,
    );
    return false;
  }

  const chain = await getMainChain(chainUri);
  await deleteElements(chainUri, chain.id, [elementId]);
  return true;
}

async function recoverResource(
  error: MissingElementResourceError,
): Promise<boolean> {
  const {
    resource: { chainUri, filename },
    element,
  } = error;
  while (true) {
    const action = await vscode.window.showQuickPick(
      ["Find Resource", "Recreate Resource", "Delete Element"],
      {
        title: `Resource "${filename}" for element "${element.name}" is missing.`,
        ignoreFocusOut: true,
      },
    );

    switch (action) {
      case "Find Resource": {
        const relinked = await relinkMissingResource(chainUri, filename);
        if (relinked !== undefined) {
          return relinked;
        }
        break;
      }
      case "Recreate Resource":
        await recreateResource(error);
        return true;
      case "Delete Element":
        return deleteElementWithMissingResource(chainUri, element.id);
      default:
        throw new ResourceRecoveryCancelledError(filename);
    }
  }
}

export async function loadChainWithResourceRecovery<T>(
  chainUri: vscode.Uri,
  load: () => Promise<T>,
): Promise<T> {
  while (true) {
    try {
      return await load();
    } catch (error) {
      if (
        !(error instanceof MissingElementResourceError) ||
        error.resource.chainUri.toString() !== chainUri.toString() ||
        !(await recoverResource(error))
      ) {
        throw error;
      }
    }
  }
}
