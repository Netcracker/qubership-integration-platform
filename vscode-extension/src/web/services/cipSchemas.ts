export const CONF_MODEL_BASE_URL =
  "http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/"; // NOSONAR - JSON Schema identifier, never fetched

export const CIP_SCHEMA_URLS = {
  SPECIFICATION: `${CONF_MODEL_BASE_URL}specification`,
  SPECIFICATION_GROUP: `${CONF_MODEL_BASE_URL}specification-group`,
  SERVICE: `${CONF_MODEL_BASE_URL}service`,
  CHAIN: `${CONF_MODEL_BASE_URL}chain`,
} as const;

export const CIP_DOCUMENT_SCHEMA_URLS = {
  ...CIP_SCHEMA_URLS,
  API: `${CONF_MODEL_BASE_URL}api`,
  API_GROUP: `${CONF_MODEL_BASE_URL}api-group`,
  EXTERNAL_SERVICE: `${CONF_MODEL_BASE_URL}external-service`,
  INTERNAL_SERVICE: `${CONF_MODEL_BASE_URL}internal-service`,
  IMPLEMENTED_SERVICE: `${CONF_MODEL_BASE_URL}implemented-service`,
} as const;

export type CipSchemaType = keyof typeof CIP_SCHEMA_URLS;
export type CipDocumentSchemaType = keyof typeof CIP_DOCUMENT_SCHEMA_URLS;

export function getCipSchemaType(schemaUrl: string): CipSchemaType | null {
  const type = getCipDocumentSchemaType(schemaUrl);
  return type && Object.prototype.hasOwnProperty.call(CIP_SCHEMA_URLS, type) ? type as CipSchemaType : null;
}

export function getCipDocumentSchemaType(schemaUrl: string): CipDocumentSchemaType | null {
  const canonicalUrl = typeof schemaUrl === "string" ? schemaUrl.split(/[?#]/, 1)[0] : undefined;
  for (const [type, url] of Object.entries(CIP_DOCUMENT_SCHEMA_URLS)) {
    const stem = url.slice(CONF_MODEL_BASE_URL.length);
    if (
      canonicalUrl === url ||
      canonicalUrl === `http://qubership.org/schemas/product/qip/${stem}.schema.yaml`
    ) {
      return type as CipDocumentSchemaType;
    }
  }
  return null;
}

export function isCipSchema(schemaUrl: string): boolean {
  return getCipSchemaType(schemaUrl) !== null;
}

export function getSchemaUrl(type: CipSchemaType): string {
  return CIP_SCHEMA_URLS[type];
}
