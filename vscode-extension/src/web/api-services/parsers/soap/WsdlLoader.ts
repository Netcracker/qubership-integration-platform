import { DOMParser } from "@xmldom/xmldom";
import { resolveElementXmlBase, resolveWorkspaceRelativePath } from "./xmlBase";

export interface WsdlResource {
  uri: string;
  content: string;
  sourceError?: Error;
}

export type WsdlResolver = (
  uri: string,
  baseUri: string,
) => Promise<WsdlResource | null>;

export class WsdlLoader {
  constructor(private readonly resolver: WsdlResolver, private readonly requireImports = false) {}

  async load(mainUri: string, content: string): Promise<WsdlResource[]> {
    const visited = new Map<string, WsdlResource>();
    await this.collectRecursive(mainUri, content, visited);
    return Array.from(visited.values());
  }

  private async collectRecursive(
    uri: string,
    content: string,
    visited: Map<string, WsdlResource>,
  ): Promise<void> {
    if (visited.has(uri)) {
      return;
    }

    const resource: WsdlResource = { uri, content };
    visited.set(uri, resource);

    const imports = this.extractImports(content, uri);

    for (const { location: importUri, baseUri } of imports) {
      const resolved = baseUri !== null
        ? await this.resolver(importUri, baseUri)
        : null;
      if (!resolved) {
        const missing = baseUri === null ? null : resolveWorkspaceRelativePath(baseUri, importUri);
        if (this.requireImports) {
          if (missing === null) {
            throw new Error(
              `"${uri}" refers to a WSDL dependency outside the source set. Include the file and use a relative reference and XML base within the source set.`,
            );
          }
          throw new Error(`Missing WSDL source "${missing}" referenced by "${uri}". Add the file at that path or correct the reference.`);
        }
        console.warn(
          "[WsdlLoader] Unable to resolve import",
          missing ?? "outside the source set",
          "from",
          uri,
        );
        continue;
      }

      await this.collectRecursive(resolved.uri, resolved.content, visited);
    }
  }

  private extractImports(
    content: string,
    documentUri: string,
  ): Array<{ location: string; baseUri: string | null }> {
    const document = new DOMParser().parseFromString(content, "text/xml");
    const imports: Array<{ location: string; baseUri: string | null }> = [];
    for (const element of Array.from(document.getElementsByTagName("*"))) {
      let location: string | null = null;
      if (element.namespaceURI === "http://www.w3.org/2001/XMLSchema" &&
          ["import", "include", "redefine"].includes(element.localName)) {
        location = element.getAttribute("schemaLocation");
      } else if (["http://schemas.xmlsoap.org/wsdl/", "http://www.w3.org/ns/wsdl"].includes(element.namespaceURI ?? "") &&
          ["import", "include"].includes(element.localName)) {
        location = element.getAttribute("location");
      }
      if (location) {
        imports.push({
          location,
          baseUri: resolveElementXmlBase(element, documentUri),
        });
      }
    }
    return imports;
  }
}
