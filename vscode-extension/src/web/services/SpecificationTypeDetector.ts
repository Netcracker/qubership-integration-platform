import { DOMParser } from "@xmldom/xmldom";
import { isScalar, parseDocument } from "yaml";
import { ApiSpecificationType } from "../api-services/importApiTypes";
import { normalizePath } from "../api-services/pathUtils";
import { decodeXmlSource } from "../api-services/parsers/soap/xmlSource";
import { parseStructuredContent } from "../api-services/parsers/structuredContentParser";

export interface SourceProtocol {
  format: ApiSpecificationType;
  protocol: ApiSpecificationType;
}

/**
 * Single source of truth for specification content detection: structured
 * parsing, OpenAPI/Swagger/AsyncAPI recognition, spec-version extraction, and
 * async-protocol resolution. Consolidates logic that was previously duplicated
 * across SpecificationProcessorService, SpecificationImportService and
 * ProtocolDetectorService (mirroring the backend's single ProtocolExtractionService).
 */
export class SpecificationTypeDetector {
  private static readonly ASYNC_PROTOCOL_MAP: Record<
    string,
    ApiSpecificationType
  > = {
    amqp: ApiSpecificationType.AMQP,
    amqps: ApiSpecificationType.AMQP,
    rabbit: ApiSpecificationType.AMQP,
    rabbitmq: ApiSpecificationType.AMQP,
    mqtt: ApiSpecificationType.MQTT,
    mqtts: ApiSpecificationType.MQTT,
    kafka: ApiSpecificationType.KAFKA,
    "kafka-secure": ApiSpecificationType.KAFKA,
    "kafka-streams": ApiSpecificationType.KAFKA,
    redis: ApiSpecificationType.REDIS,
    nats: ApiSpecificationType.NATS,
    soap: ApiSpecificationType.SOAP,
    http: ApiSpecificationType.HTTP,
    https: ApiSpecificationType.HTTP,
  };

  static fileExtension(name: string): string {
    const dot = name.lastIndexOf(".");
    return dot === -1 ? "" : name.slice(dot).toLowerCase();
  }

  static detectByExtension(extension: string): ApiSpecificationType | null {
    switch (extension) {
      case ".wsdl": return ApiSpecificationType.SOAP;
      case ".graphql":
      case ".graphqls":
      case ".gql": return ApiSpecificationType.GRAPHQL;
      case ".proto": return ApiSpecificationType.GRPC;
      default: return null;
    }
  }

  static isWsdlContent(content: string): boolean {
    const wsdl11 = "http://schemas.xmlsoap.org/wsdl/";
    const wsdl20 = "http://www.w3.org/ns/wsdl";
    if (!content.trimStart().startsWith("<") ||
        !(content.includes(wsdl11) || content.includes(wsdl20))) {
      return false;
    }
    const document = new DOMParser({ errorHandler: () => {} }).parseFromString(content, "text/xml");
    const namespace = document?.documentElement?.namespaceURI;
    return namespace === wsdl11 || namespace === wsdl20;
  }

  static async detectSource(
    file: File,
    cache: Map<string, Promise<string>>,
  ): Promise<SourceProtocol | null> {
    const extension = this.fileExtension(file.name);
    if (extension === ".xsd") {
      return null;
    }
    const byExtension = this.detectByExtension(extension);
    if (byExtension) {
      return { format: byExtension, protocol: byExtension };
    }
    const content = await this.readSource(file, cache);
    if (!content) {
      return null;
    }
    if (this.isWsdlContent(content)) {
      return { format: ApiSpecificationType.SOAP, protocol: ApiSpecificationType.SOAP };
    }
    const parsed = this.parse(content);
    const format = this.detectStructuredType(parsed);
    return format === null ? null : {
      format,
      protocol: format === ApiSpecificationType.ASYNC ? this.detectAsyncProtocol(parsed) : format,
    };
  }

  static readSource(file: File, cache?: Map<string, Promise<string>>): Promise<string> {
    const read = () => file.arrayBuffer().then((bytes) => this.decodeSource(file.name, new Uint8Array(bytes)));
    if (!cache) {
      return read();
    }
    const key = normalizePath(file.name);
    let content = cache.get(key);
    if (!content) {
      content = read();
      cache.set(key, content);
    }
    return content;
  }

