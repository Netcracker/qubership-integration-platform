import { FileApi } from "./fileApi";
import { ExtensionContext, Uri } from "vscode";
import * as vscode from "vscode";
import * as yaml from "yaml";
import * as path from "path";
import { LibraryData } from "@netcracker/qip-ui";
import { CipFileType } from "../serviceApiUtils";
import { FileFilter } from "../fileFilteringUtils";
import { FILE_EXTENSIONS, extractFilename, hasFileExtension, isChainFile } from "./fileExtensions";
import {
  CONF_MODEL_BASE_URL,
  CIP_SCHEMA_URLS,
} from "../../services/cipSchemas";
import { Chain as ChainSchema } from "@netcracker/qip-schemas";
import { ContentParser } from "../../api-services/parsers/ContentParser";
import { ServiceNormalizer } from "../../api-services/ServiceNormalizer";
import { FileCacheService } from "../../services/FileCacheService";
import {
  CHAIN_ROUTES,
  CONTEXT_SERVICE_ROUTES,
  MCP_SERVICE_ROUTES,
  SERVICE_ROUTES,
} from "../apiRouter";
import { apiFilenameMatches, projectDirectory, ApiDocumentReadError, isFileNotFound, serviceDirectory, serviceSchema } from "./serviceFiles";
import { type YamlUpdate, writeMainServiceChanges } from "./writeYamlChanges";
import { extractEntityId } from "../navigationUtils";
const RESOURCES_FOLDER = "resources";

// `FileStat.type` is a bitmask, so a link to a file stats as `File | SymbolicLink`. The
// `FileType.File` comparisons below mask that off; the `FileType.Directory` ones compare strictly
// on purpose. Masking them would make `findAndBuildChainsRecursively` and `collectFiles` descend
// into a linked directory, so a link cycle recurses without bound, and it would turn `deleteFile`
// from deleting the link into reading through it and rejecting the target as not empty.
export class VSCodeFileApi implements FileApi {
  context: ExtensionContext;

  constructor(context: ExtensionContext) {
    this.context = context;
  }

  getRootDirectory(uri?: Uri): Uri {
    const workspaceFolders = vscode.workspace.workspaceFolders;
    if (!workspaceFolders || workspaceFolders.length === 0) {
      throw new Error("No workspace folder is open");
    }
    const folder = uri && vscode.workspace.getWorkspaceFolder(uri);
    return (folder || workspaceFolders[0]).uri;
  }

  async findFileByNavigationPath(path: string): Promise<Uri> {
    const extensions = FILE_EXTENSIONS;
    let extension: string | undefined = undefined;

    for (const regexp of SERVICE_ROUTES) {
      if (regexp.test(path)) {
        extension = extensions.service;
      }
    }

    for (const regexp of CHAIN_ROUTES) {
      if (regexp.test(path)) {
        extension = extensions.chain;
      }
    }

    for (const regexp of CONTEXT_SERVICE_ROUTES) {
      if (regexp.test(path)) {
        extension = extensions.contextService;
      }
    }

    for (const regexp of MCP_SERVICE_ROUTES) {
      if (regexp.test(path)) {
        extension = extensions.mcpService;
      }
    }

    if (!extension) {
      throw new Error(`Invalid navigation path: ${path}`);
    }

    const entityId = extractEntityId(path);

    return await this.findFileById(entityId, extension);
  }

  private isWindowsPath(p: string): boolean {
    return /^[a-zA-Z]:\\/.test(p) || p.includes("\\");
  }

  private resolveParentDirectory(uri: Uri): Uri {
    const p = path.dirname(uri.path);
    if (uri.scheme === "git" && uri.query) {
      const query = JSON.parse(uri.query);
      if (query?.path) {
        const dir = this.isWindowsPath(query.path)
          ? path.win32.dirname(query.path)
          : path.dirname(query.path);
        return uri.with({
          path: p,
          query: JSON.stringify({ ...query, path: dir }),
        });
      }
    }
    return uri.with({ path: p });
  }

  private addToPath(uri: Uri, siffux: string): Uri {
    const p = path.join(uri.path, siffux);
    if (uri.scheme === "git" && uri.query) {
      const query = JSON.parse(uri.query);
      if (query?.path) {
        const pth = this.isWindowsPath(query.path)
          ? path.win32.join(query.path, siffux)
          : path.join(query.path, siffux);
        return uri.with({
          path: p,
          query: JSON.stringify({ ...query, path: pth }),
        });
      }
    }
    return uri.with({ path: p });
  }

