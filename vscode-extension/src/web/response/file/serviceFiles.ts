import type { API } from "@netcracker/qip-schemas";
import { workspace as editorWorkspace, FileType, Uri } from "vscode";
import { isScalar, parseDocument } from "yaml";
import { CIP_DOCUMENT_SCHEMA_URLS, getCipDocumentSchemaType } from "../../services/cipSchemas";
import { fileApi } from "./fileApiProvider";
import {
  extractFilename,
  FILE_EXTENSIONS,
  hasFileExtension,
  isChainFile,
  legacyQipExtension,
} from "./fileExtensions";

export interface ServiceDocument {
  id: string;
  name: string;
  $schema?: string;
  parentId?: string;
  description?: string;
  content: Record<string, any>;
}

export interface ServiceFile {
  uri: Uri;
  document: ServiceDocument;
  version?: string;
}

type ApiFile = ServiceFile & {
  document: API & { content: NonNullable<API["content"]> };
};

const apiContentFields = new Set([
  "description", "createdWhen", "modifiedWhen", "createdBy", "modifiedBy",
  "deprecated", "version", "source", "labels", "parentId", "migrations", "specificationType",
  "specificationVersion", "specifications", "operations",
]);

export class InvalidApiContentField extends Error {}

export class ApiDocumentReadError extends Error {
  constructor(uri: Uri, cause: unknown) {
    const detail = cause instanceof Error ? cause.message : String(cause);
    super(`Cannot read API version document "${extractFilename(uri)}". ${detail}`);
  }
}

export function apiFilenameMatches(uri: Uri, modelId: string): boolean {
  const name = extractFilename(uri);
  return [FILE_EXTENSIONS.api, legacyQipExtension(FILE_EXTENSIONS.api), FILE_EXTENSIONS.specification]
    .some((suffix) => name === modelId + suffix);
}

export async function serviceDirectory(
  workspace: Uri,
  serviceId: string,
): Promise<Uri> {
  const services = Uri.joinPath(workspace, "services");
  if (extractFilename(workspace) !== "services") {
    return Uri.joinPath(services, serviceId);
  }
  const entries = await editorWorkspace.fs.readDirectory(workspace);
  const isProject = entries.some(
    ([name, type]) =>
      type === FileType.Directory && (name === "services" || name === "chains"),
  );
  return Uri.joinPath(isProject ? services : workspace, serviceId);
}

export type ServiceType =
  | "EXTERNAL"
  | "INTERNAL"
  | "IMPLEMENTED"
  | "CONTEXT"
  | "MCP"
  | "";

const KNOWN_SERVICE_TYPES = new Set<string>([
  "EXTERNAL",
  "INTERNAL",
  "IMPLEMENTED",
  "CONTEXT",
  "MCP",
]);

export function serviceSchema(serviceType: string): string {
  switch (serviceType) {
    case "INTERNAL":
      return CIP_DOCUMENT_SCHEMA_URLS.INTERNAL_SERVICE;
    case "IMPLEMENTED":
      return CIP_DOCUMENT_SCHEMA_URLS.IMPLEMENTED_SERVICE;
    default:
      return CIP_DOCUMENT_SCHEMA_URLS.EXTERNAL_SERVICE;
  }
}

export function getServiceType(document: ServiceDocument, uri?: Uri): ServiceType {
  const type = getCipDocumentSchemaType(document.$schema ?? "");
  switch (type) {
    case "EXTERNAL_SERVICE":
      return "EXTERNAL";
    case "INTERNAL_SERVICE":
      return "INTERNAL";
    case "IMPLEMENTED_SERVICE":
      return "IMPLEMENTED";
  }
  const rawType = document.content?.integrationSystemType;
  if (typeof rawType === "string") {
    const normalized = rawType.toUpperCase();
    if (KNOWN_SERVICE_TYPES.has(normalized)) {
      return normalized as ServiceType;
    }
  }
  if (uri && hasFileExtension(uri, FILE_EXTENSIONS.contextService)) {
    return "CONTEXT";
  }
  if (uri && hasFileExtension(uri, FILE_EXTENSIONS.mcpService)) {
    return "MCP";
  }
  return "";
}

