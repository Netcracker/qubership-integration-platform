import { WsdlDocumentRegistry } from "./WsdlDocumentRegistry";
import type {
  WsdlBoundOperation,
  WsdlEndpoint,
  WsdlMessage,
  WsdlOperationDetails,
  WsdlParseResult,
  WsdlQualifiedName,
  WsdlSchemaEntry,
  WsdlVersion,
} from "./WsdlTypes";
import type { WsdlResource } from "./WsdlLoader";

const WSDL_11_NS = "http://schemas.xmlsoap.org/wsdl/";
const WSDL_20_NS = "http://www.w3.org/ns/wsdl";
const SOAP_11_NS = "http://schemas.xmlsoap.org/wsdl/soap/";
const SOAP_12_NS = "http://schemas.xmlsoap.org/wsdl/soap12/";
const HTTP_11_NS = "http://schemas.xmlsoap.org/wsdl/http/";
const SOAP_20_NS = "http://www.w3.org/ns/wsdl/soap";
const HTTP_20_NS = "http://www.w3.org/ns/wsdl/http";
const XML_SCHEMA_NS = "http://www.w3.org/2001/XMLSchema";

export class WsdlParser {
  parse(resources: WsdlResource[], mainUri: string, qualifyBindings = false): WsdlParseResult {
    const registry = new WsdlDocumentRegistry(resources);
    const entries = registry.getAllEntries();
    if (entries.length === 0) {
      throw new Error("Unsupported WSDL: document has no root element");
    }

    const mainDocument = registry.get(mainUri) ?? entries[0].document;
    const mainRoot = mainDocument.documentElement;
    if (!mainRoot) {
      throw new Error("Unsupported WSDL: document has no root element");
    }

    // WSDL 1.1 names the root element `wsdl:definitions` and WSDL 2.0 names it `wsdl:description`,
    // each in its own namespace; a root in neither collects no operation, no endpoint and no
    // message, which the import would otherwise write as a specification with nothing in it.
    if (
      mainRoot.namespaceURI !== WSDL_11_NS &&
      mainRoot.namespaceURI !== WSDL_20_NS
    ) {
      throw new Error(
        `Unsupported WSDL: root element <${mainRoot.nodeName}> is in no WSDL namespace`,
      );
    }

    const version = this.detectVersion(mainRoot.namespaceURI ?? null);
    const targetNamespace =
      mainRoot.getAttribute("targetNamespace") || undefined;

    const bindings = new Map<string, Element>();
    const serviceBindings = new Set<string>();
    const endpoints: WsdlEndpoint[] = [];
    const messages = new Map<string, WsdlMessage>();
    const operationDetails = new Map<string, WsdlOperationDetails>();
    const schemas: WsdlSchemaEntry[] = [];

    entries.forEach(({ document, uri }) => {
      const root = document.documentElement;
      if (!root) {
        return;
      }

      if (root.namespaceURI === WSDL_11_NS || root.namespaceURI === WSDL_20_NS) {
        this.collectBindings(root, bindings, serviceBindings);
      }
      if (root.namespaceURI === WSDL_11_NS) {
        this.collectEndpointsV11(root, endpoints);
        this.collectMessagesV11(root, messages);
        this.collectOperationMessagesV11(root, operationDetails);
      } else if (root.namespaceURI === WSDL_20_NS) {
        this.collectEndpointsV20(root, endpoints);
        this.collectOperationMessagesV20(root, operationDetails);
      }
      this.collectSchemas(root, uri, schemas);
    });

    const uniqueEndpoints = this.deduplicateEndpoints(endpoints);
    const serviceNames = Array.from(
      new Set(
        uniqueEndpoints.map((endpoint) => endpoint.serviceName).filter(Boolean),
      ),
    ) as string[];
    const bindingOrder = new Set([...serviceBindings, ...bindings.keys()]);
    const boundBindings = Array.from(bindingOrder, (key) => bindings.get(key))
      .filter((binding): binding is Element => binding !== undefined);
    const bindingCounts = new Map<string, number>();
    for (const binding of boundBindings) {
      const name = binding.getAttribute("name")!;
      bindingCounts.set(name, (bindingCounts.get(name) ?? 0) + 1);
    }
    const boundOperations = boundBindings.flatMap((binding) => {
      const name = binding.getAttribute("name")!;
      const namespace = qualifyBindings || (bindingCounts.get(name) ?? 0) > 1
        ? (binding.parentNode as Element).getAttribute("targetNamespace") ?? ""
        : undefined;
      return this.bindingOperations(binding, operationDetails, namespace);
    });
    const operationRecord: Record<string, WsdlOperationDetails> = {};
    for (const { name, details } of boundOperations) {
      operationRecord[name] = details ?? { name };
    }

    const messageRecord: Record<string, WsdlMessage> = {};
    messages.forEach((value, key) => {
      messageRecord[key] = value;
    });

    return {
      type: "WSDL",
      version,
      targetNamespace,
      operations: Object.keys(operationRecord),
      boundOperations,
      endpoints: uniqueEndpoints,
      serviceNames,
      operationDetails: operationRecord,
      messages: messageRecord,
      schemas,
    };
  }

