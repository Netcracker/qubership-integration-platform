import * as vscode from "vscode";
import { FILE_EXTENSIONS, hasFileExtension } from "./fileExtensions";
import { isApiFile, readServiceFiles } from "./serviceFiles";

const ownershipExtensions = [
  FILE_EXTENSIONS.service,
  FILE_EXTENSIONS.api,
  FILE_EXTENSIONS.apiGroup,
  FILE_EXTENSIONS.specificationGroup,
];

export class ApiOwnershipDiagnostics implements vscode.Disposable {
  private readonly collection =
    vscode.languages.createDiagnosticCollection("CIP API");
  private readonly pending = new Map<string, object>();
  private readonly published = new Map<string, vscode.Uri[]>();

  async initialize(): Promise<void> {
    const services = await vscode.workspace.findFiles(
      `**/*${FILE_EXTENSIONS.service}`,
    );
    await Promise.all(services.map((uri) => this.refresh(uri)));
  }

  async refresh(uri: vscode.Uri): Promise<void> {
    if (
      !ownershipExtensions.some((extension) => hasFileExtension(uri, extension))
    ) {
      return;
    }
    const directory = vscode.Uri.joinPath(uri, "..").toString();
    const revision = {};
    this.pending.set(directory, revision);
    const files = await readServiceFiles(uri).catch(() => undefined);
    if (this.pending.get(directory) !== revision) {
      return;
    }

    this.pending.delete(directory);
    for (const previous of this.published.get(directory) ?? []) {
      this.collection.delete(previous);
    }
    this.published.delete(directory);
    if (!files) {
      return;
    }

    const published = [];
    for (const api of files.apis.filter(isApiFile)) {
      const owners = files.owners(api);
      const apiId = api.document.id;
      const message =
        owners.length > 1
          ? `API ${apiId} is assigned to multiple groups: ${owners.map(({ document }) => document.id).join(", ")}.`
          : owners.length === 0 && files.unreadableGroups.length === 0
            ? `API ${apiId} does not belong to a group.`
            : undefined;
      if (message) {
        this.collection.set(api.uri, [
          new vscode.Diagnostic(
            new vscode.Range(0, 0, 0, 1),
            message,
            vscode.DiagnosticSeverity.Error,
          ),
        ]);
        published.push(api.uri);
      }
    }
    if (published.length) {
      this.published.set(directory, published);
    }
  }

  dispose(): void {
    this.pending.clear();
    this.published.clear();
    this.collection.dispose();
  }
}