export function isApiFile(file: ServiceFile): file is ApiFile {
  return (
    getCipDocumentSchemaType(file.document.$schema ?? "") === "API" ||
    hasFileExtension(file.uri, FILE_EXTENSIONS.api)
  );
}

export function apiSources(
  file: ServiceFile,
): Array<{ path: string; root?: boolean }> {
  return isApiFile(file)
    ? (file.document.content?.specifications ?? []).map((source) => ({
        path: resourceRelativePath(source.filePath),
        root: source.isRoot,
      }))
    : (file.document.content?.specificationSources ?? []).map(
        (source: any) => ({
          path: resourceRelativePath(source.fileName),
          root: source.mainSource,
        }),
      );
}

function resourceRelativePath(path: string): string {
  return path?.startsWith("resources/") ? path.slice("resources/".length) : path;
}

export function apiRootSource(sources: ReturnType<typeof apiSources>) {
  return sources.find(({ root }) => root) ?? sources[0];
}

export function resourceUri(file: Uri, relativePath: string): Uri {
  const path = relativePath.split("/");
  if (
    !relativePath ||
    path.some(
      (part) => !part || part === "." || part === ".." || part.includes("\\"),
    )
  ) {
    throw new Error(`Invalid service resource path "${relativePath}"`);
  }
  return Uri.joinPath(file, "..", "resources", ...path);
}

export function groupServiceId(group: ServiceDocument): string | undefined {
  return group.content.parentId ?? group.parentId;
}

export function groupOwnershipError(group: ServiceDocument, serviceId: string): string | undefined {
  const parent = groupServiceId(group);
  if (parent !== serviceId) {
    return `API group "${group.id}" must name service "${serviceId}" in content.parentId.`;
  }
}

export function apiParentMismatch(api: ServiceDocument, groupId: string): string | undefined {
  const parent = groupServiceId(api);
  if (parent !== null && parent !== undefined && parent !== groupId) {
    return `API version "${api.id}" names group "${parent}" in parentId and group "${groupId}" in content.apis. Update the ownership fields so they identify the same group.`;
  }
}

export async function findServiceFileBeside(file: Uri, serviceId: string): Promise<Uri | undefined> {
  const directory = Uri.joinPath(file, "..");
  const isSibling = (candidate: Uri) => Uri.joinPath(candidate, "..").toString() === directory.toString();
  const exactLookup = fileApi.findServiceFileInDirectory;
  if (exactLookup) {
    const candidate = await exactLookup(directory, serviceId);
    return candidate && isSibling(candidate) ? candidate : undefined;
  }
  let lookupError: unknown;
  try {
    const candidate = await fileApi.findFileById(serviceId, FILE_EXTENSIONS.service);
    if (isSibling(candidate)) {
      return candidate;
    }
  } catch (error) {
    lookupError = error;
  }
  const candidate = (await fileApi.findFiles(FILE_EXTENSIONS.service, (document) => document?.id === serviceId, true))
    .find(isSibling);
  if (!candidate && lookupError && !isMissingService(lookupError)) {
    throw lookupError;
  }
  return candidate;
}

export function projectDirectory(file: Uri, root = fileApi.getRootDirectory(file)): Uri {
  const prefix = root.path.replace(/\/$/, "") + "/";
  if (file.scheme !== root.scheme || file.authority !== root.authority || !file.path.startsWith(prefix)) {
    return root;
  }
  const parts = file.path.slice(prefix.length).split("/");
  const marker = isChainFile(file) ? "chains" : "services";
  const index = parts.lastIndexOf(marker, parts.length - 2);
  return index > 0 ? Uri.joinPath(root, ...parts.slice(0, index)) : root;
}