  private async getParentDirectoryUri(uri: Uri): Promise<Uri> {
    try {
      const stat = await vscode.workspace.fs.stat(uri);
      if ((stat.type & vscode.FileType.File) !== 0) {
        return this.resolveParentDirectory(uri);
      }
      return uri;
    } catch (_e) {
      return this.resolveParentDirectory(uri);
    }
  }

  private async getFilesByExtensionInDirectory(
    directoryUri: Uri,
    extension: string,
  ): Promise<string[]> {
    const entries = await readDirectory(directoryUri);
    return entries
      .filter(
        ([, type]: [string, number]) => (type & vscode.FileType.File) !== 0,
      )
      .filter(([name]: [string, number]) => hasFileExtension(name, extension))
      .map(([name]: [string, number]) => name);
  }

  private async getMainChainFileUri(baseUri: Uri): Promise<Uri> {
    if (!baseUri) {
      throw Error("No base uri provided");
    }
    let stat;
    try {
      stat = await vscode.workspace.fs.stat(baseUri);
    } catch (err) {
      // A FileSystemError's message is the uri alone, so name the path here and rethrow the error
      // itself: both callers propagate it to the consumer unchanged. The wording covers any `stat`
      // failure, since the code is not read here.
      vscode.window.showErrorMessage(
        `Cannot read the chain file or folder: ${baseUri.fsPath}. Refresh the CIP explorer and open the chain again.`,
      );
      throw err;
    }
    if ((stat.type & vscode.FileType.File) !== 0) {
      return baseUri;
    }
    const extensions = FILE_EXTENSIONS;
    const files = await this.getFilesByExtensionInDirectory(
      baseUri,
      extensions.chain,
    );
    if (files.length !== 1) {
      console.error(
        `Single *${extensions.chain} file not found in the current directory`,
      );
      vscode.window.showWarningMessage(
        `*${extensions.chain} file not found in the current directory`,
      );
      throw Error(
        `Single *${extensions.chain} file not found in the current directory`,
      );
    }
    return vscode.Uri.joinPath(baseUri, files[0]);
  }

  async findAndBuildChainsRecursively<T>(
    folderUri: Uri,
    chainBuilder: (chainContent: any, fileUri?: Uri) => T | undefined,
    result: T[],
    onError?: (fileUri: Uri, error: unknown) => void,
  ): Promise<void> {
    let entries: [string, vscode.FileType][];
    try {
      entries = await readDirectory(folderUri);
    } catch (error) {
      if (!onError) {
        throw error;
      }
      onError(folderUri, error);
      return;
    }

    for (const [name, type] of entries) {
      if ((type & vscode.FileType.File) !== 0 && isChainFile(name)) {
        const fileUri = vscode.Uri.joinPath(folderUri, name);
        let sourceRead = false;
        try {
          const chainYaml = await ContentParser.parseContentFromFile(fileUri, () => { sourceRead = true; });
          sourceRead = false;
          const chain = chainBuilder(chainYaml, fileUri);
          if (chain) {
            result.push(chain);
          }
        } catch (error) {
          if (!onError) {
            if (sourceRead) {
              const root = this.getRootDirectory(fileUri);
              const location = path.posix.relative(root.path, fileUri.path);
              throw new Error(`Chain file "${location}" contains invalid YAML. Fix the file and retry.`);
            }
            throw error;
          }
          onError(fileUri, error);
        }
      } else if (type === vscode.FileType.Directory) {
        const subFolderUri = vscode.Uri.joinPath(folderUri, name);
        await this.findAndBuildChainsRecursively(
          subFolderUri,
          chainBuilder,
          result,
          onError,
        );
      }
    }
  }

