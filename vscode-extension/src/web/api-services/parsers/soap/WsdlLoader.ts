import { DOMParser } from "@xmldom/xmldom";

export interface WsdlResource {
  uri: string;
  content: string;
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

    const imports = this.extractImports(content);

    for (const importUri of imports) {
      const resolved = await this.resolver(importUri, uri);
      if (!resolved) {
        if (this.requireImports) {
          throw new Error(`Missing WSDL source "${importUri}" referenced by "${uri}"`);
        }
        console.warn(
          "[WsdlLoader] Unable to resolve import",
          importUri,
          "from",
          uri,
        );
        continue;
      }

      await this.collectRecursive(resolved.uri, resolved.content, visited);
    }
  }

  private extractImports(content: string): string[] {
    const document = new DOMParser().parseFromString(content, "text/xml");
    const imports: string[] = [];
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
        imports.push(location);
      }
    }
    return imports;
  }
}