  static decodeSource(name: string, bytes: Uint8Array): string {
    if (/\.(wsdl|xsd|xml)$/i.test(name) ||
        bytes[0] === 0xff && bytes[1] === 0xfe ||
        bytes[0] === 0xfe && bytes[1] === 0xff ||
        bytes[0] === 0x3c && bytes[1] === 0 ||
        bytes[0] === 0 && bytes[1] === 0x3c ||
        new TextDecoder().decode(bytes.subarray(0, 256)).trimStart().startsWith("<")) {
      return decodeXmlSource(bytes);
    }
    return new TextDecoder().decode(bytes);
  }

  /** Parse content as JSON, then YAML. Returns null if both fail. */
  static parse(content: string): any {
    try {
      return parseStructuredContent(content);
    } catch {
      return null;
    }
  }

  static isOpenApiOrSwagger(content: any): boolean {
    return (
      !!content &&
      typeof content === "object" &&
      !!(content.openapi || content.swagger)
    );
  }

  static isAsyncApi(content: any): boolean {
    return (
      !!content &&
      typeof content === "object" &&
      typeof content.asyncapi === "string"
    );
  }

  /** Content-type detection for OpenAPI/Swagger (HTTP) and AsyncAPI (ASYNC). */
  static detectStructuredType(content: any): ApiSpecificationType | null {
    if (this.isAsyncApi(content)) {
      return ApiSpecificationType.ASYNC;
    }
    if (this.isOpenApiOrSwagger(content)) {
      return ApiSpecificationType.HTTP;
    }
    return null;
  }

  /** Spec version from `info.version` for OpenAPI/Swagger/AsyncAPI, else default. */
  static extractSpecVersion(parsed: any, fallback = "1.0.0", rawContent?: string | null): string {
    const version = parsed?.info?.version;
    if (!(parsed?.openapi || parsed?.swagger || parsed?.asyncapi)) {
      return fallback;
    }
    if (typeof version === "string" && version.trim().length > 0) {
      return version;
    }
    if (typeof version === "number" && Number.isFinite(version)) {
      if (rawContent) {
        const scalar = parseDocument(rawContent).getIn(["info", "version"], true);
        if (isScalar(scalar) && scalar.source) {
          return scalar.source;
        }
      }
      return String(version);
    }
    return fallback;
  }

  /**
   * Async protocol name from `info.x-protocol`, or from the servers eligible for
   * the document's active channels and operations.
   */
  static extractAsyncProtocolName(content: any): string | undefined {
    const infoProtocol = content?.info?.["x-protocol"];
    if (typeof infoProtocol === "string" && infoProtocol.trim().length > 0) {
      return infoProtocol;
    }

    const servers = content?.servers;
    if (!servers || typeof servers !== "object") {
      return undefined;
    }

    const serverProtocols = new Map<string, string>();
    for (const [key, server] of Object.entries(servers)) {
      const resolved = this.resolveAsyncServer(content, server);
      const protocol = resolved?.protocol;
      if (typeof protocol === "string" && protocol.trim().length > 0) {
        serverProtocols.set(key, protocol);
      }
    }
    if (serverProtocols.size === 0) {
      return undefined;
    }

    const eligibleKeys = this.collectEligibleAsyncServerKeys(content, serverProtocols);
    if (eligibleKeys.size === 0) {
      return serverProtocols.values().next().value;
    }

    const canonicalToRaw = new Map<string, string>();
    for (const key of eligibleKeys) {
      const raw = serverProtocols.get(key)!;
      const normalized = raw.trim().toLowerCase();
      const canonical = this.ASYNC_PROTOCOL_MAP[normalized] ?? normalized;
      if (!canonicalToRaw.has(canonical)) {
        canonicalToRaw.set(canonical, raw);
      }
    }
    if (canonicalToRaw.size === 1) {
      return canonicalToRaw.values().next().value;
    }
    throw new Error(
      `AsyncAPI specification uses conflicting server protocols (${Array.from(canonicalToRaw.values()).join(", ")}). Use one transport protocol across operations or set info.x-protocol.`,
    );
  }

  /**
   * Returns the declared server keys referenced by active channels and operations,
   * or an empty set when no channels constrain server selection.
   */
  static extractEligibleAsyncServerKeys(content: any): string[] {
    const servers = content?.servers;
    if (!servers || typeof servers !== "object") {
      return [];
    }
    const declared = new Map<string, string>();
    for (const [key, server] of Object.entries(servers)) {
      const resolved = this.resolveAsyncServer(content, server);
      const protocol = resolved?.protocol;
      if (typeof protocol === "string" && protocol.trim().length > 0) {
        declared.set(key, protocol);
      }
    }
    return Array.from(this.collectEligibleAsyncServerKeys(content, declared));
  }