export async function* operationServices(file: Uri, hint?: string): AsyncGenerator<Uri> {
  const project = projectDirectory(file);
  const seen = new Set<string>();
  const localIds = new Set<string>();
  if (hint && fileApi.findServiceFileInProject) {
    const service = await fileApi.findServiceFileInProject(project, hint).catch(() => undefined);
    if (service) {
      seen.add(service.toString());
      localIds.add(hint);
      yield service;
    }
  }
  const roots = editorWorkspace.workspaceFolders?.map(({ uri }) => uri) ?? [];
  const shared: Uri[] = [];
  const projectKey = project.toString();
  for (const root of [project, ...roots.filter((uri) => uri.toString() !== projectKey)]) {
    const services = await fileApi.findFiles(FILE_EXTENSIONS.service, undefined, true, root);
    for (const service of services) {
      const key = service.toString();
      if (seen.has(key)) {
        continue;
      }
      seen.add(key);
      if (projectDirectory(service).toString() === projectKey) {
        yield service;
        const document = await fileApi.parseFile(service).catch(() => undefined);
        if (document?.id) {
          localIds.add(document.id);
        }
      } else {
        shared.push(service);
      }
    }
  }
  for (const service of shared) {
    const document = await fileApi.parseFile(service).catch(() => undefined);
    if (document?.id && !localIds.has(document.id)) {
      yield service;
    }
  }
}

async function groupNamesInDirectory(serviceFile: Uri): Promise<string[]> {
  return fileApi.getServiceSpecificationFiles
    ? (await fileApi.getServiceSpecificationFiles(serviceFile)).groups
    : legacyAdapterNames(serviceFile, "group");
}

export async function readServiceGroups(serviceFile: Uri) {
  return readDocuments(serviceFile, await groupNamesInDirectory(serviceFile), true);
}

export async function readServiceFiles(serviceFile: Uri) {
  const { groups: groupNames, apis: apiNames, services } = fileApi.getServiceSpecificationFiles
    ? await fileApi.getServiceSpecificationFiles(serviceFile)
    : await listSpecificationFiles(serviceFile);
  const [groups, apis] = await Promise.all([
    readDocuments(serviceFile, groupNames, true),
    readDocuments(serviceFile, apiNames, false),
  ]);
  const groupsById = new Map<string, ServiceFile[]>();
  const groupsByApi = new Map<string, ServiceFile[]>();
  for (const group of groups.files) {
    addOwner(groupsById, group.document.id, group);
    for (const id of new Set<string>(group.document.content.apis ?? [])) {
      addOwner(groupsByApi, id, group);
    }
  }
  return {
    serviceFile,
    services,
    groups: groups.files,
    apis: apis.files,
    unreadableGroups: groups.unreadable,
    unreadableApis: apis.unreadable,
    readErrors: new Map([...groups.errors, ...apis.errors]),
    owners: (api: ServiceFile) => isApiFile(api)
      ? groupsByApi.get(api.document.id) ?? []
      : groupsById.get(api.document.content.parentId ?? api.document.parentId ?? "") ?? [],
  };
}

function addOwner(index: Map<string, ServiceFile[]>, id: string, group: ServiceFile): void {
  const owners = index.get(id);
  if (owners) {
    owners.push(group);
  } else {
    index.set(id, [group]);
  }
}

export async function findServiceGroupInDirectory(folder: Uri, groupId: string, systemId: string) {
  const serviceFile = Uri.joinPath(folder, `service${FILE_EXTENSIONS.service}`);
  const extensions = [FILE_EXTENSIONS.apiGroup, legacyQipExtension(FILE_EXTENSIONS.apiGroup),
    FILE_EXTENSIONS.specificationGroup];
  const listed: string[] = await groupNamesInDirectory(serviceFile).catch((error: unknown) => {
    if (!isFileNotFound(error)) {
      throw error;
    }
    return [];
  });
  const names = new Set([...listed, ...extensions.map((extension) => `${groupId}${extension}`)]);
  const groups: ServiceFile[] = [];
  let unreadable: unknown;
  for (const name of names) {
    const uri = Uri.joinPath(folder, name);
    if (Uri.joinPath(uri, "..").toString() !== folder.toString()) {
      continue;
    }
    let document;
    try {
      document = await fileApi.parseFile(uri);
    } catch (error) {
      if (listed.includes(name) && !isFileNotFound(error)) {
        unreadable ??= error;
      }
      continue;
    }
    if (document && (document.content?.parentId ?? document.parentId) === systemId) {
      const group: ServiceFile = { uri, document: { ...document, content: document.content ?? {} } };
      if (document.id === groupId) {
        return { group, groups };
      }
      groups.push(group);
    }
  }
  if (unreadable !== undefined) {
    throw unreadable;
  }
  return { group: undefined, groups };
}