  private detectVersion(namespaceUri: string | null): WsdlVersion {
    if (namespaceUri === WSDL_20_NS) {
      return "2.0";
    }
    return "1.1";
  }

  private collectBindings(
    root: Element,
    bindings: Map<string, Element>,
    serviceBindings: Set<string>,
  ): void {
    const namespace = root.getAttribute("targetNamespace") || undefined;
    const wsdlNamespace = root.namespaceURI;
    const endpointName = wsdlNamespace === WSDL_11_NS ? "port" : "endpoint";
    this.forEachChildElement(root, (declaration) => {
      if (declaration.namespaceURI !== wsdlNamespace) {
        return;
      }
      if (declaration.localName === "binding") {
        const name = declaration.getAttribute("name");
        if (name) {
          bindings.set(this.buildQualifiedNameKey({ namespace, name }), declaration);
        }
      } else if (declaration.localName === "service") {
        this.forEachChildElement(declaration, (endpoint) => {
          if (endpoint.namespaceURI === wsdlNamespace && endpoint.localName === endpointName) {
            const binding = this.resolveQualifiedName(endpoint, endpoint.getAttribute("binding"));
            if (binding) {
              serviceBindings.add(this.buildQualifiedNameKey(binding));
            }
          }
        });
      }
    });
  }

  private bindingOperations(
    element: Element,
    operationDetails: Map<string, WsdlOperationDetails>,
    bindingNamespace?: string,
  ): WsdlBoundOperation[] {
    const operations: WsdlBoundOperation[] = [];
    const binding = element.getAttribute("name")!;
    const wsdl11 = element.namespaceURI === WSDL_11_NS;
    const contract = this.buildQualifiedNameKey(this.resolveQualifiedName(
      element, element.getAttribute(wsdl11 ? "type" : "interface"),
    ));
    const protocol = this.bindingProtocol(element);
    this.forEachChildElement(element, (child) => {
      if (child.namespaceURI === element.namespaceURI && child.localName === "operation") {
        const name = wsdl11
          ? child.getAttribute("name")
          : this.extractLocalName(child.getAttribute("ref") ?? "");
        if (name) {
          const details = operationDetails.get(contract + ":" + name);
          operations.push({
            name, binding, bindingNamespace, protocol,
            details: wsdl11 && details ? {
              ...details,
              inputParts: this.soapBodyParts(child, "input"),
              outputParts: this.soapBodyParts(child, "output"),
            } : details,
          });
        }
      }
    });
    return operations;
  }

  private soapBodyParts(operation: Element, direction: "input" | "output"): string[] | undefined {
    const message = this.findFirstChildElement(operation, WSDL_11_NS, direction);
    if (!message) {
      return undefined;
    }
    let parts: string[] | undefined;
    this.traverseElements(message, (child) => {
      if (child.localName === "body" && (child.namespaceURI === SOAP_11_NS || child.namespaceURI === SOAP_12_NS) &&
          child.hasAttribute("parts")) {
        parts = child.getAttribute("parts")!.trim().split(/\s+/).filter(Boolean);
      }
    });
    return parts;
  }

  private bindingProtocol(binding: Element): "SOAP" | "HTTP" | undefined {
    const type = binding.getAttribute("type");
    let protocol: "SOAP" | "HTTP" | undefined;
    if (type === SOAP_20_NS || type === HTTP_20_NS) {
      protocol = type === SOAP_20_NS ? "SOAP" : "HTTP";
    }
    this.forEachChildElement(binding, (child) => {
      if (child.localName === "binding") {
        if (child.namespaceURI === SOAP_11_NS || child.namespaceURI === SOAP_12_NS) {
          protocol = "SOAP";
        } else if (child.namespaceURI === HTTP_11_NS) {
          protocol = "HTTP";
        }
      }
    });
    return protocol;
  }

