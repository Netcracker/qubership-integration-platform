export const SUBSCHEMA_KEYWORDS = [
  "additionalItems", "additionalProperties", "allOf", "anyOf", "contains", "contentSchema",
  "else", "if", "items", "not", "oneOf", "prefixItems", "propertyNames",
  "then", "unevaluatedItems", "unevaluatedProperties",
] as const;

export const SUBSCHEMA_MAP_KEYWORDS = [
  "properties", "patternProperties", "dependentSchemas", "$defs", "definitions",
] as const;
