import { Uri } from "vscode";
import { Chain, LibraryData } from "@netcracker/qip-ui";
import { Chain as ChainSchema } from "@netcracker/qip-schemas";

export interface FileApi {
  /** Returns the workspace folder that contains `uri`, or the first workspace folder when `uri` is omitted or lies outside every folder. */
  getRootDirectory(uri?: Uri): Uri;

  getMainChain(parameters: any): Promise<ChainSchema>;

  findFileByNavigationPath(navigatePath: string): Promise<Uri>;

  findFileById(id: string, extension?: string): Promise<Uri>;

  findFile(
    extension: string,
    filterPredicate?: (fileContent: any) => boolean,
  ): Promise<Uri>;

  findFiles(
    extension: string,
    filterPredicate?: (fileContent: any) => boolean,
    skipUnreadable?: boolean,
    root?: Uri,
  ): Promise<Uri[]>;

  /**
   * Builds results from saved chains under the folder. Pass the discovered file URI to
   * `chainBuilder` when available. With `onError`, report each unreadable file or folder
   * and continue the scan. Without it, reject on the first failure.
   */
  findAndBuildChainsRecursively<T>(
    folderUri: Uri,
    chainBuilder: (chainContent: any, fileUri?: Uri) => T | undefined,
    result: T[],
    onError?: (fileUri: Uri, error: unknown) => void,
  ): Promise<void>;

  readFile(parameters: any, propertyFilename: string): Promise<string>;

  /** Parse a file. Adapters can pass the text used for parsing to `onSource`. */
  parseFile(fileUri: Uri, onSource?: (source: string) => void, logErrors?: boolean): Promise<any>;

  getLibrary(): Promise<LibraryData>;

  writePropertyFile(
    parameters: any,
    propertyFilename: string,
    propertyData: string,
  ): Promise<void>;

  writeMainChain(parameters: any, chainData: any): Promise<void>;

  removeFile(mainFolderUri: Uri, propertyFilename: string): Promise<void>;

  // Service-related methods
  /**
   * Finds a service document directly in the requested directory.
   * Returns undefined when no file in that directory has the requested ID.
   */
  findServiceFileInDirectory?(directory: Uri, id: string): Promise<Uri | undefined>;

  /**
   * Finds a service by ID in this project, excluding nested projects.
   * Return undefined if only a nested project contains the service.
   * Reject the promise if a read error prevents the lookup.
   */
  findServiceFileInProject?(project: Uri, id: string): Promise<Uri | undefined>;

  getMainService(serviceFileUri: Uri): Promise<any>;

  getService(serviceFileUri: Uri, serviceId: string): Promise<any>;

  getContextService(serviceFileUri: Uri, serviceId: string): Promise<any>;

  getMcpService(serviceFileUri: Uri, serviceId: string): Promise<any>;

  writeMainService(serviceFileUri: Uri, serviceData: any): Promise<void>;

  writeServiceFile(fileUri: Uri, serviceData: any): Promise<void>;

  getSpecificationGroupFiles(serviceFileUri: Uri): Promise<string[]>;

  getSpecificationFiles(serviceFileUri: Uri): Promise<string[]>;

  getServiceSpecificationFiles?(serviceFileUri: Uri): Promise<{
    groups: string[];
    apis: string[];
    services?: string[];
  }>;

  // File operations
  writeFile(fileUri: Uri, data: Uint8Array): Promise<void>;

  readFileContent(fileUri: Uri): Promise<string>;

  /**
   * Reads original file bytes. Implement this method to open non-UTF-8 WSDL and XSD files
   * and to restore unshared sources if an API version or group deletion fails.
   * Fully historical group and service deletions can proceed directly when an adapter omits this method.
   */
  readFileBytes?(fileUri: Uri): Promise<Uint8Array>;

  deleteFile(fileUri: Uri): Promise<void>;

  validateServiceResource?(serviceFile: Uri, resource: Uri, kind: "file" | "directory"): Promise<void>;

  getFileType(fileUri: Uri): Promise<string>;

  getFileCreatedWhen(fileUri: Uri): Promise<number>;

  getSpecApiFiles(): Promise<Uri[]>;

  getDirectoriesToRemove(fileUri: Uri): Promise<Uri[]>;
}