  private collectEndpointsV11(root: Element, endpoints: WsdlEndpoint[]): void {
    this.traverseElements(root, (element) => {
      if (
        element.namespaceURI === WSDL_11_NS &&
        element.localName === "service"
      ) {
        const serviceName = element.getAttribute("name") || undefined;

        this.forEachChildElement(element, (portElement) => {
          if (
            portElement.namespaceURI === WSDL_11_NS &&
            portElement.localName === "port"
          ) {
            const endpointName = portElement.getAttribute("name") || undefined;
            const addressElement = this.findChildAddress(portElement);
            const address =
              addressElement?.getAttribute("location") || undefined;

            if (address) {
              endpoints.push({
                serviceName,
                endpointName,
                address,
              });
            }
          }
        });
      }
    });
  }

  private collectEndpointsV20(root: Element, endpoints: WsdlEndpoint[]): void {
    this.traverseElements(root, (element) => {
      if (
        element.namespaceURI === WSDL_20_NS &&
        element.localName === "service"
      ) {
        const serviceName = element.getAttribute("name") || undefined;

        this.forEachChildElement(element, (endpointElement) => {
          if (
            endpointElement.namespaceURI === WSDL_20_NS &&
            endpointElement.localName === "endpoint"
          ) {
            const endpointName =
              endpointElement.getAttribute("name") || undefined;
            const address =
              endpointElement.getAttribute("address") || undefined;

            if (address) {
              endpoints.push({
                serviceName,
                endpointName,
                address,
              });
            }
          }
        });
      }
    });
  }

  private collectMessagesV11(
    root: Element,
    messages: Map<string, WsdlMessage>,
  ): void {
    if (root.namespaceURI !== WSDL_11_NS) {
      return;
    }
    const definitionsTargetNamespace =
      root.getAttribute("targetNamespace") || undefined;

    this.forEachChildElement(root, (element) => {
      if (
        element.namespaceURI === WSDL_11_NS &&
        element.localName === "message"
      ) {
        const messageName = element.getAttribute("name");
        if (!messageName) {
          return;
        }

        const key = this.buildQualifiedNameKey({
          namespace: definitionsTargetNamespace,
          name: messageName,
        });
        if (messages.has(key)) {
          return;
        }

        const parts: WsdlMessage["parts"] = [];
        this.forEachChildElement(element, (partElement) => {
          if (
            partElement.namespaceURI === WSDL_11_NS &&
            partElement.localName === "part"
          ) {
            const part: WsdlMessage["parts"][number] = {
              name: partElement.getAttribute("name") || undefined,
            };
            const elementAttr = partElement.getAttribute("element");
            const typeAttr = partElement.getAttribute("type");
            if (elementAttr) {
              part.element = this.resolveQualifiedName(
                partElement,
                elementAttr,
              );
            }
            if (typeAttr) {
              part.type = this.resolveQualifiedName(partElement, typeAttr);
            }
            parts.push(part);
          }
        });

        messages.set(key, {
          name: messageName,
          namespace: definitionsTargetNamespace,
          parts,
        });
      }
    });
  }

  private collectOperationMessagesV11(
    root: Element,
    operationDetails: Map<string, WsdlOperationDetails>,
  ): void {
    this.forEachChildElement(root, (element) => {
      if (
        element.namespaceURI === WSDL_11_NS &&
        element.localName === "portType"
      ) {
        const contract = this.buildQualifiedNameKey({
          namespace: root.getAttribute("targetNamespace") || undefined,
          name: element.getAttribute("name") ?? "",
        });
        this.forEachChildElement(element, (operationElement) => {
          if (
            operationElement.namespaceURI === WSDL_11_NS &&
            operationElement.localName === "operation"
          ) {
            const operationName = operationElement.getAttribute("name");
            if (!operationName) {
              return;
            }
            const key = contract + ":" + operationName;
            const existing = operationDetails.get(key) ?? {
              name: operationName,
            };
            const inputElement = this.findFirstChildElement(
              operationElement,
              WSDL_11_NS,
              "input",
            );
            const outputElement = this.findFirstChildElement(
              operationElement,
              WSDL_11_NS,
              "output",
            );

            if (inputElement) {
              existing.input = this.resolveQualifiedName(
                inputElement,
                inputElement.getAttribute("message"),
              );
            }
            if (outputElement) {
              existing.output = this.resolveQualifiedName(
                outputElement,
                outputElement.getAttribute("message"),
              );
            }

            operationDetails.set(key, existing);
          }
        });
      }
    });
  }

