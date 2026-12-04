import * as vscode from "vscode";
import { FILE_EXTENSIONS, hasFileExtension } from "./fileExtensions";
import { isApiFile, readServiceFiles } from "./serviceFiles";

const ownershipExtensions = [
  FILE_EXTENSIONS.service,
  FILE_EXTENSIONS.api,
  FILE_EXTENSIONS.apiGroup,
  FILE_EXTENSIONS.specificationGroup,
];

const scanDelayMs = 50;

type PendingScan = { changed: boolean; done: Promise<void> };
type OwnershipProblem = [uri: vscode.Uri, message: string];

export class ApiOwnershipDiagnostics implements vscode.Disposable {
  private readonly collection =
    vscode.languages.createDiagnosticCollection("CIP API");
  private readonly pending = new Map<string, PendingScan>();
  private readonly published = new Map<string, vscode.Uri[]>();
  private disposed = false;

  async initialize(): Promise<void> {
    const services = await vscode.workspace.findFiles(
      `**/*${FILE_EXTENSIONS.service}`,
    );
    await Promise.all(services.map((uri) => this.refresh(uri)));
  }

  async refresh(uri: vscode.Uri): Promise<void> {
    if (
      this.disposed ||
      !ownershipExtensions.some((extension) => hasFileExtension(uri, extension))
    ) {
      return;
    }
    const directory = vscode.Uri.joinPath(uri, "..");
    const key = directory.toString();
    const pending = this.pending.get(key);
    if (pending) {
      pending.changed = true;
      return pending.done;
    }

    const done = this.scanDirectory(uri, directory);
    this.pending.set(key, { changed: false, done });
    return done;
  }

  private async scanDirectory(
    uri: vscode.Uri,
    directory: vscode.Uri,
  ): Promise<void> {
    const key = directory.toString();
    while (true) {
      await new Promise<void>((resolve) => setTimeout(resolve, scanDelayMs));
      const pending = this.pending.get(key);
      if (!pending) {
        return;
      }

      pending.changed = false;
      const problems = await this.collectProblems(uri, directory);
      if (this.disposed) {
        return;
      }
      if (!pending.changed) {
        this.pending.delete(key);
        this.publishProblems(key, problems);
        return;
      }
    }
  }

  private async collectProblems(
    uri: vscode.Uri,
    directory: vscode.Uri,
  ): Promise<OwnershipProblem[]> {
    let files;
    try {
      files = await readServiceFiles(uri);
    } catch (error) {
      if (
        error instanceof vscode.FileSystemError &&
        error.code === "FileNotFound"
      ) {
        return [];
      }
      const reason = error instanceof Error ? error.message : String(error);
      return [
        [
          directory,
          `Cannot check API ownership in ${directory.path}. ${reason}`,
        ],
      ];
    }

    const problems: OwnershipProblem[] = [];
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
        problems.push([api.uri, message]);
      }
    }
    return problems;
  }

  private publishProblems(key: string, problems: OwnershipProblem[]): void {
    for (const previous of this.published.get(key) ?? []) {
      this.collection.delete(previous);
    }
    this.published.delete(key);
    for (const [uri, message] of problems) {
      this.collection.set(uri, [
        new vscode.Diagnostic(
          new vscode.Range(0, 0, 0, 1),
          message,
          vscode.DiagnosticSeverity.Error,
        ),
      ]);
    }
    if (problems.length) {
      this.published.set(
        key,
        problems.map(([uri]) => uri),
      );
    }
  }

  dispose(): void {
    this.disposed = true;
    this.pending.clear();
    this.published.clear();
    this.collection.dispose();
  }
}
