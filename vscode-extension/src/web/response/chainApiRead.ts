import {
  Chain,
  Dependency,
  Element,
  EntityLabel,
  ExportImagesTarget,
  LibraryData,
  LibraryElement,
  MaskedField,
  MaskedFields,
} from "@netcracker/qip-ui";
import {
  Chain as ChainSchema,
  Element as ElementSchema,
} from "@netcracker/qip-schemas";
import { Uri, workspace } from "vscode";
import {
  ChainCommitRequestAction,
  findElementById,
  getParsedElementChildren,
} from "./chainApiUtils";
import { fileApi } from "./file";
import { FILE_EXTENSIONS, isChainFile } from "./file/fileExtensions";
import { projectDirectory } from "./file/serviceFiles";
import { sanitizeExportOutputName } from "../exportImageUtils";

export async function listChainExportTargets(): Promise<ExportImagesTarget[]> {
  const extensions = FILE_EXTENSIONS;
  const files = await fileApi.findFiles(extensions.chain);

  const parsed = await Promise.all(
    files.map(async (fileUri): Promise<ExportImagesTarget | null> => {
      const chain = (await fileApi.parseFile(fileUri)) as
        | ChainSchema
        | undefined;
      const chainId = typeof chain?.id === "string" ? chain.id : undefined;
      if (!chainId) {
        return null;
      }
      return {
        chainId,
        filePath: fileUri.toString(),
        outputName: sanitizeExportOutputName(chainId),
      };
    }),
  );

  const targets = parsed.filter((target) => target !== null);

  return targets.sort((left, right) =>
    (left.outputName ?? left.chainId).localeCompare(
      right.outputName ?? right.chainId,
    ),
  );
}

export async function getCurrentChainId(fileUri: Uri): Promise<string> {
  const chain = await getMainChain(fileUri);
  console.log("getCurrentChainId", chain.id);
  return chain.id;
}

export async function getMainChain(fileUri: Uri): Promise<ChainSchema> {
  return await fileApi.getMainChain(fileUri);
}

export async function getChainFileUri(chainId: string, fileUri?: Uri): Promise<Uri> {
  if (fileUri) {
    if (isChainFile(fileUri)) {
      try {
        if ((await fileApi.parseFile(fileUri))?.id === chainId) {
          return fileUri;
        }
      } catch {
        // A displayed caller can move while the API Groups table is open.
      }

      const workspaceRoot = fileApi.getRootDirectory(fileUri);
      const rootPrefix = workspaceRoot.path.replace(/\/$/, "") + "/";
      if (fileUri.scheme === workspaceRoot.scheme && fileUri.authority === workspaceRoot.authority
          && fileUri.path.startsWith(rootPrefix)) {
        const chains = fileUri.path.lastIndexOf("/chains/");
        const root = chains >= rootPrefix.length - 1
          ? workspaceRoot.with({ path: fileUri.path.slice(0, chains + "/chains".length) })
          : workspaceRoot;
        const matches: Uri[] = [];
        let complete = true;
        await fileApi.findAndBuildChainsRecursively(
          root,
          (document, uri) => document?.id === chainId && uri
            && projectDirectory(uri).toString() === projectDirectory(fileUri).toString() ? uri : undefined,
          matches,
          () => { complete = false; },
        );
        if (complete && matches.length === 1) {
          return matches[0];
        }
      }
    }
    throw new Error(`Cannot find the selected caller "${chainId}" at its current location.`);
  }

  try {
    return await fileApi.findFileById(chainId, FILE_EXTENSIONS.chain);
  } catch (error) {
    const roots = workspace.workspaceFolders?.map(({ uri }) => uri) ?? [fileApi.getRootDirectory()];
    for (const root of roots) {
      const matches: Uri[] = [];
      await fileApi.findAndBuildChainsRecursively(
        root,
        (chain, uri) => chain?.id === chainId ? uri : undefined,
        matches,
        () => { },
      );
      if (matches.length > 0) {
        return matches[0];
      }
    }
    throw error;
  }
}

export async function getLibrary(): Promise<LibraryData> {
  return fileApi.getLibrary();
}

export async function getLibraryElementByType(
  type: string,
): Promise<LibraryElement> {
  const result = findLibraryElementByType(await fileApi.getLibrary(), type);
  if (result === null) {
    throw Error(`Library element not found: ${type}`);
  }
  return result;
}

