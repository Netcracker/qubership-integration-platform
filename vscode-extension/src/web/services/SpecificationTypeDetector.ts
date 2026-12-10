import { DOMParser } from "@xmldom/xmldom";
import { isScalar, parseDocument } from "yaml";
import { ApiSpecificationType } from "../api-services/importApiTypes";
import { normalizePath } from "../api-services/pathUtils";
import { decodeXmlSource } from "../api-services/parsers/soap/xmlSource";
import { parseStructuredContent } from "../api-services/parsers/structuredContentParser";
import { asyncPointerSegment, isObject, resolveAsyncReference, resolveAsyncV3Operations } from "../api-services/parsers/async/asyncJsonUtils";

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
    serviceProtocol?: string,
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
      protocol: format === ApiSpecificationType.ASYNC ? this.detectAsyncProtocol(parsed, serviceProtocol, file.name) : format,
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

  static extractAsyncProtocolName(content: any, serviceProtocol?: string, sourceName?: string): string | undefined {
    return this.selectAsyncServers(content, serviceProtocol, sourceName).protocol;
  }

  /** Lists the declared servers that supply environments for the selected transport. */
  static extractEligibleAsyncServerKeys(content: any): string[] {
    return this.selectAsyncServers(content).servers.map(({ name }) => name);
  }

  static extractAsyncEnvironmentServers(content: any, serviceProtocol?: string, sourceName?: string) {
    const { protocol, servers } = this.selectAsyncServers(content, serviceProtocol, sourceName);
    return { protocol, servers: servers.map(({ name, url }) => ({ name, url })) };
  }

  private static selectAsyncServers(
    content: any,
    serviceProtocol?: string,
    sourceName?: string,
  ): { protocol?: string; servers: Array<{ name: string; url?: string }> } {
    const hint = this.canonicalAsyncProtocol(content?.info?.["x-protocol"]);
    const expected = this.canonicalAsyncProtocol(serviceProtocol);
    const servers: Array<{ name: string; protocol: string; url?: string }> = [];
    if (isObject(content?.servers)) {
      for (const [name, rawServer] of Object.entries(content.servers)) {
        const server = resolveAsyncReference(content, rawServer, sourceName, `/servers/${asyncPointerSegment(name)}`);
        if (!isObject(server)) {
          continue;
        }
        const protocol = this.canonicalAsyncProtocol(server.protocol);
        if (protocol) {
          const url = server.url ?? (typeof server.host === "string" ? server.host + (server.pathname ?? "") : undefined);
          servers.push({ name, protocol, url });
        }
      }
    }

    const channels = this.collectActiveAsyncChannels(content, sourceName);
    const restrictedKeys = new Set<string>(channels.flatMap((channel) =>
      Array.isArray(channel.servers) ? channel.servers.map((entry: unknown) => this.extractAsyncServerKey(entry)) : [],
    ).filter((key): key is string => key !== undefined));
    const restricted = servers.filter(({ name }) => restrictedKeys.has(name));
    const restrictedTransports = new Set(restricted.map(({ protocol }) => protocol));
    if (restrictedTransports.size > 1) {
      this.rejectConflictingProtocols(restricted, sourceName);
    }
    if (restricted.length) {
      const protocol = restricted[0].protocol;
      const unrestricted = channels.some((channel) => !Array.isArray(channel.servers) || channel.servers.length === 0);
      return { protocol, servers: unrestricted ? servers.filter((server) => server.protocol === protocol) : restricted };
    }

    const declaredTransports = new Set(servers.map(({ protocol }) => protocol));
    const preference = [expected, hint].find((candidate) => candidate !== undefined && declaredTransports.has(candidate));
    const v3 = String(content?.asyncapi ?? "").startsWith("3.");
    if (!preference && v3 && declaredTransports.size > 1 && channels.length > 0) {
      this.rejectConflictingProtocols(servers, sourceName);
    }
    const mainProtocol = v3 ? undefined : servers.find(({ name }) => name === "main")?.protocol;
    const protocol = preference ?? mainProtocol ?? servers[0]?.protocol ?? hint;
    return { protocol, servers: servers.filter((server) => server.protocol === protocol) };
  }

  private static rejectConflictingProtocols(servers: Array<{ name: string; protocol: string }>, sourceName?: string): never {
    const declared = servers.map(({ name, protocol }) => `"${name}" (${protocol.toUpperCase()})`).join(", ");
    const subject = sourceName ? `AsyncAPI file "${sourceName}"` : "The AsyncAPI specification";
    throw new Error(
      `${subject} uses conflicting server protocols in ${declared}. Use one transport protocol per API or split the specification.`,
    );
  }

  private static canonicalAsyncProtocol(protocol: unknown): string | undefined {
    if (typeof protocol !== "string" || !protocol.trim()) {
      return undefined;
    }
    const normalized = protocol.trim().toLowerCase();
    return this.ASYNC_PROTOCOL_MAP[normalized]?.toLowerCase() ?? normalized;
  }

  private static collectActiveAsyncChannels(content: any, sourceName?: string): Array<Record<string, any>> {
    if (String(content?.asyncapi ?? "").startsWith("3.") && isObject(content?.operations)) {
      return resolveAsyncV3Operations(content, sourceName).flatMap(([name, operation]) => {
        const path = `/operations/${asyncPointerSegment(name)}`;
        return [resolveAsyncReference(content, operation.channel, sourceName, `${path}/channel`),
          resolveAsyncReference(content, operation.reply?.channel, sourceName, `${path}/reply/channel`)].filter(isObject);
      });
    }
    const channels = Object.entries(content?.channels ?? {}).flatMap(([name, channel]) => {
      const resolved = resolveAsyncReference(content, channel, sourceName, `/channels/${asyncPointerSegment(name)}`);
      return isObject(resolved) ? [resolved] : [];
    });
    const withOperations = channels.filter((channel) => channel.publish || channel.subscribe);
    return withOperations.length > 0 ? withOperations : channels;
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
  static detectAsyncProtocol(content: any, serviceProtocol?: string, sourceName?: string): ApiSpecificationType {
    return this.mapAsyncProtocolToType(this.extractAsyncProtocolName(content, serviceProtocol, sourceName));
  }
}
