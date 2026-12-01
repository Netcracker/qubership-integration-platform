export type CipSchemaType =
  | "API"
  | "API_GROUP"
  | "EXTERNAL_SERVICE"
  | "INTERNAL_SERVICE"
  | "IMPLEMENTED_SERVICE"
  | "SPECIFICATION"
  | "SPECIFICATION_GROUP"
  | "SERVICE"
  | "CHAIN";

export const CONF_MODEL_BASE_URL =
  "http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/"; // NOSONAR - JSON Schema identifier, never fetched

export const CIP_SCHEMA_URLS = {
  API: `${CONF_MODEL_BASE_URL}api`,
  API_GROUP: `${CONF_MODEL_BASE_URL}api-group`,
  EXTERNAL_SERVICE: `${CONF_MODEL_BASE_URL}external-service`,
  INTERNAL_SERVICE: `${CONF_MODEL_BASE_URL}internal-service`,
  IMPLEMENTED_SERVICE: `${CONF_MODEL_BASE_URL}implemented-service`,
  SPECIFICATION: `${CONF_MODEL_BASE_URL}specification`,
  SPECIFICATION_GROUP: `${CONF_MODEL_BASE_URL}specification-group`,
  SERVICE: `${CONF_MODEL_BASE_URL}service`,
  CHAIN: `${CONF_MODEL_BASE_URL}chain`,
} as const;

export function getCipSchemaType(schemaUrl: string): CipSchemaType | null {
  const canonicalUrl = typeof schemaUrl === "string" ? schemaUrl.split(/[?#]/, 1)[0] : undefined;
  for (const [type, url] of Object.entries(CIP_SCHEMA_URLS)) {
    const stem = url.slice(CONF_MODEL_BASE_URL.length);
    if (
      canonicalUrl === url ||
      canonicalUrl === `http://qubership.org/schemas/product/qip/${stem}.schema.yaml`
    ) {
      return type as CipSchemaType;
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