  async findFileById(id: string, extension?: string): Promise<Uri> {
    const cacheService = FileCacheService.getInstance();
    const api = extension === FILE_EXTENSIONS.api || extension === FILE_EXTENSIONS.specification;
    let failure: ApiDocumentReadError | undefined;
    const rememberReadFailure = (uri: Uri, error: unknown) => {
      if (api && !isFileNotFound(error)) {
        failure ??= new ApiDocumentReadError(uri, error);
      }
    };

    const cachedUri = cacheService.getFileUri(id, extension);
    if (cachedUri) {
      try {
        await vscode.workspace.fs.stat(cachedUri);
        if (!api || (await this.parseFile(cachedUri))?.id === id) {
          return cachedUri;
        }
      } catch (error) {
        rememberReadFailure(cachedUri, error);
      }
      cacheService.invalidateByUri(cachedUri);
    }

    if (extension) {
      const rootDir = this.getRootDirectory();
      const conventionUri = Uri.joinPath(rootDir, id, `${id}${extension}`);
      try {
        await vscode.workspace.fs.stat(conventionUri);
        const content = await this.parseFile(conventionUri);
        if (content?.id === id) {
          cacheService.setFileUri(id, extension, conventionUri);
          return conventionUri;
        }
      } catch (error) {
        rememberReadFailure(conventionUri, error);
      }

      const result: Uri[] = [];
      await this.collectFiles(rootDir, {
        extension, predicate: (document) => document?.id === id, findFirst: true, skipUnreadable: true,
        onUnreadable: (uri, error) => {
          if (apiFilenameMatches(uri, id)) {
            rememberReadFailure(uri, error);
          }
        },
      }, result);
      const [uri] = result;
      if (!uri) {
        throw failure ?? new Error(`Unable to find file with extension: ${extension}`);
      }
      cacheService.setFileUri(id, extension, uri);
      return uri;
    }

    const extensions = FILE_EXTENSIONS;
    const typesToTry = [
      extensions.mcpService,
      extensions.contextService,
      extensions.service,
      extensions.chain,
      extensions.apiGroup,
      extensions.specificationGroup,
      extensions.api,
      extensions.specification,
    ];

    for (const ext of typesToTry) {
      try {
        const uri = await this.findFile(ext, (fileContent: any) => {
          return fileContent?.id === id;
        }, true);
        cacheService.setFileUri(id, ext, uri);
        return uri;
      } catch (e) {
        continue;
      }
    }

    throw new Error(`File with id ${id} not found with any known extension`);
  }

  async findFile(
    extension: string,
    filterPredicate?: (fileContent: any) => boolean,
    skipUnreadable = false,
  ): Promise<Uri> {
    const result: Uri[] = [];
    const folderUri = this.getRootDirectory();

    await this.collectFiles(
      folderUri,
      { extension, predicate: filterPredicate, findFirst: true, skipUnreadable },
      result,
    );

    if (result.length === 0) {
      throw Error(`Unable to find file with extension: ${extension}`);
    } else {
      return result[0];
    }
  }

  async findFiles(
    extension: string,
    filterPredicate?: (fileContent: any) => boolean,
    skipUnreadable = false,
    folderUri = this.getRootDirectory(),
  ): Promise<Uri[]> {
    const result: Uri[] = [];

    await this.collectFiles(
      folderUri,
      { extension: extension, predicate: filterPredicate, findFirst: false, skipUnreadable },
      result,
    );

    return result;
  }

  private async collectFiles(
    folderUri: Uri,
    fileFilter: FileFilter,
    result: Uri[],
  ): Promise<void> {
    let entries: [string, vscode.FileType][];
    try {
      entries = await readDirectory(folderUri);
    } catch (error) {
      if (fileFilter.skipUnreadable) {
        console.warn(`Skipping unreadable directory ${folderUri.path}:`, error);
        return;
      }
      throw error;
    }

    for (const [name, type] of entries) {
      if (
        (type & vscode.FileType.File) !== 0 &&
        hasFileExtension(name, fileFilter.extension)
      ) {
        const fileUri = vscode.Uri.joinPath(folderUri, name);
        if (fileFilter.acceptFile && !fileFilter.acceptFile(fileUri)) {
          continue;
        }
        if (fileFilter.predicate) {
          let document;
          try {
            document = await this.parseFile(fileUri);
          } catch (error) {
            if (fileFilter.skipUnreadable) {
              fileFilter.onUnreadable?.(fileUri, error);
              continue;
            }
            throw error;
          }
          if (!fileFilter.predicate(document, fileUri)) {
            continue;
          }
        }
        result.push(fileUri);
        if (fileFilter.findFirst) {
          return;
        }
      } else if (type === vscode.FileType.Directory) {
        const subFolderUri = vscode.Uri.joinPath(folderUri, name);
        await this.collectFiles(subFolderUri, fileFilter, result);
        if (fileFilter.findFirst && result.length) {
          return;
        }
      }
    }
  }

