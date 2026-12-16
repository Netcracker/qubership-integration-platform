import { createOpenApiSourceCache } from "./openApiSourceDocuments";

import { fileApi } from "../../response/file/fileApiProvider";
import { extractFilename } from "../../response/file/fileExtensions";
import {
  apiRootSource,
  apiSources,
  isApiFile,
  isFileNotFound,
  resourceUri,
  ServiceFile,
} from "../../response/file/serviceFiles";
import { SpecificationTypeDetector } from "../../services/SpecificationTypeDetector";
import { SpecificationProcessorService } from "../SpecificationProcessorService";
import { ApiSpecificationType, protocolByFormat } from "../importApiTypes";

export async function operationSources(
  api: ServiceFile,
  operation: { id: string },
  processor: SpecificationProcessorService,
) {
  const content = api.document.content;
  const sources = apiSources(api);
  if (isApiFile(api)) {
    const markedRoots = sources.filter(({ root }) => root);
    if (["openapi", "wsdl", "asyncapi"].includes(content.specificationType) && markedRoots.length > 1) {
      const format =
        content.specificationType === "openapi"
          ? "OpenAPI"
          : content.specificationType === "wsdl"
            ? "WSDL"
            : "AsyncAPI";
      throw new Error(
        `API "${api.document.id}" has multiple ${format} roots. Mark only one source as the root.`,
      );
    }
    if (content.specificationType === "asyncapi" && sources.length > 1 && markedRoots.length === 0) {
      throw new Error(
        `API "${api.document.id}" has multiple AsyncAPI sources and no root. Mark one source as the root.`,
      );
    }
  }
  const root = apiRootSource(sources);
  if (!root) {
    const apiFile = extractFilename(api.uri);
    throw new Error(
      `API "${api.document.id}" has no specification source file for operation ${operation.id}. Restore the source file under the service resources directory, add its relative path to content.specifications in ${apiFile}, and reopen the operation.`,
    );
  }
  const separator = root.path.indexOf("/");
  const directory = separator >= 0 ? root.path.slice(0, separator + 1) : "";
  const prefix = sources.every(({ path }) => path.startsWith(directory)) ? directory : "";
  const openApiReadErrors = new Map<string, Error>();
  const wsdlReadErrors = new Map<string, Error>();
  async function readSource(source: typeof root, companionProtocol?: ApiSpecificationType) {
    try {
      const uri = resourceUri(api.uri, source.path);
      const xml = content.specificationType === "wsdl" || /\.(wsdl|xsd|xml)$/i.test(source.path);
      const name = source.path.slice(prefix.length);
      if (xml) {
        const bytes = await fileApi.readFileBytes(uri);
        return new File([Uint8Array.from(bytes)], name);
      }
      return new File([await fileApi.readFileContent(uri)], name);
    } catch (error) {
      if (
        isFileNotFound(error) &&
        (companionProtocol === ApiSpecificationType.HTTP ||
          companionProtocol === ApiSpecificationType.GRAPHQL ||
          companionProtocol === ApiSpecificationType.SOAP)
      ) {
        return undefined;
      }
      const failure = new Error(
        `Cannot read source "${source.path}" for operation ${operation.id}: ` +
          `${error instanceof Error ? error.message : String(error)}`,
      );
      if (companionProtocol === ApiSpecificationType.HTTP) {
        const advice =
          error instanceof Error && "code" in error && error.code === "NoPermissions"
            ? "The workspace denied read access. Restore access and reopen the operation."
            : "Check that the file is available and reopen the operation.";
        openApiReadErrors.set(
          source.path.slice(prefix.length),
          new Error(`Cannot read OpenAPI source "${source.path}" for operation "${operation.id}". ${advice}`),
        );
        return undefined;
      }
      if (companionProtocol === ApiSpecificationType.SOAP) {
        wsdlReadErrors.set(
          source.path.slice(prefix.length),
          new Error(
            `Cannot read WSDL dependency "${source.path}". Restore access to the file, then reopen the operation.`,
          ),
        );
        return undefined;
      }
      throw failure;
    }
  }

  const main = (await readSource(root))!;
  async function load() {
    const contentCache = new Map<string, Promise<string>>();
    const raw = await SpecificationTypeDetector.readSource(main, contentCache);
    const format: keyof typeof protocolByFormat = isApiFile(api)
      ? content.specificationType
      : processor.getSpecificationFormat(main, raw, SpecificationTypeDetector.parse(raw));
    const protocol = protocolByFormat[format];
    if (!protocol) {
      throw new Error(`Unknown specification type "${format}"`);
    }
    const files = (
      await Promise.all(
        sources.map((source) => (source === root ? Promise.resolve(main) : readSource(source, protocol))),
      )
    ).filter((file) => file !== undefined);
    const strictWsdl = isApiFile(api) && protocol === ApiSpecificationType.SOAP;
    const openApiCache = openApiReadErrors.size
      ? createOpenApiSourceCache(
          await Promise.all(
            files.map(async (file) => ({
              path: file.name,
              text: await SpecificationTypeDetector.readSource(file, contentCache),
            })),
          ),
          openApiReadErrors,
        )
      : undefined;
    return {
      main,
      raw,
      format,
      protocol,
      options: {
        allFiles: files,
        contentCache,
        openApiCache,
        wsdlReadErrors,
        requireImports: strictWsdl,
        strictWsdlPaths: strictWsdl,
        allowFlatWsdlSources:
          strictWsdl && sources.every(({ path }) => !path.slice(prefix.length).includes("/")),
      },
    };
  }
  return { root, load };
}
