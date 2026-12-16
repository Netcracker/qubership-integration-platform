import type { WsdlQualifiedName, WsdlSchemaEntry } from "./WsdlTypes";
import { resolveElementXmlBase, resolveWorkspaceRelativePath } from "./xmlBase";

export const XML_SCHEMA_NS = "http://www.w3.org/2001/XMLSchema";

export class XmlSchemaStore {
  private readonly elementMap = new Map<string, Element>();
  private readonly complexTypeMap = new Map<string, Element>();
  private readonly simpleTypeMap = new Map<string, Element>();
  private readonly groupMap = new Map<string, { element: Element; namespace: string }>();

  constructor(entries: WsdlSchemaEntry[]) {
    const baseUrl = "https://workspace.invalid/";
    const entryUrl = (uri: string) => new URL(uri.split("/").map(encodeURIComponent).join("/"), baseUrl).href;
    const byUri = new Map(
      entries.filter(({ uri }) => uri !== undefined).map((entry) => [entryUrl(entry.uri!), entry]),
    );
    const visited = new Map<Element, Set<string>>();
    const index = (entry: WsdlSchemaEntry, inheritedNamespace = "") => {
      const namespace = entry.targetNamespace ?? inheritedNamespace;
      const namespaces = visited.get(entry.element) ?? new Set<string>();
      if (namespaces.has(namespace)) {
        return;
      }
      namespaces.add(namespace);
      visited.set(entry.element, namespaces);
      this.indexSchema(entry.element, namespace);
      if (entry.uri !== undefined) {
        this.forEachChildElement(entry.element, (child) => {
          const location = child.getAttribute("schemaLocation");
          if (child.namespaceURI !== XML_SCHEMA_NS || child.localName !== "include" || !location) {
            return;
          }
          const baseUri = resolveElementXmlBase(child, entry.uri!);
          const resolvedPath = baseUri !== null ? resolveWorkspaceRelativePath(baseUri, location) : null;
          const included = resolvedPath
            ? byUri.get(entryUrl(resolvedPath))
            : byUri.get(new URL(location, entryUrl(entry.uri!)).href);
          if (included && (!included.targetNamespace || included.targetNamespace === namespace)) {
            index(included, namespace);
          }
        });
      }
    };
    entries.forEach((entry) => index(entry));
  }

  getElement(qName: WsdlQualifiedName): Element | undefined {
    const direct = this.elementMap.get(XmlSchemaStore.buildKey(qName));
    if (direct) {
      return direct;
    }
    // fallback by local name
    for (const [key, element] of this.elementMap.entries()) {
      if (key.endsWith(`#${qName.name}`)) {
        return element;
      }
    }
    return undefined;
  }

  getType(qName: WsdlQualifiedName): { kind: "complex" | "simple"; element: Element } | undefined {
    const complex = this.complexTypeMap.get(XmlSchemaStore.buildKey(qName));
    if (complex) {
      return { kind: "complex", element: complex };
    }
    const simple = this.simpleTypeMap.get(XmlSchemaStore.buildKey(qName));
    if (simple) {
      return { kind: "simple", element: simple };
    }
    // fallback search by local name
    for (const [key, element] of this.complexTypeMap.entries()) {
      if (key.endsWith(`#${qName.name}`)) {
        return { kind: "complex", element };
      }
    }
    for (const [key, element] of this.simpleTypeMap.entries()) {
      if (key.endsWith(`#${qName.name}`)) {
        return { kind: "simple", element };
      }
    }
    return undefined;
  }

  getGroup(qName: WsdlQualifiedName): { element: Element; namespace: string } | undefined {
    const direct = this.groupMap.get(XmlSchemaStore.buildKey(qName));
    if (direct) {
      return direct;
    }
    for (const [key, entry] of this.groupMap.entries()) {
      if (key.endsWith(`#${qName.name}`)) {
        return entry;
      }
    }
    return undefined;
  }

  static buildKey(qName: WsdlQualifiedName): string {
    return `${qName.namespace ?? ""}#${qName.name}`;
  }

  private indexSchema(schemaElement: Element, targetNamespace: string): void {
    this.forEachChildElement(schemaElement, (child) => {
      if (child.namespaceURI !== XML_SCHEMA_NS) {
        return;
      }
      const name = child.getAttribute("name");
      if (!name) {
        return;
      }
      const key = XmlSchemaStore.buildKey({ namespace: targetNamespace, name });
      switch (child.localName) {
        case "element":
          if (!this.elementMap.has(key)) {
            this.elementMap.set(key, child);
          }
          break;
        case "complexType":
          if (!this.complexTypeMap.has(key)) {
            this.complexTypeMap.set(key, child);
          }
          break;
        case "simpleType":
          if (!this.simpleTypeMap.has(key)) {
            this.simpleTypeMap.set(key, child);
          }
          break;
        case "group":
          if (!this.groupMap.has(key)) {
            this.groupMap.set(key, { element: child, namespace: targetNamespace });
          }
          break;
        default:
          break;
      }
    });
  }

  private forEachChildElement(element: Element, visitor: (element: Element) => void) {
    let current = element.firstChild;
    while (current) {
      if (current.nodeType === 1) {
        visitor(current as Element);
      }
      current = current.nextSibling;
    }
  }
}