export async function findApiInService(service: Uri, id: string): Promise<ServiceFile | undefined> {
  const scoped = fileApi.getServiceSpecificationFiles;
  const local = scoped ? (await scoped(service)).apis : await fileApi.getSpecificationFiles(service);
  const candidates = new Set(local);
  for (const name of candidates) {
    const api = await readServiceDocument(Uri.joinPath(service, "..", name), "api");
    if (api?.document.id === id) {
      return api;
    }
  }
  if (!scoped) {
    const folder = Uri.joinPath(service, "..");
    const entries = await editorWorkspace.fs.readDirectory(folder);
    const files = entries.filter(([, type]) => (type & FileType.File) !== 0);
    for (const [name] of files) {
      if (!candidates.has(name) && hasFileExtension(name, FILE_EXTENSIONS.api)) {
        const api = await readServiceDocument(Uri.joinPath(folder, name), "api");
        if (api?.document.id === id) {
          return api;
        }
      }
    }
  }
}

async function listSpecificationFiles(serviceFile: Uri): Promise<{ groups: string[]; apis: string[]; services?: string[] }> {
  const [groups, apis] = await Promise.all([
    legacyAdapterNames(serviceFile, "group"),
    legacyAdapterNames(serviceFile, "api"),
  ]);
  return { groups, apis };
}

async function legacyAdapterNames(service: Uri, kind: "group" | "api") {
  const folder = Uri.joinPath(service, "..").toString();
  const group = kind === "group";
  const extension = group ? FILE_EXTENSIONS.apiGroup : FILE_EXTENSIONS.api;
  const [names, current, legacy] = await Promise.all([
    group ? fileApi.getSpecificationGroupFiles(service) : fileApi.getSpecificationFiles(service),
    fileApi.findFiles(extension),
    fileApi.findFiles(legacyQipExtension(extension)),
  ]);
  const siblings = [...current, ...legacy].filter((uri) => Uri.joinPath(uri, "..").toString() === folder);
  return [...new Set([...names, ...siblings.map(extractFilename)])];
}

export async function* serviceOperationFiles(
  service: Uri,
  onUnreadable?: (uri: Uri, error: unknown) => void,
): AsyncGenerator<ServiceFile> {
  const names = fileApi.getServiceSpecificationFiles
    ? (await fileApi.getServiceSpecificationFiles(service)).apis
    : await legacyAdapterNames(service, "api");
  for (const name of names) {
    const uri = Uri.joinPath(service, "..", name);
    const file = await readServiceDocument(uri, "operations", (error) => onUnreadable?.(uri, error));
    if (file) {
      yield file;
    }
  }
}

async function readDocuments(service: Uri, names: string[], group: boolean) {
  const files: ServiceFile[] = [];
  const unreadable: Uri[] = [];
  const errors = new Map<string, unknown>();
  for (const name of names) {
    const uri = Uri.joinPath(service, "..", name);
    const file = await readServiceDocument(uri, group ? "group" : "api",
      (error) => errors.set(uri.toString(), error));
    if (file) {
      files.push(file);
    } else {
      unreadable.push(uri);
    }
  }
  return { files, unreadable, errors };
}

async function readServiceDocument(
  uri: Uri,
  kind: "group" | "api" | "operations",
  onError?: (error: unknown) => void,
): Promise<ServiceFile | undefined> {
  try {
    let source: string | undefined;
    const document = kind === "api"
      ? await fileApi.parseFile(uri, (text) => {
          source = text;
        }, false)
      : await fileApi.parseFile(uri, undefined, false);
    const content = document?.content;
    const links = content?.apis;
    if (
      typeof document?.id !== "string" ||
      (content !== undefined && content !== null && !isObject(content)) ||
      (kind === "group" &&
        links !== undefined &&
        (!Array.isArray(links) || links.some((id) => typeof id !== "string")))
    ) {
      throw new Error(`Invalid service document ${uri.path}`);
    }
    const file = {
      uri,
      document: { ...document, content: content ?? {} },
    };
    if (kind !== "group" && isApiFile(file)) {
      for (const field of Object.keys(file.document.content)) {
        if (!apiContentFields.has(field) && !field.startsWith("x-")) {
          const recovery = field === "operation" || field === "operationList"
            ? 'Use "content.operations" for the operation list.'
            : field === "specificationSources" || field === "specificationList"
              ? 'Use "content.specifications" for the source list.'
              : "Remove the field or use a field defined by the API schema.";
          throw new InvalidApiContentField(
            `Unexpected field "content.${field}" in "${extractFilename(uri)}". ${recovery}`,
          );
        }
      }
      if ("operations" in file.document.content && !Array.isArray(file.document.content.operations)) {
        throw new InvalidApiContentField(
          `Field "content.operations" in "${extractFilename(uri)}" must be a list of operations. Restore the list or use [] for a version without operations.`,
        );
      }
    }
    return kind === "api"
      ? { ...file, version: await readApiVersion(uri, content?.version, source) }
      : file;
  } catch (error) {
    if (onError) {
      onError(error);
    } else if (!isFileNotFound(error)) {
      console.error(`Error reading specification ${kind === "group" ? "group " : ""}file ${extractFilename(uri)}:`, error);
    }
    return undefined;
  }
}

