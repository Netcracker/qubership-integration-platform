import { describe, it, expect } from "@jest/globals";
import {
  formatValidationSchemaForDisplay,
  normalizeInlineValidationSchemas,
} from "../../../../src/components/modal/chain_element/validationSchemaUtils";

describe("formatValidationSchemaForDisplay", () => {
  it.each([
    [
      "compact JSON object string",
      '{"type":"object","properties":{"nullable":{"const":null}}}',
      '{\n  "type": "object",\n  "properties": {\n    "nullable": {\n      "const": null\n    }\n  }\n}',
    ],
    ["compact JSON array string", "[1,2]", "[\n  1,\n  2\n]"],
    [
      "JSON object string with 64-bit integer constraint",
      '{"type":"integer","maximum":9223372036854775807}',
      '{\n  "type": "integer",\n  "maximum": 9223372036854775807\n}',
    ],
    [
      "JSON object string with empty containers and escaped quotes",
      '{"empty":{},"arr":[],"note":"a\\"b\\\\c,d:e"}',
      '{\n  "empty": {},\n  "arr": [],\n  "note": "a\\"b\\\\c,d:e"\n}',
    ],
    ["empty JSON object string", "{}", "{}"],
    ["boolean JSON string", "true", "true"],
    ["malformed JSON string", "{not-json", "{not-json"],
    ["empty string", "", ""],
    ["whitespace string", "   ", "   "],
    ["null", null, ""],
    ["undefined", undefined, ""],
    [
      "object with nested null",
      { type: "object", properties: { nullable: { const: null } } },
      '{\n  "type": "object",\n  "properties": {\n    "nullable": {\n      "const": null\n    }\n  }\n}',
    ],
    ["boolean", true, "true"],
    ["array", [1, 2], "[\n  1,\n  2\n]"],
    ["number", 42, "42"],
  ])("should format %s for editor display", (_label, input, expected) => {
    expect(formatValidationSchemaForDisplay(input)).toBe(expected);
  });
});

describe("normalizeInlineValidationSchemas", () => {
  it("should serialize object validationSchema for http-trigger without mutating input", () => {
    const objectProperties = {
      contextPath: "/orders",
      validationSchema: {
        type: "object",
        properties: { nullable: { const: null } },
      },
    };

    const normalized = normalizeInlineValidationSchemas(
      "http-trigger",
      objectProperties,
    );

    expect(normalized).toEqual({
      contextPath: "/orders",
      validationSchema:
        '{\n  "type": "object",\n  "properties": {\n    "nullable": {\n      "const": null\n    }\n  }\n}',
    });
    expect(objectProperties.validationSchema).toEqual({
      type: "object",
      properties: { nullable: { const: null } },
    });
  });

  it("should serialize boolean validationSchema for http-trigger", () => {
    const booleanProperties = { validationSchema: true };

    expect(
      normalizeInlineValidationSchemas("http-trigger", booleanProperties),
    ).toEqual({ validationSchema: "true" });
    expect(booleanProperties.validationSchema).toBe(true);
  });

  it("should serialize structured after[*].schema entries for async-api-trigger without mutating input", () => {
    const originalAfter = [
      { code: "Obj", label: "Obj", schema: { type: "object" } },
      { code: "Empty", label: "Empty", schema: {} },
      { code: "Bool", label: "Bool", schema: false },
      { code: "Str", label: "Str", schema: '{"type":"string"}' },
      { code: "Null", label: "Null", schema: null },
      { code: "Arr", label: "Arr", schema: ["bad"] },
      { code: "Num", label: "Num", schema: 7 },
    ];
    const properties = { after: originalAfter };

    const normalized = normalizeInlineValidationSchemas(
      "async-api-trigger",
      properties,
    );

    expect(normalized).toEqual({
      after: [
        {
          code: "Obj",
          label: "Obj",
          schema: '{\n  "type": "object"\n}',
        },
        { code: "Empty", label: "Empty", schema: "{}" },
        { code: "Bool", label: "Bool", schema: "false" },
        { code: "Str", label: "Str", schema: '{"type":"string"}' },
        { code: "Null", label: "Null", schema: null },
        { code: "Arr", label: "Arr", schema: ["bad"] },
        { code: "Num", label: "Num", schema: 7 },
      ],
    });
    expect(originalAfter[0].schema).toEqual({ type: "object" });
  });

  it("should serialize structured afterValidation[*].schema entries for service-call and leave after handlers untouched", () => {
    const originalValidations = [
      {
        id: "200-application/json",
        code: "200",
        label: "200-application/json",
        contentType: "application/json",
        type: "responseValidation",
        schema: { type: "object" },
      },
    ];
    const properties = {
      after: [{ code: "200", type: "script", schema: { untouched: true } }],
      afterValidation: originalValidations,
    };

    const normalized = normalizeInlineValidationSchemas(
      "service-call",
      properties,
    );

    expect(normalized).toEqual({
      after: [{ code: "200", type: "script", schema: { untouched: true } }],
      afterValidation: [
        {
          id: "200-application/json",
          code: "200",
          label: "200-application/json",
          contentType: "application/json",
          type: "responseValidation",
          schema: '{\n  "type": "object"\n}',
        },
      ],
    });
    expect(originalValidations[0].schema).toEqual({ type: "object" });
  });

  it.each([
    [
      "http-trigger string schema",
      "http-trigger",
      { validationSchema: '{"type":"object"}' },
    ],
    ["http-trigger null schema", "http-trigger", { validationSchema: null }],
    [
      "http-trigger array schema",
      "http-trigger",
      { validationSchema: ["bad"] },
    ],
    [
      "unrelated element type",
      "http-sender",
      { validationSchema: { type: "object" } },
    ],
  ])(
    "should return the original properties reference for %s",
    (_label, elementType, properties) => {
      expect(normalizeInlineValidationSchemas(elementType, properties)).toBe(
        properties,
      );
    },
  );

  it("should return undefined when properties are undefined", () => {
    expect(
      normalizeInlineValidationSchemas("async-api-trigger", undefined),
    ).toBeUndefined();
  });
});
