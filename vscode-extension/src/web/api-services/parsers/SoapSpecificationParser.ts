import { WsdlParser } from "./soap/WsdlParser";
import { WsdlDocumentRegistry } from "./soap/WsdlDocumentRegistry";
import type { WsdlBoundOperation, WsdlParseResult } from "./soap/WsdlTypes";
import { WsdlLoader, type WsdlResource } from "./soap/WsdlLoader";
import { SoapSchemaGenerator } from "./soap/SoapSchemaGenerator";
import { resolveElementXmlBase, resolveWorkspaceRelativePath } from "./soap/xmlBase";

const wsdlParser = new WsdlParser();

interface SoapParseOptions {
  fileName?: string;
  additionalDocuments?: WsdlResource[];
  requireImports?: boolean;
  strictRelativePaths?: boolean;
  allowFlatSources?: boolean;
  qualifyBindings?: boolean;
}

export class SoapSpecificationParser {
  static archiveRoot(
    documents: WsdlResource[],
    wsdlUris?: Iterable<string>,
  ): string {
    const originalByNormalized = new Map(
      documents.map((doc) => [this.normalizePath(doc.uri), doc.uri]),
    );
    const imported = this.importedWsdlPaths(documents, true);
    const classifiedWsdl = wsdlUris
      ? new Set(Array.from(wsdlUris, (uri) => this.normalizePath(uri)))
      : undefined;
    const entries = new WsdlDocumentRegistry(documents)
      .getAllEntries()
      .filter(({ uri }) =>
        classifiedWsdl ? classifiedWsdl.has(uri) : /\.wsdl$/i.test(uri),
      );
    const unimported = entries.filter(({ uri }) => !imported.has(uri));
    const candidates = unimported.length > 0 ? unimported : entries;

    if (candidates.length === 1) {
      return originalByNormalized.get(candidates[0].uri) ?? candidates[0].uri;
    }

    const withService = candidates.filter(({ document }) => {
      const ns = document.documentElement.namespaceURI;
      return document.getElementsByTagNameNS(ns, "service").length > 0;
    });
    if (withService.length === 1) {
      return originalByNormalized.get(withService[0].uri) ?? withService[0].uri;
    }

    const conflicting = (withService.length > 1 ? withService : candidates)
      .map(({ uri }) => originalByNormalized.get(uri) ?? uri)
      .sort((a, b) => a.localeCompare(b));
    if (conflicting.length > 1) {
      throw new Error(
        `Multiple main WSDL files found in the ZIP archive: ${conflicting.join(", ")}.`,
      );
    }

    return documents[0].uri;
  }

  static importedWsdlPaths(
    documents: WsdlResource[],
    strictRelativePaths = false,
  ): Set<string> {
    const resolve = this.documentResolver(documents, strictRelativePaths);
    const imports = new Map<string, string[]>();
    const referenced = new Set<string>();
    const registry = new WsdlDocumentRegistry(documents);
    for (const { uri, document } of registry.getAllEntries()) {
      const root = document.documentElement;
      const paths: string[] = [];
      for (const child of Array.from(root?.childNodes ?? [])) {
        if (child.nodeType !== 1) {
          continue;
        }
        const element = child as Element;
        if (element.namespaceURI !== root?.namespaceURI ||
            (element.localName !== "import" && element.localName !== "include")) {
          continue;
        }
        const location = element.getAttribute("location");
        const baseUri = location ? resolveElementXmlBase(element, uri) : null;
        const dependency = location && baseUri !== null ? resolve(location, baseUri) : null;
        if (dependency && dependency.uri !== uri) {
          paths.push(dependency.uri);
          referenced.add(dependency.uri);
        }
      }
      imports.set(uri, paths);
    }

    const dependencies = new Set<string>();
    for (const [uri, paths] of imports) {
      if (!referenced.has(uri)) {
        paths.forEach((path) => dependencies.add(path));
      }
    }
    for (const path of dependencies) {
      imports.get(path)?.forEach((dependency) => dependencies.add(dependency));
    }
    return dependencies;
  }