  async getMainChain(parameters: any): Promise<ChainSchema> {
    const baseUri = parameters as Uri;
    const fileUri = await this.getMainChainFileUri(baseUri);
    try {
      const parsed = await ContentParser.parseContentFromFile(fileUri);

      if (parsed && parsed.name) {
        return parsed;
      }
      throw Error("Invalid chain file content");
    } catch (e) {
      console.error(
        `Chain file ${fileUri} can't be parsed from CIP Extension API`,
        e,
      );
      throw e;
    }
  }

  private async getFileUri(
    baseUri: Uri,
    propertiesFilename: string,
  ): Promise<Uri> {
    const baseFolder = await this.getParentDirectoryUri(baseUri);
    const fileUri = this.addToPath(baseFolder, propertiesFilename);

    try {
      await vscode.workspace.fs.stat(fileUri);
      return fileUri;
    } catch (error) {
      if (!propertiesFilename.includes(RESOURCES_FOLDER)) {
        return await this.getFileUri(
          baseUri,
          RESOURCES_FOLDER + "/" + propertiesFilename,
        );
      }
      throw error;
    }
  }

  async readFile(parameters: any, propertiesFilename: string): Promise<string> {
    const baseUri = parameters as Uri;
    const fileUri = await this.getFileUri(baseUri, propertiesFilename);

    return await this.readFileContent(fileUri);
  }

  async parseFile(
    fileUri: Uri,
    onSource?: (source: string) => void,
    logErrors = true,
  ): Promise<any> {
    try {
      return await ContentParser.parseContentFromFile(fileUri, onSource);
    } catch (e) {
      if (logErrors && !isFileNotFound(e)) {
        console.error(`Unable to parse file: ${fileUri}`, e);
      }
      throw e;
    }
  }

  async getLibrary(): Promise<LibraryData> {
    const fileUri = vscode.Uri.joinPath(
      this.context.extensionUri,
      "media",
      "library.json",
    );
    const content = await this.readFileContent(fileUri);
    return JSON.parse(content);
  }

  async writePropertyFile(
    parameters: any,
    propertyFilename: string,
    propertyData: string,
  ): Promise<void> {
    const baseUri = parameters as Uri;
    const baseFolder = await this.getParentDirectoryUri(baseUri);
    const bytes = new TextEncoder().encode(propertyData);
    try {
      await this.writeFile(
        vscode.Uri.joinPath(baseFolder, RESOURCES_FOLDER, propertyFilename),
        bytes,
      );
      vscode.window.showInformationMessage("Property file has been updated!");
    } catch (err) {
      vscode.window.showErrorMessage("Failed to write file: " + err);
      throw Error("Failed to write file: " + err);
    }
  }

  async writeMainChain(parameters: any, chainData: ChainSchema): Promise<void> {
    const baseUri = parameters as Uri;
    const bytes = new TextEncoder().encode(yaml.stringify(chainData));
    const fileUri = await this.getMainChainFileUri(baseUri);
    try {
      await this.writeFile(fileUri, bytes);
      FileCacheService.getInstance().invalidateByUri(fileUri);
      vscode.window.showInformationMessage("Chain has been updated!");
    } catch (err) {
      vscode.window.showErrorMessage("Failed to write file: " + err);
      throw Error("Failed to write file: " + err);
    }
  }

  async removeFile(
    mainFolderUri: Uri,
    propertyFilename: string,
  ): Promise<void> {
    const fileUri = await this.getFileUri(mainFolderUri, propertyFilename);
    try {
      await this.deleteFile(fileUri);
    } catch (error) {
      console.error("Error deleting property file", fileUri);
    }

    return;
  }

  // Service-related methods
  async findServiceFileInDirectory(
    directory: Uri,
    id: string,
  ): Promise<Uri | undefined> {
    const { type } = await vscode.workspace.fs.stat(directory);
    if (type !== vscode.FileType.Directory) {
      return undefined;
    }
    const names = await this.getFilesByExtensionInDirectory(directory, FILE_EXTENSIONS.service);
    for (const name of names) {
      const file = Uri.joinPath(directory, name);
      try {
        if ((await this.parseFile(file))?.id === id) {
          return file;
        }
      } catch {
        continue;
      }
    }
  }

