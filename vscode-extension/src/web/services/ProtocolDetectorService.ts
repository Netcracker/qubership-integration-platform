import { BlobReader, ZipReader, type FileEntry } from "@zip.js/zip.js";
import * as path from "path";
import { normalizePath } from "../api-services/pathUtils";
import { ApiSpecificationType } from "../api-services/importApiTypes";
import { FileParserService } from "./FileParserService";
import { SpecificationTypeDetector } from "./SpecificationTypeDetector";

export interface ExtractedInputGroup {
  kind: "archive" | "loose";
  archiveName?: string;
  files: File[];
}

const ZIP_ENTRY_LIMIT = 1024;
const ZIP_EXPANDED_LIMIT = 100 * 1024 * 1024;

class ZipImportError extends Error {}

export class ProtocolDetectorService {
  private static readonly ARCHIVE_EXTENSIONS = [
    ".zip",
    ".tar",
    ".gz",
    ".rar",
    ".7z",
  ];
  private static readonly GRAPHQL_KEYWORDS = [
    "type ",
    "interface ",
    "union ",
    "enum ",
    "input ",
    "scalar ",
    "directive ",
    "extend ",
    "schema ",
    "query",
    "mutation",
    "subscription",
  ];

  /**
   * Detects operation protocol from files
   */
  static async getOperationProtocol(
    files: File[],
  ): Promise<ApiSpecificationType> {
    if (!files || files.length === 0) {
      return ApiSpecificationType.HTTP;
    }

    const extractedFiles = await this.extractArchives(files);

    for (const file of extractedFiles) {
      const protocol = await this.detectProtocolFromFile(file);
      if (protocol) {
        return protocol;
      }
    }

    return ApiSpecificationType.HTTP;
  }

  /**
   * Detects protocol from single file
   */
  static async detectProtocolFromFile(
    file: File,
  ): Promise<ApiSpecificationType | null> {
    if (!file || !file.name) {
      return null;
    }

    const fileName = file.name.toLowerCase();
    const fileExtension = path.extname(fileName).toLowerCase();

    // Detection by file extension
    const extensionProtocol = this.detectProtocolByExtension(
      fileName,
      fileExtension,
    );
    if (extensionProtocol) {
      return extensionProtocol;
    }

    // For JSON and YAML files, analyze content
    if ([".json", ".yaml", ".yml"].includes(fileExtension)) {
      return await this.analyzeFileContent(file);
    }

    return null;
  }

  /**
   * Detects protocol by file extension
   */
  private static detectProtocolByExtension(
    fileName: string,
    extension: string,
  ): ApiSpecificationType | null {
    if (extension === ".wsdl" || fileName.includes("wsdl")) {
      return ApiSpecificationType.SOAP;
    } else if (extension === ".xml") {
      return ApiSpecificationType.SOAP;
    } else if (
      extension === ".graphql" ||
      extension === ".graphqls" ||
      extension === ".gql"
    ) {
      return ApiSpecificationType.GRAPHQL;
    } else if (extension === ".proto") {
      return ApiSpecificationType.GRPC;
    }

    return null;
  }

  /**
   * Analyzes file content to determine protocol
   */
  private static async analyzeFileContent(
    file: File,
  ): Promise<ApiSpecificationType | null> {
    try {
      if (!FileParserService.hasTextMethod(file)) {
        return this.detectProtocolFromFileName(file.name);
      }

      const { content } = await FileParserService.parseFileContent(file);

      // Check for OpenAPI/Swagger
      if (this.isOpenApiSpec(content)) {
        return ApiSpecificationType.HTTP;
      }

      // Check for AsyncAPI
      if (this.isAsyncApiSpec(content)) {
        return this.determineAsyncProtocol(content);
      }

      // Check for GraphQL (for JSON files)
      if (file.name.toLowerCase().endsWith(".json")) {
        const textContent = await FileParserService.readFileText(file);
        if (this.isGraphQLSpec(textContent)) {
          return ApiSpecificationType.GRAPHQL;
        }
      }
    } catch (error) {
      return this.detectProtocolFromFileName(file.name);
    }

    return null;
  }

