import { WsdlParser } from "./soap/WsdlParser";
import { WsdlDocumentRegistry } from "./soap/WsdlDocumentRegistry";
import type { WsdlBoundOperation, WsdlParseResult } from "./soap/WsdlTypes";
import { WsdlLoader, type WsdlResource } from "./soap/WsdlLoader";
import { SoapSchemaGenerator } from "./soap/SoapSchemaGenerator";

const wsdlParser = new WsdlParser();

interface SoapParseOptions {
  fileName?: string;
  additionalDocuments?: WsdlResource[];
  requireImports?: boolean;
}

export class SoapSpecificationParser {
  static archiveRoot(documents: WsdlResource[]): string {
    let root = documents[0].uri;
    for (const { uri, document } of new WsdlDocumentRegistry(documents).getAllEntries()) {
      const ns = document.documentElement.namespaceURI;
      if (/\.wsdl$/i.test(uri) && document.getElementsByTagNameNS(ns, "binding").length &&
          document.getElementsByTagNameNS(ns, "service").length) {
        root = uri;
      }
    }
    return root;
  }

  static importedWsdlPaths(documents: WsdlResource[]): Set<string> {
    const resolve = this.documentResolver(documents);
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
        const dependency = location ? resolve(location, uri) : null;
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
    const resolve = this.documentResolver(options?.additionalDocuments ?? []);
    const loader = new WsdlLoader(async (uri, baseUri) => resolve(uri, baseUri), options?.requireImports);
    const resources = await loader.load(mainUri, content);
    return wsdlParser.parse(resources, mainUri);
  }

  private static documentResolver(documents: WsdlResource[]) {
    const documentsMap = new Map<string, WsdlResource>();
    const documentsByName = new Map<string, WsdlResource>();
    documents.forEach((document) => {
      const normalizedUri = this.normalizePath(document.uri);
      const resource = { uri: normalizedUri, content: document.content };
      documentsMap.set(normalizedUri, resource);
      documentsByName.set(normalizedUri.split("/").pop()!, resource);
    });
    return (importUri: string, baseUri: string): WsdlResource | null => {
      const normalized = this.normalizePath(importUri);
      const relative = this.normalizePath(`${this.getDirectory(baseUri)}/${importUri}`);
      return documentsMap.get(relative) ?? documentsMap.get(normalized) ??
        documentsByName.get(normalized.split("/").pop()!) ?? null;
    };
  }

  static createOperationsFromWsdl(
    wsdlData: WsdlParseResult,
    specificationId: string,
  ): any[] {
    const ids = new Set<string>();
    const schemaGenerator = new SoapSchemaGenerator(wsdlData);

    const operations: WsdlBoundOperation[] = wsdlData.boundOperations
      ?? Array.from(new Set(wsdlData.operations), (name) => ({ name, details: wsdlData.operationDetails[name] }));
    return operations.map(({ name, binding, bindingNamespace, protocol, details }) => {
      const prefix = `${specificationId}-${name}`;
      let id = prefix;
      let suffix = 1;
      while (ids.has(id)) {
        id = `${prefix}-${suffix}`;
        suffix++;
      }
      ids.add(id);
      const schemas = schemaGenerator.buildSchemas(details);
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

  private static getDirectory(uri: string): string {
    const normalized = this.normalizePath(uri);
    const lastSlash = normalized.lastIndexOf("/");
    return lastSlash >= 0 ? normalized.substring(0, lastSlash) : "";
  }
}