  async findServiceFileInProject(project: Uri, id: string): Promise<Uri | undefined> {
    const folder = await serviceDirectory(project, id);
    try {
      const file = await this.findServiceFileInDirectory(folder, id);
      if (file) {
        return file;
      }
    } catch (error) {
      if (!isFileNotFound(error)) {
        throw error;
      }
    }
    const result: Uri[] = [];
    await this.collectFiles(project, {
      extension: FILE_EXTENSIONS.service,
      acceptFile: (file) => projectDirectory(file, project).toString() === project.toString(),
      predicate: (document) => document?.id === id,
      findFirst: true,
      skipUnreadable: false,
    }, result);
    return result[0];
  }

  async getMainService(serviceFileUri: Uri): Promise<any> {
    try {
      const parsed = await ContentParser.parseContentFromFile(serviceFileUri);

      if (parsed && parsed.name) {
        return ServiceNormalizer.normalizeService(parsed);
      }
      throw Error("Invalid service file content");
    } catch (e) {
      console.error(
        `Service file ${serviceFileUri} can't be parsed from CIP Extension API`,
        e,
      );
      throw e;
    }
  }

  async getService(serviceFileUri: Uri, serviceId: string): Promise<any> {
    try {
      const parsed = await ContentParser.parseContentFromFile(serviceFileUri);

      if (parsed && parsed.id === serviceId) {
        return ServiceNormalizer.normalizeService(parsed);
      }
      throw Error("Invalid service file content or service ID mismatch");
    } catch (e) {
      console.error(
        `Service file ${serviceFileUri} can't be parsed from CIP Extension API`,
        e,
      );
      throw e;
    }
  }

  async getContextService(
    serviceFileUri: Uri,
    serviceId: string,
  ): Promise<any> {
    try {
      const parsed = await ContentParser.parseContentFromFile(serviceFileUri);

      if (parsed && parsed.id === serviceId) {
        return parsed;
      }
      throw Error("Invalid service file content or service ID mismatch");
    } catch (e) {
      console.error(
        `Service file ${serviceFileUri} can't be parsed from CIP Extension API`,
        e,
      );
      throw e;
    }
  }

  async getMcpService(serviceFileUri: Uri, serviceId: string): Promise<any> {
    try {
      const parsed = await ContentParser.parseContentFromFile(serviceFileUri);

      if (parsed && parsed.id === serviceId) {
        return parsed;
      }
      throw Error("Invalid service file content or service ID mismatch");
    } catch (e) {
      console.error(
        `Service file ${serviceFileUri} can't be parsed from CIP Extension API`,
        e,
      );
      throw e;
    }
  }

  async writeMainService(serviceFileUri: Uri, update: YamlUpdate): Promise<void> {
    await writeMainServiceChanges(serviceFileUri, update, this);
  }

  async writeServiceFile(fileUri: Uri, serviceData: any): Promise<void> {
    const yamlString = yaml.stringify(serviceData);
    const bytes = new TextEncoder().encode(yamlString);

    try {
      await this.writeFile(fileUri, bytes);
      FileCacheService.getInstance().invalidateByUri(fileUri);
      vscode.window.showInformationMessage("Service has been updated!");
    } catch (err) {
      console.error("writeServiceFile: Error writing file:", err);
      vscode.window.showErrorMessage("Failed to write file: " + err);
      throw Error("Failed to write file: " + err);
    }
  }

  async createServiceDirectory(
    parameters: any,
    serviceId: string,
  ): Promise<Uri> {
    const mainFolderUri = parameters as Uri;
    const serviceFolderUri = vscode.Uri.joinPath(mainFolderUri, serviceId);
    await createDirectory(serviceFolderUri);
    return serviceFolderUri;
  }

  // Directory operations
  async readDirectory(parameters: any): Promise<[string, number][]> {
    const mainFolderUri = parameters as Uri;
    return await readDirectory(mainFolderUri);
  }

  async createDirectory(parameters: any, dirName: string): Promise<void> {
    const mainFolderUri = parameters as Uri;
    const dirUri = vscode.Uri.joinPath(mainFolderUri, dirName);
    await createDirectory(dirUri);
  }

  async createDirectoryByUri(dirUri: Uri): Promise<void> {
    await createDirectory(dirUri);
  }

  // File operations
  async writeFile(fileUri: Uri, data: Uint8Array): Promise<void> {
    const parentDir = await this.getParentDirectoryUri(fileUri);
    await createDirectory(parentDir);
    await vscode.workspace.fs.writeFile(fileUri, data);
  }