  /**
   * Fallback protocol detection from filename
   */
  private static detectProtocolFromFileName(
    fileName: string,
  ): ApiSpecificationType | null {
    const lowerFileName = fileName.toLowerCase();

    if (lowerFileName.includes("asyncapi")) {
      return ApiSpecificationType.ASYNC;
    } else if (
      lowerFileName.includes("openapi") ||
      lowerFileName.includes("swagger")
    ) {
      return ApiSpecificationType.HTTP;
    } else if (lowerFileName.includes("graphql")) {
      return ApiSpecificationType.GRAPHQL;
    }

    return null;
  }

  /**
   * Checks if content is OpenAPI/Swagger specification
   */
  private static isOpenApiSpec(content: any): boolean {
    return SpecificationTypeDetector.isOpenApiOrSwagger(content);
  }

  /**
   * Checks if content is AsyncAPI specification
   */
  private static isAsyncApiSpec(content: any): boolean {
    return SpecificationTypeDetector.isAsyncApi(content);
  }

  /**
   * Determines specific AsyncAPI protocol
   */
  private static determineAsyncProtocol(content: any): ApiSpecificationType {
    return SpecificationTypeDetector.detectAsyncProtocol(content);
  }

  /**
   * Checks if content is GraphQL specification
   */
  private static isGraphQLSpec(content: string): boolean {
    const lowerContent = content.toLowerCase();
    let keywordCount = 0;

    for (const keyword of this.GRAPHQL_KEYWORDS) {
      if (lowerContent.includes(keyword)) {
        keywordCount++;
      }
    }

    return keywordCount >= 2;
  }

  /**
   * Checks if file is archive
   */
  static isArchiveFile(fileName: string): boolean {
    const extension = path.extname(fileName).toLowerCase();
    return this.ARCHIVE_EXTENSIONS.includes(extension);
  }

  static isZip(file: File): boolean {
    return file.name.toLowerCase().endsWith(".zip") || file.type === "application/x-zip-compressed";
  }

  static async extractArchiveGroups(files: File[]): Promise<ExtractedInputGroup[]> {
    const groups: ExtractedInputGroup[] = [];
    const loose: File[] = [];
    for (const file of files ?? []) {
      if (!file) {
        continue;
      }
      if (!this.isZip(file)) {
        loose.push(file);
        continue;
      }
      try {
        groups.push({ kind: "archive", archiveName: file.name, files: await this.readZip(file) });
      } catch (error) {
        throw this.zipReadError(file.name, error);
      }
    }
    if (loose.length > 0) {
      groups.push({ kind: "loose", files: loose });
    }
    return groups;
  }