function findLibraryElementByType(
  partialLibraryData: any,
  type: string,
): LibraryElement | null {
  if (typeof partialLibraryData !== "object" || partialLibraryData === null) {
    return null;
  }
  for (const key of Object.keys(partialLibraryData)) {
    let value = partialLibraryData[key];
    if (key === "childElements" && typeof value === "object") {
      value = Object.values(value);
    }
    if (
      (key === "elements" || key === "childElements") &&
      Array.isArray(value)
    ) {
      for (const item of value) {
        if (item && typeof item === "object" && item.name === type) {
          return item;
        }
      }
    }
    const result = findLibraryElementByType(value, type);
    if (result !== null) {
      return result;
    }
  }
  return null;
}

export function getMaskedField(chain: any, id: string) {
  // TODO Replace to MaskedFieldSchema type
  let maskedField = chain.content.maskedFields?.find((mf: any) => mf.id === id);
  if (!maskedField) {
    console.error(`Masked Field not found`);
    throw Error("Masked Field not found");
  }
  return maskedField;
}

export function parseMaskedField(chain: any, id: string): MaskedField {
  const maskedField = getMaskedField(chain, id);

  return {
    id: maskedField.id,
    name: maskedField.name,
  };
}

export async function getMaskedFields(
  fileUri: Uri,
  chainId: string,
): Promise<MaskedFields> {
  const chain = await getMainChain(fileUri);
  if (chain.id !== chainId) {
    console.error(`ChainId mismatch`);
    throw Error("ChainId mismatch");
  }

  const fields: MaskedField[] = [];
  if (chain.content.maskedFields) {
    for (const maskedField of chain.content.maskedFields as any[]) {
      // TODO Replace to MaskedFieldSchema type
      fields.push(parseMaskedField(chain, maskedField.id));
    }
  }

  return {
    fields,
  };
}

export async function getConnections(
  fileUri: Uri,
  chainId: string,
): Promise<Dependency[]> {
  const chain = await getMainChain(fileUri);
  if (chain.id !== chainId) {
    console.error(`ChainId mismatch`);
    throw Error("ChainId mismatch");
  }

  return parseDependencies(chain.content.dependencies as any[]); // TODO Replace to MaskedFieldSchema type
}

export async function getElements(
  fileUri: Uri,
  chainId: string,
): Promise<Element[]> {
  const chain = await getMainChain(fileUri);
  if (chain.id !== chainId) {
    console.error(`ChainId mismatch`);
    throw Error("ChainId mismatch");
  }

  return await parseElements(
    fileUri,
    chain.content.elements as ElementSchema[],
    chain.id,
  );
}

export async function getElementsByType(
  fileUri: Uri,
  chainId: string,
  elementType: string,
): Promise<Element[]> {
  if (elementType === "reuse") {
    const chain = await getMainChain(fileUri);
    console.log("chain", chain);
    return await parseElementsForType(
      fileUri,
      chain.content.elements as ElementSchema[],
      chain.id,
      elementType,
      chain.name,
    );
  }

  if (elementType === "chain-trigger-2" || elementType === "chain-call-2") {
    const extensions = FILE_EXTENSIONS;
    const chainFiles = await fileApi.findFiles(extensions.chain);
    const result: Element[] = [];

    for (const chainFile of chainFiles) {
      try {
        const chain = (await fileApi.parseFile(chainFile)) as ChainSchema;
        if (!chain?.content?.elements) {
          continue;
        }
        const parsedElements = await parseElementsForType(
          chainFile,
          chain.content.elements as ElementSchema[],
          chain.id,
          elementType,
          chain.name,
        );
        result.push(...parsedElements);
      } catch (error) {
        console.error(`Failed to parse chain file ${chainFile.path}`, error);
      }
    }

    return result;
  }

  return [];
}

export async function getElement(
  fileUri: Uri,
  chainId: string,
  elementId: string,
): Promise<Element> {
  const chain = await getMainChain(fileUri);
  if (chain.id !== chainId) {
    console.error(`ChainId mismatch`);
    throw Error("ChainId mismatch");
  }

  const element = findElementById(
    chain.content.elements as ElementSchema[],
    elementId,
  );
  if (!element) {
    console.error(`ElementId not found`);
    throw Error("ElementId not found");
  }

  return await parseElement(
    fileUri,
    element.element,
    chain.id,
    element.parentId,
  );
}

