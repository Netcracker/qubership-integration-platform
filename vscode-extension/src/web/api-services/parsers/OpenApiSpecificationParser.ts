import { sourceUrl } from "./openApiSourceDocuments";

import { CipSpecificationGenerator } from "../../services/CipSpecificationGenerator";
import {
  bundleOpenApiSources,
  supportsReferenceSiblingsVersion,
  type OpenApiSourceCache,
} from "./bundleOpenApiSources";
import { ContentParser } from "./ContentParser";
import type { OpenApiData, OpenApiOperationLocation } from "./parserTypes";

export class OpenApiSpecificationParser {
  private static readonly OPENAPI_32_VERSION_PREFIX = "3.2";
  private static readonly OPENAPI_31_FALLBACK_VERSION = "3.1.0";

  /**
   * Parses an OpenAPI or Swagger document.
   *
   * Pass `documents`, `operation`, or `sourceCache` to bundle references. An empty
   * `documents` array bundles references within the root document. A `rootPath` alone
   * returns the parsed document with its references intact. Paths in `documents` and
   * `rootPath` share the API source directory. With `operation`, bundling follows
   * only references reachable from that operation.
   *
   * OpenAPI 3.2 documents are rewritten to `3.1.0` so the 3.1 parser can process them. When
   * `warnings` is provided, a compatibility notice is appended to that array while the parsed
   * 3.1 model is returned.
   */
  static async parseOpenApiContent(
    content: string,
    warnings?: string[],
    rootPath?: string,
    documents?: Array<{ path: string; text: string }>,
    operation?: OpenApiOperationLocation,
    sourceCache?: OpenApiSourceCache,
  ): Promise<OpenApiData> {
    const resolvedRootPath = rootPath ?? "openapi.yaml";
    const cachedRoot = sourceCache
      ? sourceCache.getParsed(sourceUrl(resolvedRootPath))
      : undefined;
    const specData = cachedRoot?.ok
      ? supportsReferenceSiblingsVersion(cachedRoot.value.openapi)
        ? { ...cachedRoot.value }
        : structuredClone(cachedRoot.value)
      : ContentParser.parseContentWithErrorHandling(
          content,
          "OpenApiSpecificationParser",
        );

    // Validate that it's an OpenAPI/Swagger spec
    if (!specData.openapi && !specData.swagger) {
      throw new Error("Not a valid OpenAPI or Swagger specification");
    }

    this.normalizeUnsupportedOpenApiVersion(specData, warnings);

    // Basic validation
    this.validateOpenApiSpec(specData);

    if (documents === undefined && operation === undefined && sourceCache === undefined) {
      return specData as OpenApiData;
    }

    return await bundleOpenApiSources(
      specData as OpenApiData,
      resolvedRootPath,
      documents ?? [],
      operation,
      sourceCache,
    );
  }

  /**
   * Bridges OpenAPI 3.2 onto the 3.1 import path: rewrites the `openapi`
   * version to 3.1.0 and records a warning. Mirrors the runtime-catalog
   * backend (SwaggerSpecificationParser) so offline imports stay byte-compatible
   * with the online import. 3.2-only constructs (the QUERY method, `$self`,
   * extended mediaType keys) degrade gracefully: the QUERY method is dropped
   * because it is absent from `OPENAPI_HTTP_METHODS`.
   */
  private static normalizeUnsupportedOpenApiVersion(
    spec: any,
    warnings?: string[],
  ): void {
    const version =
      typeof spec?.openapi === "string" ? (spec.openapi as string) : "";
    if (!version.startsWith(this.OPENAPI_32_VERSION_PREFIX)) {
      return;
    }
    spec.openapi = this.OPENAPI_31_FALLBACK_VERSION;
    warnings?.push(
      `OpenAPI ${version} imported with the 3.1 parser. 3.2-only features may be dropped.`,
    );
  }

  /**
   * Basic validation of OpenAPI/Swagger specification
   */
  private static validateOpenApiSpec(spec: any): void {
    // Check required fields
    if (!spec.info) {
      throw new Error('OpenAPI specification must have an "info" object');
    }

    if (!spec.info.title) {
      throw new Error('OpenAPI specification "info" must have a "title" field');
    }

    if (!spec.info.version) {
      throw new Error(
        'OpenAPI specification "info" must have a "version" field',
      );
    }

    // Check version format
    if (spec.openapi && !spec.openapi.match(/^\d+\.\d+\.\d+$/)) {
      console.warn(
        "[OpenApiSpecificationParser] OpenAPI version format may be invalid:",
        spec.openapi,
      );
    }

    if (spec.swagger && !spec.swagger.match(/^\d+\.\d+$/)) {
      console.warn(
        "[OpenApiSpecificationParser] Swagger version format may be invalid:",
        spec.swagger,
      );
    }

    // Check paths
    if (!spec.paths || Object.keys(spec.paths).length === 0) {
      console.warn(
        "[OpenApiSpecificationParser] OpenAPI specification has no paths defined",
      );
    }
  }

  /**
   * Create operations from OpenAPI data using CipSpecificationGenerator
   */
  static createOperationsFromOpenApi(
    openApiData: OpenApiData,
    specificationId: string,
    operation?: OpenApiOperationLocation,
    metadataOnly = false,
  ): any[] {
    const operations = CipSpecificationGenerator.buildOperationsFromOpenApi(
      openApiData,
      specificationId,
      operation,
      metadataOnly,
    );

    return operations.map((operation: any) => ({
      ...operation,
      id: `${specificationId}-${operation.name}`,
    }));
  }

  /**
   * Extract address from OpenAPI/Swagger data
   */
  static extractAddressFromOpenApiData(
    openApiData: OpenApiData,
  ): string | null {
    // For Swagger 2.0
    if (openApiData.swagger) {
      const specData = openApiData as any;
      const host = specData.host;
      const basePath = specData.basePath || "";
      const schemes = specData.schemes || ["https"];
      const scheme = schemes[0];

      if (host) {
        return `${scheme}://${host}${basePath}`;
      }
    }

    // For OpenAPI 3.x
    if (openApiData.openapi) {
      const servers = openApiData.servers;
      if (servers && servers.length > 0) {
        return servers[0].url;
      }
    }

    return null;
  }
}
