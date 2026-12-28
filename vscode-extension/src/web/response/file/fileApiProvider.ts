import { Chain as ChainSchema } from "@netcracker/qip-schemas";
import { LibraryData } from "@netcracker/qip-ui";
import { Uri } from "vscode";
import { FileApi } from "./fileApi";
import { createWriteQueue } from "./writeQueue";
import { copyYamlValue, type YamlUpdate } from "./writeYamlChanges";

const queueServiceWrite = createWriteQueue();

let current: FileApi = {
  getRootDirectory: () => {
    throw new Error("FileApi not configured");
  },
  getMainChain: async () => {
    throw new Error("FileApi not configured");
  },
  findFileByNavigationPath: async () => {
    throw new Error("FileApi not configured");
  },
  findFileById: async () => {
    throw new Error("FileApi not configured");
  },
  findFile: async () => {
    throw new Error("FileApi not configured");
  },
  findFiles: async () => {
    throw new Error("FileApi not configured");
  },
  findAndBuildChainsRecursively: async () => {
    throw new Error("FileApi not configured");
  },
  readFile: async () => {
    throw new Error("FileApi not configured");
  },
  parseFile: async () => {
    throw new Error("FileApi not configured");
  },
  getLibrary: function (): Promise<LibraryData> {
    throw new Error("Function not implemented.");
  },
  writePropertyFile: async () => {
    throw new Error("FileApi not configured");
  },
  writeMainChain: async () => {
    throw new Error("FileApi not configured");
  },
  removeFile: async () => {
    throw new Error("FileApi not configured");
  },
  // Service-related methods
  getMainService: async () => {
    throw new Error("FileApi not configured");
  },
  getService: async () => {
    throw new Error("FileApi not configured");
  },
  getContextService: async () => {
    throw new Error("FileApi not configured");
  },
  getMcpService: async () => {
    throw new Error("FileApi not configured");
  },
  writeMainService: async () => {
    throw new Error("FileApi not configured");
  },
  writeServiceFile: async () => {
    throw new Error("FileApi not configured");
  },
  // File operations
  writeFile: async () => {
    throw new Error("FileApi not configured");
  },
  readFileContent: async () => {
    throw new Error("FileApi not configured");
  },
  deleteFile: async () => {
    throw new Error("FileApi not configured");
  },
  getFileType: async () => {
    throw new Error("FileApi not configured");
  },
  getFileCreatedWhen: async () => {
    throw new Error("FileApi not configured");
  },
  getSpecificationGroupFiles: async () => {
    throw new Error("FileApi not configured");
  },
  getSpecificationFiles: async () => {
    throw new Error("FileApi not configured");
  },
  getSpecApiFiles: async () => {
    throw new Error("FileApi not configured");
  },
  getDirectoriesToRemove: function (fileUri: Uri): Promise<Uri[]> {
    throw new Error("FileApi not configured");
  }
};

export function setFileApi(api: FileApi) {
  current = api;
}

// Delegating facade so existing imports can keep using `fileApi`
export function getFileByteReader(): FileApi["readFileBytes"] {
  return current.readFileBytes?.bind(current);
}

type AtomicFileWriter = (uri: Uri, bytes: Uint8Array, overwrite?: boolean) => Promise<void>;

export function getAtomicFileWriter(): AtomicFileWriter | undefined {
  const adapter = current as FileApi & { writeFileAtomically?: AtomicFileWriter };
  return adapter.writeFileAtomically?.bind(adapter);
}