export function getDependencyId(dependency: Dependency) {
  return `${dependency.from}-${dependency.to}`;
}

function parseDependencies(dependencies: any[]): Dependency[] {
  const result: Dependency[] = [];
  if (dependencies && dependencies.length) {
    for (const dependency of dependencies) {
      result.push({
        id: getDependencyId(dependency),
        from: dependency.from,
        to: dependency.to,
      });
    }
  }
  return result;
}

// Inline a service-call before/after block's properties from its sidecar file.
async function applyServiceCallBlockProperties(
  fileUri: Uri,
  beforeAfterBlock: any,
): Promise<void> {
  if (beforeAfterBlock.type === "script") {
    // Empty script content is exported without a file; treat a missing file as
    // empty rather than leaving the script property undefined.
    beforeAfterBlock["script"] = beforeAfterBlock.propertiesFilename
      ? await fileApi.readFile(fileUri, beforeAfterBlock.propertiesFilename)
      : "";
    return;
  }
  if (!beforeAfterBlock.type?.startsWith("mapper")) {
    return;
  }
  if (!beforeAfterBlock.propertiesFilename) {
    return;
  }
  const fileContent = await fileApi.readFile(
    fileUri,
    beforeAfterBlock.propertiesFilename,
  );
  const properties: any = fileContent?.trim() ? JSON.parse(fileContent) : {};
  for (const key in properties) {
    beforeAfterBlock[key] = properties[key];
  }
}

// Inline the properties an element exported to a separate sidecar file.
async function loadSeparateFileProperties(
  fileUri: Uri,
  element: ElementSchema,
): Promise<void> {
  const elementProperties = element.properties as any;
  if (!elementProperties?.propertiesToExportInSeparateFile) {
    return;
  }
  const propertiesFilename = elementProperties.propertiesFilename as
    | string
    | undefined;
  // Mirror runtime-catalog import: empty separate-file content (e.g. a mapper
  // with empty mappingDescription) is exported without a file or filename.
  if (!propertiesFilename) {
    return;
  }
  if (elementProperties.exportFileExtension !== "json") {
    elementProperties[
      elementProperties.propertiesToExportInSeparateFile as string
    ] = await fileApi.readFile(fileUri, propertiesFilename);
    return;
  }
  const propertyNames: string[] | undefined =
    elementProperties.propertiesToExportInSeparateFile
      ?.split(",")
      .map((item: string) => item.trim());
  const fileContent = await fileApi.readFile(fileUri, propertiesFilename);
  const properties: any = fileContent?.trim() ? JSON.parse(fileContent) : {};
  if (propertyNames) {
    for (const propertyName of propertyNames) {
      elementProperties[propertyName] = properties[propertyName];
    }
  }
}

// Inline service-call before/after block properties from their sidecar files.
async function loadServiceCallProperties(
  fileUri: Uri,
  element: ElementSchema,
): Promise<void> {
  const elementProperties = element.properties as any; // WA before fix of schemas compilation missing service call properties
  if (Array.isArray(elementProperties.after)) {
    for (const afterBlock of elementProperties.after) {
      await applyServiceCallBlockProperties(fileUri, afterBlock);
    }
  }
  if (elementProperties.before) {
    await applyServiceCallBlockProperties(fileUri, elementProperties.before);
  }
}

// Recursively parse an element's children, preserving the parent link.
async function parseChildren(
  fileUri: Uri,
  element: ElementSchema,
  chainId: string,
): Promise<Element[] | undefined> {
  const childSchemas = element.children as ElementSchema[];
  if (!childSchemas?.length) {
    return undefined;
  }
  const children: Element[] = [];
  for (const child of childSchemas) {
    children.push(await parseElement(fileUri, child, chainId, element.id));
  }
  return children;
}

// Keep child resources external when loading an element for cloning.
export async function loadElementProperties(
  fileUri: Uri,
  element: ElementSchema,
): Promise<void> {
  await loadSeparateFileProperties(fileUri, element);

  if ((element.type as unknown as string) === "service-call") {
    await loadServiceCallProperties(fileUri, element);
  }
}

