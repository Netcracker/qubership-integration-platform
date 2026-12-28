import * as vscode from "vscode";
import { Uri } from "vscode";
import { FILE_EXTENSIONS, hasFileExtension } from "./response/file/fileExtensions";

export type EditorViewTypes = {
  chain: string;
  service: string;
  contextService: string;
  mcpService: string;
};

const DEFAULT_EDITOR_VIEW_TYPES: EditorViewTypes = {
  chain: "cip.chainFile.editor",
  service: "cip.serviceFile.editor",
  contextService: "cip.contextServiceFile.editor",
  mcpService: "cip.mcpServiceFile.editor",
};

let editorViewTypes: EditorViewTypes = { ...DEFAULT_EDITOR_VIEW_TYPES };

export function getEditorViewTypeForUri(uri: Uri): string {
  const fileExtensions = FILE_EXTENSIONS;

  if (hasFileExtension(uri, fileExtensions.chain)) {
    return editorViewTypes.chain;
  }
  if (hasFileExtension(uri, fileExtensions.service)) {
    return editorViewTypes.service;
  }
  if (hasFileExtension(uri, fileExtensions.contextService)) {
    return editorViewTypes.contextService;
  }
  if (hasFileExtension(uri, fileExtensions.mcpService)) {
    return editorViewTypes.mcpService;
  }

  throw new Error(`Unable to find an editor for document: ${uri}`);
}

export async function openDocumentInEditor(uri: Uri): Promise<void> {
  const editor = getEditorViewTypeForUri(uri);
  await vscode.commands.executeCommand("vscode.openWith", uri, editor);
}
