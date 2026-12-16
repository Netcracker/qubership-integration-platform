import * as vscode from "vscode";
import { FILE_EXTENSIONS, extractFilename, hasFileExtension } from "./fileExtensions";
import { apiParentMismatch, groupOwnershipError, InvalidApiContentField, isApiFile, isFileNotFound, readServiceFiles } from "./serviceFiles";
import { fileApi } from "./fileApiProvider";

const ownershipExtensions = [
  FILE_EXTENSIONS.service,
  FILE_EXTENSIONS.api,
  FILE_EXTENSIONS.apiGroup,
  FILE_EXTENSIONS.specificationGroup,
  FILE_EXTENSIONS.specification,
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
    const problems: OwnershipProblem[] = [];
    let files;
    let serviceId: string | undefined;
    try {
      files = await readServiceFiles(uri);
      serviceId = await readSiblingServiceId(directory, problems, files.services);
    } catch (error) {
      if (isFileNotFound(error)) {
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

    for (const api of files.apis.filter(isApiFile)) {
      const owners = files.owners(api);
      const apiId = api.document.id;
      let message: string | undefined;
      if (owners.length > 1) {
        message = `API ${apiId} is assigned to multiple groups: ${owners.map(({ document }) => document.id).join(", ")}.`;
      } else if (owners.length === 0 && files.unreadableGroups.length === 0) {
        message = `API ${apiId} does not belong to a group.`;
      } else if (owners.length === 1) {
        message = apiParentMismatch(api.document, owners[0].document.id);
      }
      if (message) {
        problems.push([api.uri, message]);
      }
    }
    for (const unreadable of files.unreadableGroups) {
      const access = readFailure(files.readErrors.get(unreadable.toString()));
      problems.push([
        unreadable,
        `Cannot check API ownership in "${extractFilename(unreadable)}". ${access ?? "Fix its YAML and make sure content.apis, when present, is a list of API version IDs."}`,
      ]);
    }
    const versions = new Set(files.apis.map(({ document }) => document.id));
    for (const unreadable of files.unreadableApis) {
      const error = files.readErrors.get(unreadable.toString());
      if (error instanceof InvalidApiContentField) {
        problems.push([unreadable, error.message]);
        continue;
      }
      const access = readFailure(error);
      problems.push([unreadable, `Cannot read API version document "${extractFilename(unreadable)}". ${access ?? "Fix the file to check its group ownership."}`]);
    }
    for (const group of files.groups) {
      if (serviceId) {
        const problem = groupOwnershipError(group.document, serviceId);
        if (problem) {
          problems.push([group.uri, problem]);
        }
      }
      for (const id of new Set<string>(group.document.content.apis ?? [])) {
        if (!versions.has(id) && files.unreadableApis.length === 0) {
          problems.push([
            group.uri,
            `API group "${group.document.id}" references missing version "${id}". Restore its API document or remove the reference.`,
          ]);
        }
      }
    }
    return problems;
  }

  private publishProblems(key: string, problems: OwnershipProblem[]): void {
    for (const previous of this.published.get(key) ?? []) {
      this.collection.delete(previous);
    }
    this.published.delete(key);
    const diagnostics = new Map<string, { uri: vscode.Uri; entries: vscode.Diagnostic[] }>();
    for (const [uri, message] of problems) {
      const uriKey = uri.toString();
      const entry = diagnostics.get(uriKey) ?? { uri, entries: [] };
      entry.entries.push(new vscode.Diagnostic(
        new vscode.Range(0, 0, 0, 1),
        message,
        vscode.DiagnosticSeverity.Error,
      ));
      diagnostics.set(uriKey, entry);
    }
    if (diagnostics.size) {
      const uris: vscode.Uri[] = [];
      for (const { uri, entries } of diagnostics.values()) {
        this.collection.set(uri, entries);
        uris.push(uri);
      }
      this.published.set(key, uris);
    }
  }

  dispose(): void {
    this.disposed = true;
    this.pending.clear();
    this.published.clear();
    this.collection.dispose();
  }
}

async function readSiblingServiceId(
  directory: vscode.Uri, problems: OwnershipProblem[], serviceNames?: string[],
): Promise<string | undefined> {
  const candidates = serviceNames ?? (await vscode.workspace.fs.readDirectory(directory))
    .filter(([name, type]) => (type & vscode.FileType.File) !== 0 && hasFileExtension(name, FILE_EXTENSIONS.service))
    .map(([name]) => name);
  if (candidates.length !== 1) {
    return undefined;
  }
  const file = vscode.Uri.joinPath(directory, candidates[0]);
  try {
    const service = await fileApi.parseFile(file, undefined, false);
    return typeof service?.id === "string" ? service.id : undefined;
  } catch (error) {
    if (!isFileNotFound(error)) {
      const reason = readFailure(error) ?? (error instanceof Error ? error.message : String(error));
      problems.push([file, `Cannot check API ownership in "${extractFilename(file)}". ${reason}`]);
    }
    return undefined;
  }
}

function readFailure(error: unknown): string | undefined {
  if (!(error instanceof Error) || !("code" in error)) {
    return undefined;
  }
  switch (error.code) {
    case "NoPermissions": return "The workspace denied read access. Restore read access and retry.";
    case "Unavailable": return "The workspace provider could not read the file. Reconnect it and retry.";
    case "FileNotFound": return "The file disappeared during the scan. Refresh API ownership after restoring it.";
    default: return undefined;
  }
}