  private collectOperationMessagesV20(
    root: Element,
    operationDetails: Map<string, WsdlOperationDetails>,
  ): void {
    this.traverseElements(root, (element) => {
      if (
        element.namespaceURI === WSDL_20_NS &&
        element.localName === "interface"
      ) {
        const contract = this.buildQualifiedNameKey({
          namespace: root.getAttribute("targetNamespace") || undefined,
          name: element.getAttribute("name") ?? "",
        });
        this.forEachChildElement(element, (operationElement) => {
          if (
            operationElement.namespaceURI === WSDL_20_NS &&
            operationElement.localName === "operation"
          ) {
            const operationName = operationElement.getAttribute("name");
            if (!operationName) {
              return;
            }
            const key = contract + ":" + operationName;
            const existing = operationDetails.get(key) ?? {
              name: operationName,
            };
            this.forEachChildElement(operationElement, (child) => {
              if (child.namespaceURI !== WSDL_20_NS) {
                return;
              }
              const reference = child.getAttribute("element");
              const message = reference?.startsWith("#") ? undefined : this.resolveQualifiedName(child, reference);
              if (child.localName === "input") {
                existing.input = message;
              } else if (child.localName === "output") {
                existing.output = message;
              }
            });
            operationDetails.set(key, existing);
          }
        });
      }
    });
  }

  private collectSchemas(
    root: Element,
    uri: string | undefined,
    schemas: WsdlSchemaEntry[],
  ): void {
    if (root.namespaceURI === XML_SCHEMA_NS && root.localName === "schema") {
      schemas.push({ uri, targetNamespace: root.getAttribute("targetNamespace") || undefined, element: root });
      return;
    }
    this.forEachChildElement(root, (element) => {
      if (
        (element.namespaceURI === WSDL_11_NS ||
          element.namespaceURI === WSDL_20_NS) &&
        element.localName === "types"
      ) {
        this.forEachChildElement(element, (schemaElement) => {
          if (
            schemaElement.namespaceURI === XML_SCHEMA_NS &&
            schemaElement.localName === "schema"
          ) {
            schemas.push({
              uri,
              targetNamespace:
                schemaElement.getAttribute("targetNamespace") || undefined,
              element: schemaElement,
            });
          }
        });
      }
    });
  }

  private extractLocalName(qName: string): string | null {
    const trimmed = qName.trim();
    if (!trimmed) {
      return null;
    }
    const parts = trimmed.split(":");
    return parts.length > 1 ? parts[1] : parts[0];
  }

  private resolveQualifiedName(
    node: Element,
    value: string | null,
  ): WsdlQualifiedName | undefined {
    if (!value) {
      return undefined;
    }
    const trimmed = value.trim();
    if (!trimmed) {
      return undefined;
    }
    const parts = trimmed.split(":");
    let namespace: string | null;
    let localName: string;
    if (parts.length > 1) {
      const prefix = parts[0];
      localName = parts[1];
      namespace = node.lookupNamespaceURI(prefix);
    } else {
      localName = parts[0];
      namespace = node.lookupNamespaceURI(null);
    }
    if (!localName) {
      return undefined;
    }
    return {
      namespace: namespace || undefined,
      name: localName,
      raw: trimmed,
    };
  }

  private buildQualifiedNameKey(qName: WsdlQualifiedName | undefined): string {
    if (!qName) {
      return "";
    }
    return `${qName.namespace ?? ""}#${qName.name}`;
  }

  private findChildAddress(portElement: Element): Element | undefined {
    let current = portElement.firstChild;
    while (current) {
      if (current.nodeType === 1) {
        const childElement = current as Element;
        if (
          childElement.localName === "address" &&
          (childElement.namespaceURI === SOAP_11_NS ||
            childElement.namespaceURI === SOAP_12_NS)
        ) {
          return childElement;
        }
      }
      current = current.nextSibling;
    }
    return undefined;
  }

  private findFirstChildElement(
    element: Element,
    namespace: string,
    localName: string,
  ): Element | undefined {
    let current = element.firstChild;
    while (current) {
      if (current.nodeType === 1) {
        const child = current as Element;
        if (child.namespaceURI === namespace && child.localName === localName) {
          return child;
        }
      }
      current = current.nextSibling;
    }
    return undefined;
  }

  private traverseElements(
    element: Element,
    visitor: (element: Element) => void,
  ) {
    visitor(element);
    this.forEachChildElement(element, (child) =>
      this.traverseElements(child, visitor),
    );
  }

  private forEachChildElement(
    element: Element,
    visitor: (element: Element) => void,
  ) {
    let current = element.firstChild;
    while (current) {
      if (current.nodeType === 1) {
        visitor(current as Element);
      }
      current = current.nextSibling;
    }
  }

  private deduplicateEndpoints(endpoints: WsdlEndpoint[]): WsdlEndpoint[] {
    const map = new Map<string, WsdlEndpoint>();
    endpoints.forEach((endpoint) => {
      const key = `${endpoint.serviceName ?? ""}|${endpoint.endpointName ?? ""}|${endpoint.address ?? ""}`;
      if (!map.has(key)) {
        map.set(key, endpoint);
      }
    });
    return Array.from(map.values());
  }
}