export const fileApi = {
  getRootDirectory: (uri?: Uri) => current.getRootDirectory(uri),
  getMainChain: async (parameters: any): Promise<ChainSchema> =>
    current.getMainChain(parameters),
  findFileByNavigationPath: async (path: string): Promise<Uri> =>
    current.findFileByNavigationPath(path),
  findFileById: async (id: string, extension?: string): Promise<Uri> =>
    current.findFileById(id, extension),
  findFile: async (
    extension: string,
    filterPredicate?: (fileContent: any) => boolean,
  ): Promise<Uri> => current.findFile(extension, filterPredicate),
  findFiles: async (
    extension: string,
    filterPredicate?: (fileContent: any) => boolean,
    skipUnreadable?: boolean,
    root?: Uri,
  ): Promise<Uri[]> => current.findFiles(extension, filterPredicate, skipUnreadable, root),
  findAndBuildChainsRecursively: async <T>(
    folderUri: Uri,
    chainBuilder: (chainContent: any, fileUri?: Uri) => T | undefined,
    result: T[],
    onError?: (fileUri: Uri, error: unknown) => void,
  ): Promise<void> =>
    current.findAndBuildChainsRecursively(folderUri, chainBuilder, result, onError),
  readFile: async (
    parameters: any,
    propertyFilename: string,
  ): Promise<string> => current.readFile(parameters, propertyFilename),
  parseFile: async (...args: Parameters<FileApi["parseFile"]>): Promise<any> =>
    current.parseFile(...args),
  getLibrary: async (): Promise<LibraryData> => current.getLibrary(),
  writePropertyFile: async (
    parameters: any,
    propertyFilename: string,
    propertyData: string,
  ): Promise<void> =>
    current.writePropertyFile(parameters, propertyFilename, propertyData),
  writeMainChain: async (parameters: any, chainData: any): Promise<void> =>
    current.writeMainChain(parameters, chainData),
  removeFile: async (mainFolderUri, propertyFilename: string): Promise<void> =>
    current.removeFile(mainFolderUri, propertyFilename),
  // Service-related methods
  get findServiceFileInDirectory() {
    return current.findServiceFileInDirectory?.bind(current);
  },
  get findServiceFileInProject() {
    return current.findServiceFileInProject?.bind(current);
  },
  getMainService: async (serviceFileUri: Uri): Promise<any> =>
    current.getMainService(serviceFileUri),
  getService: async (serviceFileUri: Uri, serviceId: string): Promise<any> =>
    current.getService(serviceFileUri, serviceId),
  getContextService: async (
    serviceFileUri: Uri,
    serviceId: string,
  ): Promise<any> => current.getContextService(serviceFileUri, serviceId),
  getMcpService: async (serviceFileUri: Uri, serviceId: string): Promise<any> =>
    current.getMcpService(serviceFileUri, serviceId),
  writeMainService: async (
    serviceFileUri: Uri,
    update: YamlUpdate,
  ): Promise<void> => {
    const adapter = current;
    await queueServiceWrite(serviceFileUri, async () => {
      let document = update;
      if (typeof update === "function") {
        document = copyYamlValue(await adapter.parseFile(serviceFileUri));
        update(document);
      }
      await adapter.writeMainService(serviceFileUri, document);
    });
  },
  writeServiceFile: async (fileUri: Uri, serviceData: any): Promise<void> =>
    current.writeServiceFile(fileUri, serviceData),
  getSpecificationGroupFiles: async (serviceFileUri: Uri): Promise<string[]> =>
    current.getSpecificationGroupFiles(serviceFileUri),
  getSpecificationFiles: async (serviceFileUri: Uri): Promise<string[]> =>
    current.getSpecificationFiles(serviceFileUri),
  get getServiceSpecificationFiles() {
    return current.getServiceSpecificationFiles?.bind(current);
  },
  // File operations
  writeFile: async (fileUri: Uri, data: Uint8Array): Promise<void> =>
    current.writeFile(fileUri, data),
  readFileContent: async (fileUri: Uri): Promise<string> =>
    current.readFileContent(fileUri),
  readFileBytes: async (fileUri: Uri): Promise<Uint8Array> => {
    const adapter = current;
    return adapter.readFileBytes
      ? await adapter.readFileBytes(fileUri)
      : new TextEncoder().encode(await adapter.readFileContent(fileUri));
  },
  deleteFile: async (fileUri: Uri): Promise<void> =>
    current.deleteFile(fileUri),
  get validateServiceResource() {
    return current.validateServiceResource?.bind(current);
  },
  getFileType: async (fileUri: Uri): Promise<string> =>
    current.getFileType(fileUri),
  getFileCreatedWhen: async (fileUri: Uri): Promise<number> =>
    current.getFileCreatedWhen(fileUri),
  getSpecApiFiles: async () => current.getSpecApiFiles(),
  getDirectoriesToRemove: async (fileUri: Uri): Promise<Uri[]> =>
    current.getDirectoriesToRemove(fileUri),
} satisfies FileApi;