async function readApiVersion(
  uri: Uri,
  version: unknown,
  source?: string,
): Promise<string | undefined> {
  if (typeof version === "number") {
    const yaml = parseDocument(source ?? await fileApi.readFileContent(uri));
    const scalar = yaml.getIn(["content", "version"], true);
    if (isScalar(scalar)) {
      return scalar.source;
    }
  }
  return typeof version === "string" ? version : undefined;
}

export async function findApiFile(
  modelId: string,
  currentFile?: Uri,
): Promise<ServiceFile | undefined> {
  let failure: ApiDocumentReadError | undefined;
  async function findLocal(service: Uri): Promise<ServiceFile | undefined> {
    for await (const api of serviceOperationFiles(service, (uri, error) => {
      if (apiFilenameMatches(uri, modelId) && !isFileNotFound(error)) {
        failure ??= new ApiDocumentReadError(uri, error);
      }
    })) {
      if (api.document.id === modelId) {
        return api;
      }
    }
  }
  if (currentFile && hasFileExtension(currentFile, FILE_EXTENSIONS.service)) {
    const local = await findLocal(currentFile);
    if (failure && !local) {
      throw failure;
    }
    return local;
  }
  if (currentFile && isChainFile(currentFile)) {
    for await (const service of operationServices(currentFile)) {
      const local = await findLocal(service);
      if (local) {
        return local;
      }
    }
    if (failure) {
      throw failure;
    }
    const project = projectDirectory(currentFile);
    const standalone = await fileApi.findFiles(FILE_EXTENSIONS.specification, (doc) => doc?.id === modelId, true, project);
    const match = standalone.find((file) => projectDirectory(file).toString() === project.toString());
    return match && readServiceDocument(match, "operations");
  }
  for (const extension of [
    FILE_EXTENSIONS.api,
    FILE_EXTENSIONS.specification,
  ]) {
    let uri: Uri;
    try {
      uri = await fileApi.findFileById(modelId, extension);
    } catch (error) {
      if (error instanceof ApiDocumentReadError) {
        failure ??= error;
      }
      continue;
    }
    const api = await readServiceDocument(uri, "operations", (error) => {
      if (!isFileNotFound(error)) {
        failure ??= new ApiDocumentReadError(uri, error);
      }
    });
    if (api) {
      return api;
    }
  }
  if (failure) {
    throw failure;
  }
}

export function isObject(value: unknown): value is Record<string, unknown> {
  return value !== null && typeof value === "object" && !Array.isArray(value);
}

export function isMissingService(error: unknown): boolean {
  return isFileNotFound(error) || (error instanceof Error &&
    error.message === `Unable to find file with extension: ${FILE_EXTENSIONS.service}`);
}

export function isFileNotFound(error: unknown): boolean {
  return error instanceof Error && "code" in error && error.code === "FileNotFound";
}

export function requireGroup(groups: ServiceFile[], groupId: string, serviceId: string, groupUri?: Uri) {
  const group = groups.find(({ uri, document }) =>
    document.id === groupId && (!groupUri || uri.toString() === groupUri.toString()));
  if (!group) {
    throw new Error(`API group with id ${groupId} not found`);
  }
  const ownershipError = groupOwnershipError(group.document, serviceId);
  if (ownershipError && (groupUri || groupServiceId(group.document) !== undefined)) {
    throw new Error(ownershipError);
  }
  return group;
}
