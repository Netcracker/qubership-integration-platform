function isPlainObject(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function isStructuredValidationSchema(value: unknown): boolean {
  return typeof value === "boolean" || isPlainObject(value);
}

function isJsonWhitespace(ch: string): boolean {
  return ch === " " || ch === "\t" || ch === "\n" || ch === "\r";
}

function prettyPrintValidJson(source: string): string {
  let out = "";
  let depth = 0;
  let inString = false;
  let escaped = false;

  for (let i = 0; i < source.length; i++) {
    const ch = source[i];

    if (inString) {
      out += ch;
      if (escaped) {
        escaped = false;
      } else if (ch === "\\") {
        escaped = true;
      } else if (ch === '"') {
        inString = false;
      }
      continue;
    }

    if (isJsonWhitespace(ch)) {
      continue;
    }

    if (ch === '"') {
      inString = true;
      out += ch;
      continue;
    }

    if (ch === "{" || ch === "[") {
      let next = i + 1;
      while (next < source.length && isJsonWhitespace(source[next])) {
        next++;
      }
      const closing = ch === "{" ? "}" : "]";
      if (source[next] === closing) {
        out += ch + closing;
        i = next;
      } else {
        depth++;
        out += `${ch}\n${"  ".repeat(depth)}`;
      }
      continue;
    }

    if (ch === "}" || ch === "]") {
      depth--;
      out += `\n${"  ".repeat(depth)}${ch}`;
      continue;
    }

    if (ch === ",") {
      out += `,\n${"  ".repeat(depth)}`;
      continue;
    }

    if (ch === ":") {
      out += ": ";
      continue;
    }

    out += ch;
  }

  return out;
}

export function formatValidationSchemaForDisplay(value: unknown): string {
  if (value === undefined || value === null) {
    return "";
  }
  if (typeof value === "string") {
    const trimmed = value.trim();
    if (!trimmed) {
      return value;
    }
    try {
      const parsed: unknown = JSON.parse(trimmed);
      if (typeof parsed === "object" && parsed !== null) {
        return prettyPrintValidJson(trimmed);
      }
    } catch {
      return value;
    }
    return value;
  }
  return JSON.stringify(value, null, 2);
}

function normalizeEntryList(
  properties: Record<string, unknown>,
  listField: string,
): Record<string, unknown> {
  const entries = properties[listField];
  if (!Array.isArray(entries) || entries.length === 0) {
    return properties;
  }

  let changed = false;
  const normalizedEntries = entries.map((entry: unknown) => {
    if (!isPlainObject(entry) || !isStructuredValidationSchema(entry.schema)) {
      return entry;
    }
    changed = true;
    return {
      ...entry,
      schema: JSON.stringify(entry.schema, null, 2),
    };
  });

  if (!changed) {
    return properties;
  }
  return {
    ...properties,
    [listField]: normalizedEntries,
  };
}

export function normalizeInlineValidationSchemas(
  elementType: string,
  properties: Record<string, unknown> | undefined,
): Record<string, unknown> | undefined {
  if (!properties) {
    return properties;
  }

  switch (elementType) {
    case "http-trigger": {
      if (!isStructuredValidationSchema(properties.validationSchema)) {
        return properties;
      }
      return {
        ...properties,
        validationSchema: JSON.stringify(properties.validationSchema, null, 2),
      };
    }
    case "async-api-trigger":
      return normalizeEntryList(properties, "after");
    case "service-call":
      return normalizeEntryList(properties, "afterValidation");
    default:
      return properties;
  }
}