  async writeFileAtomically(fileUri: Uri, data: Uint8Array, overwrite = true): Promise<void> {
    const suffix = crypto.getRandomValues(new Uint32Array(4)).join("-");
    const staged = Uri.joinPath(fileUri, "..", `.qip-import-${suffix}.tmp`);
    try {
      await this.writeFile(staged, data);
      await vscode.workspace.fs.rename(staged, fileUri, { overwrite });
    } catch (error) {
      try {
        await vscode.workspace.fs.delete(staged);
      } catch (cleanupError) {
        if (!isFileNotFound(cleanupError)) {
          const reason = error instanceof Error ? error.message : String(error);
          throw new Error(`${reason}. Remove the temporary import file "${staged.path}" before retrying.`);
        }
      }
      throw error;
    }
  }

  async readFileBytes(fileUri: Uri): Promise<Uint8Array> {
    return await vscode.workspace.fs.readFile(fileUri);
  }

  async readFileContent(fileUri: Uri): Promise<string> {
    const bytes = await this.readFileBytes(fileUri);
    return new TextDecoder("utf-8").decode(bytes);
  }

  async validateServiceResource(
    serviceFile: Uri,
    resource: Uri,
    kind: "file" | "directory",
  ): Promise<void> {
    const root = vscode.workspace.getWorkspaceFolder(serviceFile)?.uri;
    const directory = Uri.joinPath(serviceFile, "..", RESOURCES_FOLDER);
    if (!root || !resource.path.startsWith(directory.path + "/") ||
        !resource.path.startsWith(root.path.endsWith("/") ? root.path : root.path + "/") ||
        resource.scheme !== root.scheme || resource.authority !== root.authority) {
      throw new Error(`Resource is outside the service workspace: ${resource.path}`);
    }

    const parts = resource.path.slice(root.path.length).split("/").filter(Boolean);
    let entry = root;
    for (const [index, part] of parts.entries()) {
      entry = Uri.joinPath(entry, part);
      const expected = index === parts.length - 1 && kind === "file"
        ? vscode.FileType.File
        : vscode.FileType.Directory;
      if ((await vscode.workspace.fs.stat(entry)).type !== expected) {
        throw new Error(`Cannot delete service resource ${resource.path}: unexpected file type at ${entry.path}`);
      }
    }
  }

  async deleteFile(fileUri: Uri): Promise<void> {
    const fileStat = await vscode.workspace.fs.stat(fileUri);
    if (fileStat.type === vscode.FileType.Directory) {
      const entries = await vscode.workspace.fs.readDirectory(fileUri);
      if (entries.length === 0) {
        await vscode.workspace.fs.delete(fileUri);
      } else {
        throw new Error(`Directory ${fileUri.fsPath} is not empty`);
      }
    } else {
      await vscode.workspace.fs.delete(fileUri);
    }
    FileCacheService.getInstance().invalidateByUri(fileUri);
  }

  async createEmptyChain(
    createInParentDir: boolean = false,
  ): Promise<{ folderUri: Uri; chainId: string } | null> {
    try {
      const workspaceFolders = vscode.workspace.workspaceFolders;
      if (!workspaceFolders) {
        vscode.window.showErrorMessage("Open a workspace folder first");
        return null;
      }
      const arg = await vscode.window.showInputBox({
        prompt: "Enter new chain name",
      });

      let folderUri = workspaceFolders[0].uri;
      const chainId = crypto.randomUUID();
      const chainName = arg || "New Chain";
      if (createInParentDir) {
        folderUri = vscode.Uri.joinPath(folderUri, "..");
      }
      folderUri = vscode.Uri.joinPath(folderUri, chainId);

      await createDirectory(folderUri);

      const chainFileUri = vscode.Uri.joinPath(
        folderUri,
        `${chainId}${FILE_EXTENSIONS.chain}`,
      );
      const chain = {
        $schema: CIP_SCHEMA_URLS.CHAIN,
        id: chainId,
        name: chainName,
        content: {},
      };
      const bytes = new TextEncoder().encode(yaml.stringify(chain));

      await this.writeFile(chainFileUri, bytes);
      vscode.window.showInformationMessage(
        `Chain "${chainName}" created with id ${chainId}`,
      );
      return { folderUri, chainId };
    } catch (err) {
      vscode.window.showErrorMessage(`Failed: ${err}`);
      return null;
    }
  }

