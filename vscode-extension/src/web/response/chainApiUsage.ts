import type { BaseEntity, ChainUsage } from "@netcracker/qip-ui";
import * as vscode from "vscode";
import { Uri } from "vscode";
import { fileApi } from "./file/fileApiProvider";
import { FILE_EXTENSIONS, hasFileExtension } from "./file/fileExtensions";
import { projectDirectory } from "./file/serviceFiles";

export interface ChainUsageIndex {
  complete: boolean;
  forGroup(groupId: string): ChainUsage[];
  forVersion(versionId: string): ChainUsage[];
  forOperation(versionId: string, operationId: string): ChainUsage[];
}

interface ScannedChain {
  document: any;
  uri?: Uri;
  root?: Uri;
}

function formatChainLocation(uri?: Uri, root?: Uri): string | undefined {
  if (!uri) {
    return undefined;
  }
  if (root) {
    const rootPrefix = root.path.endsWith("/") ? root.path : `${root.path}/`;
    if (uri.path.startsWith(rootPrefix)) {
      return uri.path.slice(rootPrefix.length);
    }
  }
  return uri.path;
}

async function scanWorkspaceChains(strict: boolean): Promise<{ chains: ScannedChain[]; complete: boolean }> {
  const roots = vscode.workspace.workspaceFolders?.map(({ uri }) => uri) ?? [fileApi.getRootDirectory()];
  const chains: ScannedChain[] = [];
  const seen = new Set<string>();
  let complete = true;
  const onError = strict
    ? undefined
    : (uri: Uri, error: unknown) => {
        complete = false;
        const root = fileApi.getRootDirectory(uri);
        const reason = error instanceof Error ? error.message : String(error);
        console.warn(`API usage scan skipped "${formatChainLocation(uri, root)}". ${reason}`);
      };
  for (const root of roots) {
    try {
      await fileApi.findAndBuildChainsRecursively(
        root,
        (document: any, uri?: Uri) => {
          if (uri) {
            const key = uri.toString();
            if (seen.has(key)) {
              return undefined;
            }
            seen.add(key);
          }
          return { document, uri, root };
        },
        chains,
        onError,
      );
    } catch (error) {
      if (!onError) {
        throw error;
      }
      onError(root, error);
    }
  }
  return { chains, complete };
}

function addChainReference(map: Map<string, ChainUsage[]>, key: string, entity: ChainUsage): void {
  const list = map.get(key);
  if (list) {
    list.push(entity);
  } else {
    map.set(key, [entity]);
  }
}

function* serviceReferences(chain: any, serviceId: string | undefined, location?: string) {
  if (!chain || typeof chain !== "object") {
    throw new Error(
      location
        ? `Chain file "${location}" must contain a YAML object. Fix the file and retry.`
        : "Chain document must be an object",
    );
  }
  const elements = chain.content?.elements;
  if (elements === undefined) {
    return;
  }
  if (!Array.isArray(elements)) {
    throw new Error(
      location
        ? `Chain file "${location}" has an elements field that is not a list. Fix the field and retry.`
        : `Chain "${chain.id ?? ""}" has non-array elements`,
    );
  }
  function* visit(items: any[]): Generator<Record<string, string>> {
    for (const element of items) {
      const children = element?.children;
      if (children !== undefined && !Array.isArray(children)) {
        throw new Error(
          location
            ? `Chain file "${location}" has an element whose children field is not a list. Fix the field and retry.`
            : `Chain "${chain.id ?? ""}" has non-array element children`,
        );
      }
      const props = element?.properties;
      if (props && (!serviceId || !props.integrationSystemId || props.integrationSystemId === serviceId)) {
        yield props;
      }
      if (children) {
        yield* visit(children);
      }
    }
  }
  yield* visit(elements);
}