  static async parseWsdlContent(
    content: string,
    options?: SoapParseOptions,
  ): Promise<WsdlParseResult> {
    const mainUri = this.normalizePath(options?.fileName ?? "main.wsdl");
    const resolve = this.documentResolver(
      options?.additionalDocuments ?? [],
      options?.strictRelativePaths ?? false,
      (options?.allowFlatSources ?? false) && !mainUri.includes("/"),
    );
    const loader = new WsdlLoader(async (uri, baseUri) => resolve(uri, baseUri), options?.requireImports);
    const resources = await loader.load(mainUri, content);
    return wsdlParser.parse(resources, mainUri, options?.qualifyBindings);
  }

  private static documentResolver(
    documents: WsdlResource[],
    strictRelativePaths = false,
    allowFlatSources = false,
  ) {
    const documentsMap = new Map<string, WsdlResource>();
    const documentsByName = new Map<string, WsdlResource>();
    const hasFlatSources = documents.every(({ uri }) => !this.normalizePath(uri).includes("/"));
    documents.forEach((document) => {
      const normalizedUri = this.normalizePath(document.uri);
      const resource = { ...document, uri: normalizedUri };
      documentsMap.set(normalizedUri, resource);
      documentsByName.set(normalizedUri.split("/").pop()!, resource);
    });
    return (importUri: string, baseUri: string): WsdlResource | null => {
      const relative = this.resolveRelativePath(baseUri, importUri);
      const normalized = this.normalizePath(importUri);
      const exact = relative ? documentsMap.get(relative) : undefined;
      const fallback = !strictRelativePaths || (allowFlatSources && hasFlatSources);
      const resource = exact ?? (fallback
        ? documentsMap.get(normalized) ?? documentsByName.get((relative ?? normalized).split("/").pop()!)
        : undefined);
      if (resource?.sourceError) {
        throw resource.sourceError;
      }
      return resource ?? null;
    };
  }

  static createOperationsFromWsdl(
    wsdlData: WsdlParseResult,
    specificationId: string,
    options?: { distinctBindings?: boolean; metadataOnly?: boolean; selectedName?: string },
  ): any[] {
    const ids = new Set<string>();
    const schemaGenerator = options?.metadataOnly ? undefined : new SoapSchemaGenerator(wsdlData);

    const operations: WsdlBoundOperation[] =
      options?.distinctBindings && wsdlData.boundOperations
        ? wsdlData.boundOperations
        : Array.from(new Set(wsdlData.operations), (name) => ({
            name,
            details: wsdlData.operationDetails[name],
          }));
    const selected = options?.selectedName && operations.some(({ name }) => name === options.selectedName)
      ? operations.filter(({ name }) => name === options.selectedName)
      : operations;
    return selected.map(({ name, binding, bindingNamespace, protocol, details }) => {
      const prefix = `${specificationId}-${name}`;
      let id = prefix;
      let suffix = 1;
      while (ids.has(id)) {
        id = `${prefix}-${suffix}`;
        suffix++;
      }
      ids.add(id);
      const schemas = schemaGenerator?.buildSchemas(details);
      return {
        id,
        name,
        method: "POST",
        path: "",
        ...(binding && { binding }),
        ...(bindingNamespace !== undefined && { bindingNamespace }),
        ...(protocol && { protocol }),
        specification: { operationId: name },
        requestSchema: schemas?.request ?? {},
        responseSchemas: schemas?.response ?? {},
      };
    });
  }

  static extractAddressFromWsdlData(wsdlData: WsdlParseResult): string | null {
    const endpoint = wsdlData.endpoints.find((item) => Boolean(item.address));
    return endpoint?.address ?? null;
  }

  private static normalizePath(value: string): string {
    return value
      .replace(/\\/g, "/")
      .split("/")
      .reduce<string[]>((segments, segment) => {
        if (!segment || segment === ".") {
          return segments;
        }
        if (segment === "..") {
          segments.pop();
        } else {
          segments.push(segment);
        }
        return segments;
      }, [])
      .join("/");
  }

  private static resolveRelativePath(baseUri: string, importUri: string): string | null {
    return resolveWorkspaceRelativePath(baseUri, importUri);
  }

}