  async createEmptyService(): Promise<{
    folderUri: Uri;
    fileName: string;
    serviceId: string;
  } | null> {
    try {
      const workspaceFolders = vscode.workspace.workspaceFolders;
      if (!workspaceFolders) {
        vscode.window.showErrorMessage("Open a workspace folder first");
        return null;
      }

      const serviceName = await vscode.window.showInputBox({
        prompt: "Enter new service name",
        placeHolder: "My Service",
        validateInput: (value: string) => {
          if (!value || value.trim().length === 0) {
            return "Service name cannot be empty";
          }
          if (value.trim().length > 128) {
            return "Service name cannot be longer than 128 characters";
          }
          return null;
        },
      });

      if (!serviceName) {
        return null;
      }

      const serviceType = await vscode.window.showQuickPick(
        [
          {
            label: "External",
            value: "EXTERNAL",
            description: "External service",
          },
          {
            label: "Internal",
            value: "INTERNAL",
            description: "Internal service",
          },
          {
            label: "Implemented",
            value: "IMPLEMENTED",
            description: "Implemented service",
          },
          {
            label: "Context",
            value: "CONTEXT",
            description: "Context service",
          },
          {
            label: "MCP",
            value: "MCP",
            description: "MCP service",
          },
        ],
        {
          placeHolder: "Select service type",
          canPickMany: false,
        },
      );

      if (!serviceType) {
        return null;
      }

      const identifier =
        serviceType.value === "MCP"
          ? await vscode.window.showInputBox({
              prompt: "Enter MCP service identifier",
              placeHolder: "myService",
              validateInput: (value: string) => {
                if (!value || value.trim().length === 0) {
                  return "MCP service identifier cannot be empty";
                }
                if (value.trim().length > 128) {
                  return "MCP service identifier cannot be longer than 128 characters";
                }
                return null;
              },
            })
          : "";

      const serviceDescription = await vscode.window.showInputBox({
        prompt: "Enter service description (optional)",
        placeHolder: "Description of the service",
        validateInput: (value: string) => {
          if (value && value.trim().length > 512) {
            return "Description cannot be longer than 512 characters";
          }
          return null;
        },
      });

      const serviceId = crypto.randomUUID();

      let service: Record<string, unknown>;
      if (serviceType.value === "CONTEXT") {
        service = {
          $schema: `${CONF_MODEL_BASE_URL}context-service`,
          id: serviceId,
          name: serviceName.trim(),
          content: {
            description: serviceDescription?.trim() || "",
          },
        };
      } else if (serviceType.value === "MCP") {
        service = {
          $schema: `${CONF_MODEL_BASE_URL}mcp-service`,
          id: serviceId,
          name: serviceName.trim(),
          content: {
            identifier: identifier?.trim() || "",
            instructions: "",
            description: serviceDescription?.trim() || "",
          },
        };
      } else {
        service = {
          $schema: serviceSchema(serviceType.value),
          id: serviceId,
          name: serviceName.trim(),
          content: {
            description: serviceDescription?.trim() || "",
            activeEnvironmentId: "",
            extendedProtocol: "",
            specification: "",
            environments: [],
            labels: [],
          },
        };
      }

      const extension =
        serviceType.value === "CONTEXT"
          ? FILE_EXTENSIONS.contextService
          : serviceType.value === "MCP"
            ? FILE_EXTENSIONS.mcpService
            : FILE_EXTENSIONS.service;

      // Create service file (folder will be created automatically)
      const serviceFolderUri = await serviceDirectory(workspaceFolders[0].uri, serviceId);
      const fileName = `${serviceId}${extension}`;
      const serviceFileUri = vscode.Uri.joinPath(serviceFolderUri, fileName);
      await this.writeServiceFile(serviceFileUri, service);

      vscode.window.showInformationMessage(
        `Service "${serviceName}" created successfully with type ${serviceType.label} in folder ${serviceId}`,
      );
      return { folderUri: serviceFolderUri, fileName, serviceId };
    } catch (err) {
      vscode.window.showErrorMessage(`Failed to create service: ${err}`);
      return null;
    }
  }

