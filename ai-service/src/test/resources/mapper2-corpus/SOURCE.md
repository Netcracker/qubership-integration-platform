# mapper-2 corpus

Real `mappingDescription` documents exported by the product, used by
`Mapper2CorpusRoundTripTest` to prove that a validator change cannot reject a mapper that a
running chain already stores.

| File | Element in the exported chain |
|---|---|
| `dictionary-and-expression.json` | Mapper |
| `header-and-property-sources.json` | Metadata sources |
| `default-value-and-conditional.json` | Defaults and conditions |
| `nested-collections.json` | Nested collections |
| `json-to-xml.json` | JSON to XML |
| `xml-to-json.json` | XML to JSON |
| `strict-numeric-conversion.json` | Strict numeric conversion |
| `tolerant-numeric-conversion.json` | Tolerant numeric conversion |

## Source

`integration-build-pipeline/src/test/resources/testConfigurations/transformation/mapper-2/b8799dbd-754e-437b-afa8-60547ca4c8e3/resources/mappingDescription-*.json`,
copied on 2026-12-14 from commit `b80f17112` ("test: #1305 extend transformation elements component
tests coverage"). The directory is the chain export `b8799dbd-754e-437b-afa8-60547ca4c8e3.chain.cip.yaml`;
each file is the `mappingDescription` property of one `mapper-2` element, unwrapped from the
`{"mappingDescription": …}` envelope so the file content is what ai-service stores in the property.

The files are copies, not symlinks: ai-service must not read another module's test resources, and
the corpus must not move when the upstream fixture is reorganised.

## What the corpus covers

`defaultValue`, `conditional`, `dictionary` and `expression` transformations; header, property and
body sources; nested collections; XML and JSON payloads; generated constants.

It does not cover `trim`, `formatDateTime` or `replaceAll`, and no stored mapper in the product
fixtures uses `allOf`, `anyOf` or `oneOf` — those shapes come from the product JSON Schema and the
mapper editor, so they have their own unit fixtures in `Mapper2ContractValidatorTest`.

## Known gap in the product schema

`dictionary-and-expression.json` stores a `currentDateTime` constant whose generator parameters
begin with `null` (no input format). `mapper-description.schema.yaml` declares every parameter as a
string, so the product schema rejects a document the product itself exported. The round-trip test
normalizes that one shape and pins the gap in
`Mapper2CorpusRoundTripTest.productSchemaRejectsTheNullGeneratorParameterThatTheProductItselfWrites`.