  private static resolveAsyncServer(content: any, server: unknown): any {
    const visited = new Set<string>();
    let current: any = server;
    while (current && typeof current === "object" && typeof current.$ref === "string") {
      const ref: string = current.$ref;
      if (!ref.startsWith("#/") || visited.has(ref)) {
        return undefined;
      }
      visited.add(ref);
      const segments = ref
        .slice(2)
        .split("/")
        .map((segment) => {
          try {
            return decodeURIComponent(segment).replace(/~1/g, "/").replace(/~0/g, "~");
          } catch {
            return segment.replace(/~1/g, "/").replace(/~0/g, "~");
          }
        });
      let node: any = content;
      for (const segment of segments) {
        if (node && typeof node === "object" && Object.prototype.hasOwnProperty.call(node, segment)) {
          node = node[segment];
        } else {
          return undefined;
        }
      }
      current = node;
    }
    return current && typeof current === "object" ? current : undefined;
  }

  private static collectEligibleAsyncServerKeys(
    content: any,
    serverProtocols: Map<string, string>,
  ): Set<string> {
    const activeChannels = this.collectActiveAsyncChannels(content);
    const eligible = new Set<string>();
    if (activeChannels.length === 0) {
      return eligible;
    }
    for (const channel of activeChannels) {
      if (Array.isArray(channel.servers) && channel.servers.length > 0) {
        for (const entry of channel.servers) {
          const key = this.extractAsyncServerKey(entry);
          if (key && serverProtocols.has(key)) {
            eligible.add(key);
          }
        }
      } else {
        for (const key of serverProtocols.keys()) {
          eligible.add(key);
        }
      }
    }
    return eligible;
  }

  private static collectActiveAsyncChannels(content: any): any[] {
    const channelsObj = content?.channels;
    if (!channelsObj || typeof channelsObj !== "object") {
      return [];
    }
    const operationsObj = content?.operations;
    if (operationsObj && typeof operationsObj === "object" && Object.keys(operationsObj).length > 0) {
      const referenced: any[] = [];
      for (const operation of Object.values(operationsObj)) {
        const op = operation as any;
        const channelKey = this.extractAsyncChannelKey(op?.channel?.$ref);
        if (channelKey && Object.prototype.hasOwnProperty.call(channelsObj, channelKey)) {
          const channel = channelsObj[channelKey];
          if (channel && typeof channel === "object") {
            referenced.push(channel);
          }
        }
        const replyKey = this.extractAsyncChannelKey(op?.reply?.channel?.$ref);
        if (replyKey && Object.prototype.hasOwnProperty.call(channelsObj, replyKey)) {
          const replyChannel = channelsObj[replyKey];
          if (replyChannel && typeof replyChannel === "object") {
            referenced.push(replyChannel);
          }
        }
      }
      if (referenced.length > 0) {
        return referenced;
      }
    }
    const allChannels = Object.values(channelsObj).filter(
      (channel) => channel && typeof channel === "object",
    );
    const withOperations = allChannels.filter(
      (channel: any) => channel.publish || channel.subscribe,
    );
    return withOperations.length > 0 ? withOperations : allChannels;
  }

  private static extractAsyncServerKey(entry: unknown): string | undefined {
    if (typeof entry === "string" && entry.trim().length > 0) {
      return entry;
    }
    if (entry && typeof entry === "object" && typeof (entry as any).$ref === "string") {
      const ref: string = (entry as any).$ref;
      if (ref.startsWith("#/servers/")) {
        return decodeURIComponent(ref.slice("#/servers/".length))
          .replace(/~1/g, "/")
          .replace(/~0/g, "~");
      }
    }
    return undefined;
  }

  private static extractAsyncChannelKey(ref: unknown): string | undefined {
    if (typeof ref !== "string") {
      return undefined;
    }
    if (ref.startsWith("#/channels/")) {
      return decodeURIComponent(ref.slice("#/channels/".length))
        .replace(/~1/g, "/")
        .replace(/~0/g, "~");
    }
    return ref;
  }

  /** Map a protocol name to a specification type (defaults to ASYNC). */
  static mapAsyncProtocolToType(
    protocol: string | undefined,
  ): ApiSpecificationType {
    if (!protocol) {
      return ApiSpecificationType.ASYNC;
    }
    return (
      this.ASYNC_PROTOCOL_MAP[protocol.trim().toLowerCase()] ??
      ApiSpecificationType.ASYNC
    );
  }

  /** Resolve the concrete async specification type directly from content. */
  static detectAsyncProtocol(content: any): ApiSpecificationType {
    return this.mapAsyncProtocolToType(this.extractAsyncProtocolName(content));
  }
}