  async getFileType(fileUri: Uri): Promise<string> {
    try {
      const stat = await vscode.workspace.fs.stat(fileUri);
      const extensions = FILE_EXTENSIONS;

      if ((stat.type & vscode.FileType.File) !== 0) {
        const name = extractFilename(fileUri);
        if (hasFileExtension(name, extensions.mcpService)) {
          return CipFileType.MCP_SERVICE;
        }
        if (hasFileExtension(name, extensions.contextService)) {
          return CipFileType.CONTEXT_SERVICE;
        }
        if ((hasFileExtension(name, extensions.specificationGroup) || hasFileExtension(name, extensions.apiGroup))) {
          return CipFileType.SPECIFICATION_GROUP;
        }
        if ((hasFileExtension(name, extensions.specification) || hasFileExtension(name, extensions.api))) {
          return CipFileType.SPECIFICATION;
        }
        if (hasFileExtension(name, extensions.service)) {
          return CipFileType.SERVICE;
        }
        if (isChainFile(name)) {
          return CipFileType.CHAIN;
        }
        return CipFileType.UNKNOWN;
      }

      // Directory: infer by contents
      const entries = await this.readDirectoryInternal(fileUri);
      const hasChainFile = this.hasFileWithExtension(entries, extensions.chain);
      const hasServiceFile = this.hasFileWithExtension(
        entries,
        extensions.service,
      );

      if (hasServiceFile) {
        return CipFileType.SERVICE;
      }
      if (hasChainFile) {
        return CipFileType.CHAIN;
      }
      if (this.hasFileWithExtension(entries, extensions.mcpService)) {
        return CipFileType.MCP_SERVICE;
      }
      if (this.hasFileWithExtension(entries, extensions.contextService)) {
        return CipFileType.CONTEXT_SERVICE;
      }
      return CipFileType.FOLDER;
    } catch (e) {
      return CipFileType.UNKNOWN;
    }
  }

  async getFileCreatedWhen(fileUri: Uri): Promise<number> {
    const fileStat = await vscode.workspace.fs.stat(fileUri);
    return fileStat.ctime;
  }

  async getDirectoriesToRemove(fileUri: Uri): Promise<Uri[]> {
    const fileType = await this.getFileType(fileUri);
    const cipFileType = fileType as unknown as CipFileType;
    if (
      cipFileType === CipFileType.CHAIN ||
      cipFileType === CipFileType.SERVICE ||
      cipFileType === CipFileType.CONTEXT_SERVICE ||
      cipFileType === CipFileType.MCP_SERVICE
    ) {
      const directory = await this.getParentDirectoryUri(fileUri);
      const haveResourceFolder =
        cipFileType === CipFileType.CHAIN ||
        cipFileType === CipFileType.SERVICE;
      return directory.fsPath === this.getRootDirectory(fileUri).fsPath
        ? []
        : [
            ...(haveResourceFolder
              ? [vscode.Uri.joinPath(directory, RESOURCES_FOLDER)]
              : []),
            directory,
          ];
    }
    return [];
  }

  private hasFileWithExtension(entries: [string, number][], extension: string) {
    return entries.some(([name]: [string, number]) => hasFileExtension(name, extension));
  }

  private async readDirectoryInternal(
    mainFolderUri: Uri,
  ): Promise<[string, number][]> {
    return await readDirectory(mainFolderUri);
  }

  async getServiceSpecificationFiles(serviceFileUri: Uri) {
    const serviceFolderUri = await this.getParentDirectoryUri(serviceFileUri);
    const entries = await readDirectory(serviceFolderUri);
    const files = entries.filter(([, type]) => (type & vscode.FileType.File) !== 0);
    const namesFor = (extension: string) =>
      files.filter(([name]) => hasFileExtension(name, extension)).map(([name]) => name);
    const { specificationGroup, apiGroup, specification, api } = FILE_EXTENSIONS;
    return {
      groups: [...namesFor(specificationGroup), ...namesFor(apiGroup)],
      apis: [...namesFor(specification), ...namesFor(api)],
      services: namesFor(FILE_EXTENSIONS.service),
    };
  }

  async getSpecificationGroupFiles(serviceFileUri: Uri): Promise<string[]> {
    return (await this.getServiceSpecificationFiles(serviceFileUri)).groups;
  }

  async getSpecificationFiles(serviceFileUri: Uri): Promise<string[]> {
    return (await this.getServiceSpecificationFiles(serviceFileUri)).apis;
  }

  async getSpecApiFiles(): Promise<Uri[]> {
    return await this.findFiles(".api.yaml");
  }
}

export async function readDirectory(
  mainFolderUri: Uri,
): Promise<[string, number][]> {
  return await vscode.workspace.fs.readDirectory(mainFolderUri);
}

export async function createDirectory(dirUri: Uri): Promise<void> {
  return await vscode.workspace.fs.createDirectory(dirUri);
}