async function indexChainReferences(
  entry: ScannedChain,
  serviceId: string | undefined,
  byGroup: Map<string, ChainUsage[]>,
  byVersion: Map<string, ChainUsage[]>,
  byOperation: Map<string, ChainUsage[]>,
  resolvesToService: (entry: ScannedChain) => Promise<boolean>,
): Promise<void> {
  const isWrapped = entry !== null && typeof entry === "object" && "document" in entry;
  const chain = isWrapped ? entry.document : entry;
  const location = isWrapped ? formatChainLocation(entry.uri, entry.root) : undefined;
  const groupIds = new Set<string>();
  const versionIds = new Set<string>();
  const operationKeys = new Set<string>();
  for (const props of serviceReferences(chain, serviceId, location)) {
    if (typeof props.integrationSpecificationGroupId === "string") {
      groupIds.add(props.integrationSpecificationGroupId);
    }
    if (typeof props.integrationSpecificationId === "string") {
      versionIds.add(props.integrationSpecificationId);
      if (typeof props.integrationOperationId === "string") {
        operationKeys.add(`${props.integrationSpecificationId}\0${props.integrationOperationId}`);
      }
    }
  }
  if (!(groupIds.size || versionIds.size || operationKeys.size) || !(await resolvesToService(entry))) {
    return;
  }
  const entity: ChainUsage = {
    id: chain.id,
    name: chain.name,
    description: chain.content?.description,
    ...(isWrapped && entry.uri && { filePath: entry.uri.toString() }),
  };
  for (const groupId of groupIds) {
    addChainReference(byGroup, groupId, entity);
  }
  for (const versionId of versionIds) {
    addChainReference(byVersion, versionId, entity);
  }
  for (const operationKey of operationKeys) {
    addChainReference(byOperation, operationKey, entity);
  }
}

function resolveChainService(
  serviceId: string | undefined,
  serviceFile: Uri | undefined,
  onLookupFailure?: (project: Uri, error: unknown) => void,
) {
  const lookups = new Map<string, Promise<boolean>>();
  return async (entry: ScannedChain): Promise<boolean> => {
    if (!serviceId || !serviceFile || !entry.uri || !entry.root) {
      return true;
    }
    const project = projectDirectory(entry.uri, entry.root);
    const lookup = fileApi.findServiceFileInProject;
    if (!lookup) {
      return true;
    }
    const key = project.toString();
    let pending = lookups.get(key);
    if (!pending) {
      pending = lookup(project, serviceId).then((localService) => {
        // A chain without a project-local service can use a service from another workspace folder.
        return (
          !localService ||
          localService.toString() === serviceFile.toString() ||
          (Uri.joinPath(localService, "..").toString() === Uri.joinPath(serviceFile, "..").toString() &&
            !hasFileExtension(serviceFile, FILE_EXTENSIONS.service))
        );
      });
      if (onLookupFailure) {
        pending = pending.catch((error) => {
          onLookupFailure(project, error);
          return false;
        });
      }
      lookups.set(key, pending);
    }
    return pending;
  };
}

export async function scanChainUsage(
  serviceId: string | undefined,
  serviceFile?: Uri,
): Promise<ChainUsageIndex> {
  const scan = await scanWorkspaceChains(false);
  const byGroup = new Map<string, ChainUsage[]>();
  const byVersion = new Map<string, ChainUsage[]>();
  const byOperation = new Map<string, ChainUsage[]>();
  const resolvesToService = resolveChainService(serviceId, serviceFile, (project, error) => {
    scan.complete = false;
    console.warn(`Cannot resolve service ${serviceId} in ${project.path} while indexing API usage.`, error);
  });
  for (const chain of scan.chains) {
    try {
      await indexChainReferences(chain, serviceId, byGroup, byVersion, byOperation, resolvesToService);
    } catch (error) {
      scan.complete = false;
      console.warn("Skipping invalid chain while indexing API usage:", error);
    }
  }
  return {
    complete: scan.complete,
    forGroup: (groupId) => byGroup.get(groupId) ?? [],
    forVersion: (versionId) => byVersion.get(versionId) ?? [],
    forOperation: (versionId, operationId) => byOperation.get(`${versionId}\0${operationId}`) ?? [],
  };
}

export async function findChainsReferencingApi(
  serviceId: string | undefined,
  groupIds: Iterable<string>,
  versionIds: Iterable<string>,
  operationIds: Iterable<string> = [],
  includeService = false,
  serviceFile?: Uri,
): Promise<BaseEntity[]> {
  const groups = new Set(groupIds);
  const versions = new Set(versionIds);
  const operations = new Set(operationIds);
  const { chains } = await scanWorkspaceChains(true);
  const result: BaseEntity[] = [];
  const resolvesToService = resolveChainService(serviceId, serviceFile);
  for (const entry of chains) {
    const chain = entry.document;
    const location = formatChainLocation(entry.uri, entry.root);
    for (const props of serviceReferences(chain, serviceId, location)) {
      if (
        (includeService && props.integrationSystemId === serviceId) ||
        groups.has(props.integrationSpecificationGroupId) ||
        versions.has(props.integrationSpecificationId) ||
        operations.has(props.integrationOperationId)
      ) {
        if (await resolvesToService(entry)) {
          result.push({ id: chain.id, name: chain.name, description: chain.content.description });
        }
        break;
      }
    }
  }
  return result;
}