  private static async readZip(file: File): Promise<File[]> {
    const reader = new ZipReader(new BlobReader(file), { useWebWorkers: false, checkCrc32: true });
    const tooLarge = () => new ZipImportError(
      `ZIP archive "${file.name}" exceeds ${ZIP_ENTRY_LIMIT} entries or 100 MiB of expanded data. ` +
      "Remove unused files and retry. If the archive contains several API definitions, " +
      "upload each definition with its dependencies in a separate archive.",
    );
    try {
      const entries: Array<{ name: string; entry: FileEntry }> = [];
      let count = 0;
      let declaredBytes = 0;
      for await (const entry of reader.getEntriesGenerator()) {
        if (++count > ZIP_ENTRY_LIMIT) {
          throw tooLarge();
        }
        if (entry.directory) {
          continue;
        }
        if (entry.encrypted) {
          throw new ZipImportError(`ZIP archive "${file.name}" is password-protected. Create a ZIP without a password and retry.`);
        }
        if (entry.compressionMethod !== 0 && entry.compressionMethod !== 8) {
          throw new ZipImportError(`ZIP archive "${file.name}" uses an unsupported compression method. Create a ZIP with Deflate compression or no compression and retry.`);
        }
        declaredBytes += entry.uncompressedSize;
        if (!Number.isSafeInteger(declaredBytes) || declaredBytes > ZIP_EXPANDED_LIMIT) {
          throw tooLarge();
        }
        const name = normalizePath(entry.filename);
        if (!name) {
          throw new ZipImportError(`ZIP archive "${file.name}" contains an entry without a source path. Recreate the archive and retry.`);
        }
        entries.push({ name, entry });
      }

      const files = new Map<string, File>();
      let expandedBytes = 0;
      for (const { name, entry } of entries) {
        const chunks: Uint8Array<ArrayBuffer>[] = [];
        await entry.getData(new WritableStream<Uint8Array>({
          write(chunk) {
            expandedBytes += chunk.byteLength;
            if (expandedBytes > ZIP_EXPANDED_LIMIT) {
              throw tooLarge();
            }
            chunks.push(Uint8Array.from(chunk));
          },
        }));
        const source = new File(chunks, name);
        if (path.posix.basename(name).startsWith("._")) {
          const header = await source.slice(0, 4).arrayBuffer();
          if (header.byteLength === 4 && new DataView(header).getUint32(0) === 0x00051607) {
            continue;
          }
        }
        const previous = files.get(name);
        if (!previous) {
          files.set(name, source);
        } else {
          const left = new Uint8Array(await previous.arrayBuffer());
          const right = new Uint8Array(await source.arrayBuffer());
          if (left.length !== right.length || left.some((byte, index) => byte !== right[index])) {
            throw new ZipImportError(`ZIP archive "${file.name}" contains conflicting copies of "${name}". Keep one copy and upload the ZIP again.`);
          }
        }
      }
      return [...files.values()];
    } finally {
      await reader.close();
    }
  }

  private static zipReadError(archiveName: string, error: unknown): Error {
    if (error instanceof ZipImportError) {
      return error;
    }
    const message = error instanceof Error ? error.message : String(error);
    if (/encrypted/i.test(message)) {
      return new Error(
        `ZIP archive "${archiveName}" is password-protected. Create a ZIP without a password and retry.`,
      );
    }
    if (/unsupported compression/i.test(message)) {
      return new Error(`ZIP archive "${archiveName}" uses an unsupported compression method. Create a ZIP with Deflate compression or no compression and retry.`);
    }
    if (/zip format|central directory|local file header|signature|crc32|uncompressed size/i.test(message)) {
      return new Error(
        `ZIP archive "${archiveName}" is incomplete or damaged. Download it again or create a new ZIP and retry.`,
      );
    }
    return new Error(`Cannot read ZIP archive "${archiveName}".`);
  }

  static async extractArchives(files: File[]): Promise<File[]> {
    const groups = await this.extractArchiveGroups(files);
    return groups.flatMap((group) => group.files);
  }

  /**
   * Gets supported extensions for protocol
   */
  static getSupportedExtensions(protocol: ApiSpecificationType): string[] {
    const extensionMap: Record<ApiSpecificationType, string[]> = {
      [ApiSpecificationType.HTTP]: [".json", ".yaml", ".yml"],
      [ApiSpecificationType.SOAP]: [".wsdl", ".xsd"],
      [ApiSpecificationType.GRAPHQL]: [".graphql", ".graphqls", ".gql", ".json"],
      [ApiSpecificationType.GRPC]: [".proto"],
      [ApiSpecificationType.ASYNC]: [".json", ".yaml", ".yml"],
      [ApiSpecificationType.KAFKA]: [".json", ".yaml", ".yml"],
      [ApiSpecificationType.AMQP]: [".json", ".yaml", ".yml"],
      [ApiSpecificationType.MQTT]: [".json", ".yaml", ".yml"],
      [ApiSpecificationType.REDIS]: [".json", ".yaml", ".yml"],
      [ApiSpecificationType.NATS]: [".json", ".yaml", ".yml"],
    };

    return extensionMap[protocol] || [".json", ".yaml", ".yml"];
  }
}