export async function parseElement(
  fileUri: Uri,
  element: ElementSchema,
  chainId: string,
  parentId: string | undefined = undefined,
): Promise<Element> {
  await loadElementProperties(fileUri, element);

  const children = await parseChildren(fileUri, element, chainId);

  return {
    id: element.id,
    name: element.name,
    type: element.type as unknown as string,
    properties: element.properties,
    mandatoryChecksPassed: true,
    chainId: chainId,
    description: element.description,
    parentElementId: parentId,
    children: children,
    swimlaneId: element.swimlaneId,
  } as Element;
}

export async function parseElements(
  fileUri: Uri,
  elements: ElementSchema[],
  chainId: string,
): Promise<Element[]> {
  const result: Element[] = [];

  if (elements && elements.length) {
    for (const element of elements) {
      const parsedElement = await parseElement(fileUri, element, chainId);
      result.push(parsedElement);
      result.push(...getParsedElementChildren(parsedElement.children));
    }
  }
  return result;
}

async function parseElementsForType(
  fileUri: Uri,
  elements: ElementSchema[],
  chainId: string,
  type: string,
  chainName: string,
): Promise<Element[]> {
  const result: Element[] = [];

  if (elements && elements.length) {
    for (const element of elements) {
      if (String(element.type) === type) {
        const parsedElement = await parseElement(fileUri, element, chainId);
        result.push({ ...parsedElement, chainName });
      }

      if (element?.children) {
        const nested = await parseElementsForType(
          fileUri,
          element.children as ElementSchema[],
          chainId,
          type,
          chainName,
        );
        result.push(...nested);
      }
    }
  }
  return result;
}

export async function getChain(
  fileUri: Uri,
  chainId: string,
  chainFileUri?: Uri,
): Promise<Chain> {
  const resolvedUri = chainFileUri ?? (await getChainFileUri(chainId));
  const chain = (await fileApi.parseFile(resolvedUri)) as ChainSchema;
  if (chain.id !== chainId) {
    console.error(`ChainId mismatch`);
    throw Error("ChainId mismatch");
  }

  return schemaToChain(resolvedUri, chain);
}

export async function schemaToChain(
  fileUri: Uri,
  chain: ChainSchema,
  withElements: boolean = true,
): Promise<Chain> {
  const labels: EntityLabel[] = chain.content.labels
    ? chain.content.labels.map((label) => ({
        name: label,
        technical: false,
      }))
    : [];

  const navigationPath: [string, string][] = [];
  const group = chain.metaInfo?.group ?? "";
  for (const segment of group.split("/")) {
    if (segment) {
      navigationPath.push([segment, segment]);
    }
  }

  return {
    assumptions: chain.content.assumptions as string,
    businessDescription: chain.content.businessDescription as string,
    containsDeprecatedContainers: false,
    containsDeprecatedElements: false,
    containsUnsupportedElements: false,
    currentSnapshot: undefined,
    defaultSwimlaneId: chain.content.defaultSwimlaneId as string,
    dependencies: parseDependencies(chain.content.dependencies as any[]),
    deployments: chain.content.deployments as any[],
    deployAction: chain.content.deployAction
      ? ChainCommitRequestAction[
          chain.content.deployAction as keyof typeof ChainCommitRequestAction
        ]
      : undefined,
    description: chain.content.description as string,
    elements: withElements
      ? await parseElements(
          fileUri,
          chain.content.elements as ElementSchema[],
          chain.id,
        )
      : [],
    id: chain.id,
    labels: labels,
    name: chain.name,
    navigationPath: navigationPath,
    outOfScope: chain.content.outOfScope as string,
    reuseSwimlaneId: chain.content.reuseSwimlaneId as string,
    unsavedChanges: false,
  };
}

export async function findChainByElementId(
  elementId: string,
): Promise<Chain | null> {
  const chain = await findChain((chain: ChainSchema) =>
    (chain.content.elements as ElementSchema[]).some(
      (element) => element.id === elementId,
    ),
  );
  return chain ? await schemaToChain(Uri.parse(""), chain, false) : null;
}

async function findChain(
  predicate: (chain: ChainSchema) => boolean,
): Promise<ChainSchema | null> {
  const extensions = FILE_EXTENSIONS;
  const chainFiles = await fileApi.findFiles(extensions.chain);

  for (const chainFile of chainFiles) {
    try {
      const chain = (await fileApi.parseFile(chainFile)) as ChainSchema;
      if (predicate(chain)) {
        return chain;
      }
    } catch (error) {
      console.error(`Failed to parse chain file ${chainFile.path}`, error);
    }
  }
  return null;
}
