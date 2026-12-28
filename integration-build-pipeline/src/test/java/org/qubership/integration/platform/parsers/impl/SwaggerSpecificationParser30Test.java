package org.qubership.integration.platform.parsers.impl;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.SpecificationSource;
import org.qubership.integration.platform.parsers.model.ParsedOperation;
import org.qubership.integration.platform.parsers.model.ParsedSystemModel;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SwaggerSpecificationParser30Test extends AbstractSwaggerSpecificationParserTest {
    private static final JsonMapper JSON_MAPPER = new JsonMapper();

    @Test
    void preservesQueryParameterSchema() {
        String spec = """
                {"openapi":"3.0.3", "info":{"title":"Test","version":"1"},
                 "paths":{"/things":{"get":{"operationId":"listThings",
                   "parameters":[{"name":"choice","in":"query",
                     "schema":{"type":"string","enum":["a","b"]}}],
                   "responses":{"200":{"description":"OK"}}}},
                   "/empty":{"get":{"operationId":"empty",
                     "responses":{"200":{"description":"OK"}}}}}}
                """;
        ParsedSystemModel model = parse(spec);
        ParsedOperation operation = model.getOperations().stream()
                .filter(op -> "listThings".equals(op.getName())).findFirst().orElseThrow();
        JsonNode parameters = operation.getRequestSchema().get("parameters");
        assertEquals("choice", parameters.at("/0/name").asText());
        assertEquals("query", parameters.at("/0/in").asText());
        assertEquals("string", parameters.at("/0/schema/type").asText());
        assertEquals("a", parameters.at("/0/schema/enum/0").asText());
        assertEquals("b", parameters.at("/0/schema/enum/1").asText());
        assertTrue(parameters.at("/0/schema/types").isMissingNode());
        assertTrue(parameters.at("/0/schema/format").isMissingNode());
        ParsedOperation empty = model.getOperations().stream()
                .filter(op -> "empty".equals(op.getName())).findFirst().orElseThrow();
        assertFalse(empty.getRequestSchema().containsKey("parameters"));
    }

    @Test
    void parsesLargeJsonSpecification() {
        String spec = largeJsonSpecification("3.0.3");

        ParsedSystemModel model = parse(spec);

        assertEquals(1, model.getOperations().size());
        assertEquals("largeDescription", model.getOperations().getFirst().getName());
    }

    protected static String largeJsonSpecification(String version) {
        return "{\"openapi\":\"" + version + "\",\"info\":{\"title\":\"Large\",\"version\":\"1.0\"},"
                + "\"paths\":{\"/large\":{\"get\":{\"operationId\":\"largeDescription\","
                + "\"description\":\"" + "x".repeat(4 * 1024 * 1024)
                + "\",\"responses\":{\"200\":{\"description\":\"OK\"}}}}}}";
    }

    @Test
    @DisplayName("OpenAPI YAML specs are parsed into operations")
    void parsesYamlSpecification() {
        String spec = """
                openapi: 3.0.3
                info:
                  title: Test
                  version: 1.0.0
                paths:
                  /things:
                    get:
                      operationId: listThings
                      responses:
                        "200":
                          description: OK
                """;

        ParsedSystemModel model = parse(spec);

        assertEquals(1, model.getOperations().size());
        assertEquals("listThings", model.getOperations().get(0).getName());
    }

    @ParameterizedTest
    @ValueSource(strings = {"3.0.3", "3.1.0"})
    void responseReusesInlineRequestSchema(String version) {
        String source = """
                openapi: %s
                info: {title: Widgets, version: '1.0'}
                paths:
                  /widgets:
                    post:
                      requestBody:
                        content:
                          application/json:
                            schema:
                              type: object
                              properties:
                                id: {type: string}
                              required: [id]
                      responses:
                        '200':
                          description: Created
                          content:
                            application/json:
                              schema:
                                $ref: '#/paths/~1widgets/post/requestBody/content/application~1json/schema'
                    get:
                      responses:
                        '200':
                          description: List
                          content:
                            application/json:
                              schema:
                                type: array
                                items:
                                  $ref: '#/paths/~1widgets/post/responses/200/content/application~1json/schema'
                """.formatted(version);
        List<SpecificationSource> sources = List.of(new SpecificationSource("widgets.yaml", source, true));
        ParsedSystemModel upload = parser.parseUploadedSpecification(sources, ignored -> { });
        ParsedOperation post = upload.getOperations().stream().filter(op -> "POST".equalsIgnoreCase(op.getMethod())).findFirst().orElseThrow();
        ParsedOperation reopenedPost = parser.parseOperation(sources, "/widgets", "POST", ignored -> { }).getOperations().getFirst();
        assertEquals(post.getResponseSchemas(), reopenedPost.getResponseSchemas());
        JsonNode response = post.getResponseSchemas().get("200").get("application/json");
        assertEquals("object", response.path("type").asText());
        assertEquals("string", response.at("/properties/id/type").asText());
        assertEquals("id", response.at("/required/0").asText());

        ParsedOperation uploaded = upload.getOperations().stream()
                .filter(op -> "GET".equalsIgnoreCase(op.getMethod())).findFirst().orElseThrow();
        ParsedOperation reopened = parser.parseOperation(sources, "/widgets", "GET", ignored -> { }).getOperations().getFirst();
        JsonNode schema = reopened.getResponseSchemas().get("200").get("application/json");
        assertEquals(uploaded.getResponseSchemas(), reopened.getResponseSchemas());
        assertEquals("array", schema.path("type").asText());
        JsonNode item = schema.path("items");
        for (int i = 0; i < 2 && item.has("$ref"); i++) {
            item = schema.at(item.get("$ref").asText().substring(1));
        }
        assertEquals("string", item.at("/properties/id/type").asText());
    }

    @ParameterizedTest(name = "local component reference: {0}")
    @ValueSource(booleans = {false, true})
    void retainsLocalPathParametersWhenMethodsAreExternal(boolean localReference) throws Exception {
        String tenant = "{ in: query, name: tenant, required: true, schema: { type: string } }";
        String source = """
                openapi: 3.0.3
                info: { title: Orders, version: '1.0' }
                paths:
                  /orders:
                    $ref: './overlay.yaml#/Orders'
                    parameters:
                      - %s
                components:
                  parameters:
                    Tenant: %s
                """.formatted(localReference ? "{ $ref: '#/components/parameters/Tenant' }" : tenant, tenant);
        String overlay = """
                Orders:
                  get:
                    operationId: listOrders
                    parameters:
                      - { in: query, name: limit, required: true, style: form, explode: true, schema: { type: integer, minimum: 5 } }
                    responses:
                      '204': { description: Orders read }
                  post:
                    operationId: createOrder
                    parameters:
                      - { in: query, name: limit, required: true, style: form, explode: true, schema: { type: integer, minimum: 5 } }
                    responses:
                      '204': { description: Order created }
                """;
        List<SpecificationSource> sources = List.of(
                new SpecificationSource("openapi.yaml", source, true),
                new SpecificationSource("overlay.yaml", overlay));
        JsonNode expected = JsonMapper.shared().readTree("""
                [
                  {"in":"query","name":"limit","required":true,"schema":{"type":"integer","minimum":5},"style":"form","explode":true},
                  {"in":"query","name":"tenant","required":true,"schema":{"type":"string"},"style":"form","explode":true}
                ]
                """);

        List<ParsedOperation> operations = parser.parseUploadedSpecification(sources, ignored -> { }).getOperations();

        assertEquals(List.of("GET", "POST"), operations.stream().map(ParsedOperation::getMethod).toList());
        for (ParsedOperation operation : operations) {
            assertEquals(expected, JsonMapper.shared().readTree(operation.getSpecification().path("parameters").toString()),
                    operation.getMethod());
            ParsedOperation selected = parser.parseOperation(sources, "/orders", operation.getMethod(), ignored -> { })
                    .getOperations().getFirst();
            assertEquals(expected, JsonMapper.shared().readTree(selected.getSpecification().path("parameters").toString()),
                    operation.getMethod());
        }
    }

    @ParameterizedTest
    @CsvSource({"3.0.3, '#/paths/~1sample/post/requestBody'", "3.1.0, '#/paths/~1sample/post/requestBody'",
            "3.0.3, '#/components/requestBodies/Order%2ERequest'", "3.1.0, '#/components/requestBodies/Order%2ERequest'"})
    void resolvesSharedRequestBodies(String version, String reference) {
        List<SpecificationSource> sources = List.of(new SpecificationSource("orders.yaml", """
                openapi: %s
                info: {title: Orders, version: '1'}
                paths:
                  /orders:
                    post:
                      operationId: createOrder
                      requestBody: {$ref: '%s'}
                      responses: {'204': {description: OK}}
                  /sample:
                    post:
                      operationId: sample
                      requestBody:
                        content:
                          application/json:
                            schema: {type: integer, minimum: 1}
                      responses: {'204': {description: OK}}
                components:
                  requestBodies:
                    Order.Request:
                      content:
                        application/json:
                          schema: {type: integer, minimum: 1}
                """.formatted(version, reference), true));
        ParsedOperation uploaded = parser.parseUploadedSpecification(sources, ignored -> { }).getOperations().stream()
                .filter(operation -> "/orders".equals(operation.getPath())).findFirst().orElseThrow();
        ParsedOperation reopened = parser.parseOperation(sources, "/orders", "POST", ignored -> { }).getOperations().getFirst();

        assertEquals(1, uploaded.getRequestSchema().get("application/json").path("minimum").asInt());
        assertEquals(uploaded.getRequestSchema(), reopened.getRequestSchema());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void preservesSwaggerParameterOverridesAcrossReadModes(boolean namedParameter) {
        String limit = "in: query\nname: limit\ntype: integer\nminimum: 3";
        List<SpecificationSource> sources = List.of(new SpecificationSource("swagger.yaml", """
                swagger: '2.0'
                info: { title: Orders, version: '1.0' }
                paths:
                  /orders:
                    parameters:
                      - { $ref: '%s' }
                      - { in: header, name: limit, type: integer, minimum: 2 }
                      - { in: query, name: page, type: integer, minimum: 1 }
                    get:
                      operationId: findOrders
                      parameters:
                        - { in: query, name: limit, type: integer, minimum: 1 }
                      responses:
                        '200': { description: Orders }
                    post:
                      operationId: createOrder
                      responses:
                        '204': { description: Order created }
                """.formatted(namedParameter ? "parameters.yaml#/Limit" : "parameters.yaml"), true),
                new SpecificationSource("parameters.yaml", namedParameter ? "Limit:\n" + limit.indent(2) : limit));

        List<SwaggerSpecificationParser.OperationLocation> both = List.of(
                new SwaggerSpecificationParser.OperationLocation("/orders", "get"),
                new SwaggerSpecificationParser.OperationLocation("/orders", "post"));
        List<ParsedSystemModel> models = List.of(
                parser.parseUploadedSpecification(sources, ignored -> { }),
                parser.parseStoredSpecification(sources),
                parser.parseOperations(sources, both, ignored -> { }),
                parser.parseOperation(sources, "/orders", "get", ignored -> { }),
                parser.parseOperation(sources, "/orders", "post", ignored -> { }));
        for (ParsedSystemModel model : models) {
            for (ParsedOperation operation : model.getOperations()) {
                JsonNode parameters = operation.getRequestSchema().get("parameters");
                assertEquals(3, parameters.size(), operation.getMethod());
                assertEquals(parameters, operation.getSpecification().path("parameters"), operation.getMethod());
                parameters.forEach(parameter -> {
                    String name = parameter.path("name").asText();
                    String location = parameter.path("in").asText();
                    int minimum = "header".equals(location) ? 2
                            : "POST".equals(operation.getMethod()) && "limit".equals(name) ? 3 : 1;
                    assertEquals(minimum, parameter.at("/schema/minimum").asInt(), operation.getMethod() + " " + location + " " + name);
                });
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"{ $ref: 'types.yaml#/Order' }", "{ $ref: '#/definitions/Order' }",
            "{ type: object, properties: { amount: { type: integer, minimum: 1 } } }"})
    void inheritsSwaggerRequestBodyFromPathItem(String schema) {
        List<SpecificationSource> sources = List.of(new SpecificationSource("swagger.yaml", """
                swagger: '2.0'
                info: { title: Orders, version: '1.0' }
                consumes: [application/json]
                paths:
                  /orders:
                    parameters:
                      - name: order
                        in: body
                        schema: %s
                    post:
                      operationId: createOrder
                      responses:
                        '201': { description: Order created }
                definitions:
                  Order: { type: object, properties: { amount: { type: integer, minimum: 1 } } }
                """.formatted(schema), true), new SpecificationSource("types.yaml", """
                Order: { type: object, properties: { amount: { type: integer, minimum: 1 } } }
                """));

        ParsedOperation operation = parser.parseUploadedSpecification(sources, ignored -> { }).getOperations().getFirst();

        assertEquals(1, operation.getRequestSchema().get("application/json").at("/properties/amount/minimum").asInt());
        ParsedOperation reopened = parser.parseOperation(sources, "/orders", "POST", ignored -> { }).getOperations().getFirst();
        assertEquals(operation.getRequestSchema(), reopened.getRequestSchema());
    }

    @Test
    void rejectsAnUnresolvedResponseReference() {
        String source = """
                openapi: 3.0.3
                info: { title: Orders, version: '1.0' }
                paths:
                  /orders:
                    get:
                      operationId: listOrders
                      responses:
                        '200': { $ref: '#/components/responses/Missing' }
                """;
        SpecificationParserException error = assertThrows(SpecificationParserException.class,
                () -> parser.parseUploadedSpecification(List.of(new SpecificationSource("openapi.yaml", source, true)),
                        ignored -> { }));
        assertEquals("Cannot resolve OpenAPI reference '#/components/responses/Missing' in 'openapi.yaml'",
                error.getCause().getMessage());
    }

    @ParameterizedTest
    @CsvSource({"value, false", "body, true", "value, true"})
    void resolvesExternalRequestBodyThroughNamedFragments(String fragment, boolean localAlias) {
        String content = """
                  content:
                    application/json:
                      schema: { $ref: '%s' }
                """.formatted(localAlias ? "#/default" : "./types.yaml#/Order");
        String bodies = fragment + ":\n" + content;
        if (localAlias) {
            bodies += "default: { $ref: './types.yaml#/Order' }\n";
        }
        String root = """
                openapi: 3.0.3
                info: { title: Orders, version: "1.0.0" }
                paths:
                  /orders:
                    post:
                      requestBody: { $ref: './bodies.yaml#/%s' }
                      responses:
                        '204': { description: Order created }
                """.formatted(fragment);

        ParsedOperation operation = parser.parseUploadedSpecification(List.of(
                new SpecificationSource("openapi.yaml", root, true),
                new SpecificationSource("bodies.yaml", bodies),
                new SpecificationSource("types.yaml", "Order: { type: object, properties: { amount: { type: integer } } }")),
                ignored -> { }).getOperations().getFirst();

        assertEquals("integer", operation.getRequestSchema().get("application/json")
                .at("/properties/amount/type").asText());
    }

    @ParameterizedTest
    @CsvSource({"true, false", "false, true"})
    void resolvesExternalRequestBodiesAndResponses(boolean externalRequest, boolean externalResponse) {
        String requestBody = """
                required: true
                content:
                  application/json:
                    schema:
                      type: object
                      properties:
                        quantity: { type: integer }
                """;
        String response = """
                description: Order created
                content:
                  application/json:
                    schema:
                      type: object
                      properties:
                        orderId: { type: string }
                """;
        String source = """
                openapi: 3.0.3
                info: { title: Orders, version: "1.0.0" }
                paths:
                  /orders:
                    post:
                      operationId: createOrder
                      requestBody:
                """
                + (externalRequest ? "        $ref: ./bodies.yaml#/order\n" : requestBody.indent(8))
                + "      responses:\n        '201':\n"
                + (externalResponse ? "          $ref: ./response.yaml\n" : response.indent(10));

        ParsedOperation operation = parser.parseUploadedSpecification(List.of(
                new SpecificationSource("openapi.yaml", source, true),
                new SpecificationSource("bodies.yaml", "order:\n" + requestBody.indent(2)),
                new SpecificationSource("response.yaml", response)), message -> { }).getOperations().getFirst();

        JsonNode requestSchema = operation.getRequestSchema().get("application/json");
        JsonNode responseSchema = operation.getResponseSchemas().get("201").get("application/json");
        assertNotNull(requestSchema);
        assertNotNull(responseSchema);
        assertEquals("integer", requestSchema.at("/properties/quantity/type").asText());
        assertEquals("string", responseSchema.at("/properties/orderId/type").asText());
        assertTrue(operation.getSpecification().at("/requestBody/required").asBoolean());
        assertEquals("Order created", operation.getSpecification().at("/responses/201/description").asText());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void preservesLiteralReferencesInExamples(boolean externalSchema) {
        String responseSchema = """
                type: object
                example:
                  $ref: 'types.json#/definitions/Order'
                properties:
                  example:
                    $ref: order.yaml
                """;
        String specification = """
                openapi: 3.0.3
                info: { title: Orders, version: "1.0.0" }
                paths:
                  /orders:
                    get:
                      operationId: listOrders
                      x-gateway-settings: { $ref: gateway-settings.json }
                      responses:
                        '200':
                          description: Schema with an example
                          content:
                            application/vnd.example+json:
                              schema: { type: object }
                              examples:
                                order:
                                  value:
                                    - $ref: 'types.json#/definitions/Order'
                            application/json:
                              example:
                                $ref: 'types.json#/definitions/Order'
                              schema:
                """ + (externalSchema ? "                $ref: response-schema.yaml\n" : responseSchema.indent(16));
        List<SpecificationSource> sources = List.of(
                new SpecificationSource("openapi.yaml", specification, true),
                new SpecificationSource("order.yaml", "type: string"),
                new SpecificationSource("response-schema.yaml", responseSchema));

        ParsedOperation operation = parser.parseUploadedSpecification(sources, message -> { }).getOperations().getFirst();

        JsonNode content = operation.getSpecification().at("/responses/200/content");
        assertEquals("gateway-settings.json", operation.getSpecification().at("/x-gateway-settings/$ref").asText());
        assertEquals("types.json#/definitions/Order", content.at("/application~1json/example/$ref").asText());
        assertEquals("types.json#/definitions/Order",
                content.at("/application~1vnd.example+json/examples/order/value/0/$ref").asText());
        JsonNode schema = operation.getResponseSchemas().get("200").get("application/json");
        assertEquals("types.json#/definitions/Order", schema.at("/example/$ref").asText());
        assertEquals("#/definitions/order", schema.at("/properties/example/$ref").asText());
        assertEquals("string", schema.at("/definitions/order/type").asText());
    }

    @Test
    @DisplayName("OpenAPI 3.0: scalar type and the nullable keyword import unchanged via the legacy mapper")
    void openApi30ImportsWithLegacyMapper() {
        String spec = """
                {
                  "openapi": "3.0.3",
                  "info": {"title": "Test 3.0", "version": "1.0.0"},
                  "paths": {
                    "/things": {
                      "post": {
                        "operationId": "createThing",
                        "requestBody": {
                          "content": {
                            "application/json": {
                              "schema": {"$ref": "#/components/schemas/ThingRequest"}
                            }
                          }
                        },
                        "responses": {"200": {"description": "OK"}}
                      }
                    }
                  },
                  "components": {
                    "schemas": {
                      "ThingRequest": {
                        "type": "object",
                        "properties": {
                          "name": {"type": "string"},
                          "nickname": {"type": "string", "nullable": true}
                        }
                      }
                    }
                  }
                }
                """;

        ParsedSystemModel model = parse(spec);

        assertNotNull(model);
        assertEquals(1, model.getOperations().size());

        ParsedOperation op = model.getOperations().getFirst();
        JsonNode requestSchema = op.getRequestSchema().get("application/json");
        assertNotNull(requestSchema, "request schema for application/json is missing");

        // Scalar type stays scalar; the 3.0 nullable keyword is preserved on the property.
        assertEquals("string", requestSchema.at("/properties/name/type").asText());
        assertEquals("string", requestSchema.at("/properties/nickname/type").asText());
        assertTrue(requestSchema.at("/properties/nickname/nullable").asBoolean(),
                "3.0 nullable keyword must survive import");
    }

    @Test
    void inlineSchemaReferencesAreResolvedIntoDefinitions() {
        String spec = """
                {
                  "openapi": "3.0.3",
                  "info": {"title": "Test 3.0", "version": "1.0.0"},
                  "paths": {
                    "/orders": {
                      "post": {
                        "operationId": "createOrder",
                        "requestBody": {
                          "content": {
                            "application/json": {
                              "schema": {
                                "type": "object",
                                "properties": {"address": {"$ref": "#/components/schemas/Address"}}
                              }
                            }
                          }
                        },
                        "responses": {"204": {"description": "No content"}}
                      }
                    }
                  },
                  "components": {
                    "schemas": {
                      "Address": {"type": "object", "properties": {"city": {"type": "string"}}}
                    }
                  }
                }
                """;

        JsonNode requestSchema = parse(spec).getOperations().getFirst().getRequestSchema().get("application/json");

        assertEquals("#/definitions/Address", requestSchema.at("/properties/address/$ref").asText());
        assertEquals("string", requestSchema.at("/definitions/Address/properties/city/type").asText());
    }

    @Test
    void inlineSchemaWithoutReferencesGetsNoDefinitions() {
        String spec = """
                {
                  "openapi": "3.0.3",
                  "info": {"title": "Test 3.0", "version": "1.0.0"},
                  "paths": {
                    "/orders": {
                      "post": {
                        "operationId": "createOrder",
                        "requestBody": {
                          "content": {
                            "application/json": {
                              "schema": {"type": "object", "properties": {"id": {"type": "string"}}}
                            }
                          }
                        },
                        "responses": {"204": {"description": "No content"}}
                      }
                    }
                  }
                }
                """;

        JsonNode requestSchema = parse(spec).getOperations().getFirst().getRequestSchema().get("application/json");

        assertEquals("string", requestSchema.at("/properties/id/type").asText());
        assertFalse(requestSchema.has("definitions"));
    }

    @Test
    void referencesNestedInMapsAreResolvedIntoDefinitions() {
        String spec = """
                {
                  "openapi": "3.0.3",
                  "info": {"title": "Test 3.0", "version": "1.0.0"},
                  "paths": {
                    "/regions": {
                      "post": {
                        "operationId": "createRegions",
                        "requestBody": {
                          "content": {
                            "application/json": {"schema": {"$ref": "#/components/schemas/Regions"}}
                          }
                        },
                        "responses": {"204": {"description": "No content"}}
                      }
                    }
                  },
                  "components": {
                    "schemas": {
                      "Regions": {
                        "type": "object",
                        "additionalProperties": {
                          "type": "object",
                          "additionalProperties": {"$ref": "#/components/schemas/Address"}
                        }
                      },
                      "Address": {"type": "object", "properties": {"city": {"type": "string"}}}
                    }
                  }
                }
                """;

        JsonNode requestSchema = parse(spec).getOperations().getFirst().getRequestSchema().get("application/json");

        assertEquals("#/definitions/Address", requestSchema.at("/additionalProperties/additionalProperties/$ref").asText());
        assertEquals("string", requestSchema.at("/definitions/Address/properties/city/type").asText());
    }

    @Test
    void referenceAsMapValueIsResolvedIntoDefinitions() {
        String spec = """
                {
                  "openapi": "3.0.3",
                  "info": {"title": "Test 3.0", "version": "1.0.0"},
                  "paths": {
                    "/regions": {
                      "post": {
                        "operationId": "createRegions",
                        "requestBody": {
                          "content": {
                            "application/json": {
                              "schema": {
                                "type": "object",
                                "properties": {"home": {"type": "object", "additionalProperties": {"$ref": "#/components/schemas/Address"}}},
                                "additionalProperties": {"$ref": "#/components/schemas/Address"}
                              }
                            }
                          }
                        },
                        "responses": {"204": {"description": "No content"}}
                      }
                    }
                  },
                  "components": {
                    "schemas": {
                      "Address": {"type": "object", "properties": {"city": {"type": "string"}}}
                    }
                  }
                }
                """;

        JsonNode requestSchema = parse(spec).getOperations().getFirst().getRequestSchema().get("application/json");

        assertEquals("#/definitions/Address", requestSchema.at("/additionalProperties/$ref").asText());
        assertEquals("#/definitions/Address", requestSchema.at("/properties/home/additionalProperties/$ref").asText());
        assertEquals("string", requestSchema.at("/definitions/Address/properties/city/type").asText());
    }

    @Test
    void externalReferenceInInlineSchemaIsKeptAsWritten() {
        String spec = """
                {
                  "openapi": "3.0.3",
                  "info": {"title": "Test 3.0", "version": "1.0.0"},
                  "paths": {
                    "/orders": {
                      "post": {
                        "operationId": "createOrder",
                        "requestBody": {
                          "content": {
                            "application/json": {
                              "schema": {
                                "type": "object",
                                "properties": {"address": {"$ref": "./common.yaml#/components/schemas/Address"}}
                              }
                            }
                          }
                        },
                        "responses": {"204": {"description": "No content"}}
                      }
                    }
                  }
                }
                """;

        JsonNode requestSchema = parse(spec).getOperations().getFirst().getRequestSchema().get("application/json");

        assertEquals("./common.yaml#/components/schemas/Address", requestSchema.at("/properties/address/$ref").asText());
        assertFalse(requestSchema.has("definitions"));
    }

    @Test
    void inlineArrayOfInlineObjectsKeepsItemSchema() {
        String arraySchema = """
                {
                  "type": "array",
                  "items": {
                    "type": "object",
                    "properties": {
                      "id": {"type": "string"},
                      "address": {"$ref": "#/components/schemas/Address"}
                    }
                  }
                }
                """;
        String spec = """
                {
                  "openapi": "3.0.3",
                  "info": {"title": "Test 3.0", "version": "1.0.0"},
                  "paths": {
                    "/orders": {
                      "post": {
                        "operationId": "createOrders",
                        "requestBody": {"content": {"application/json": {"schema": %1$s}}},
                        "responses": {"200": {"description": "OK", "content": {"application/json": {"schema": %1$s}}}}
                      }
                    }
                  },
                  "components": {
                    "schemas": {
                      "Address": {"type": "object", "properties": {"city": {"type": "string"}}}
                    }
                  }
                }
                """.formatted(arraySchema);

        ParsedOperation op = parse(spec).getOperations().getFirst();

        for (JsonNode schema : List.of(
                op.getRequestSchema().get("application/json"),
                op.getResponseSchemas().get("200").get("application/json"))) {
            assertEquals("array", schema.at("/type").asText());
            assertEquals("object", schema.at("/items/type").asText());
            assertEquals("string", schema.at("/items/properties/id/type").asText());
            assertEquals("#/definitions/Address", schema.at("/items/properties/address/$ref").asText());
            assertEquals("string", schema.at("/definitions/Address/properties/city/type").asText());
            // A draft-07 validator resolves #/definitions against the nearest $id, so it must stay at the root.
            assertFalse(schema.get("items").has("$id"));
            assertEquals("http://json-schema.org/draft-07/schema#", schema.at("/$schema").asText());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"type\": \"string\", \"enum\": [\"A\", \"B\"]}",
        "{\"type\": \"string\", \"format\": \"uuid\"}",
        "{\"type\": \"array\", \"items\": {\"type\": \"integer\"}}"
    })
    void inlineArrayKeepsInlineItemSchema(String itemSchema) throws Exception {
        String spec = """
                {
                  "openapi": "3.0.3",
                  "info": {"title": "Test 3.0", "version": "1.0.0"},
                  "paths": {
                    "/codes": {
                      "get": {
                        "operationId": "listCodes",
                        "responses": {
                          "200": {
                            "description": "OK",
                            "content": {"application/json": {"schema": {"type": "array", "items": %s}}}
                          }
                        }
                      }
                    }
                  }
                }
                """.formatted(itemSchema);

        JsonNode responseSchema = parse(spec).getOperations().getFirst().getResponseSchemas().get("200").get("application/json");

        assertEquals("array", responseSchema.at("/type").asText());
        assertEquals(JSON_MAPPER.readTree(itemSchema), responseSchema.get("items"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"type\": \"array\", \"items\": {\"$ref\": \"#/components/schemas/Address\"}}",
        "{\"$ref\": \"#/components/schemas/Address\"}",
        "{\"allOf\": [{\"$ref\": \"#/components/schemas/Address\"}, {\"type\": \"object\", \"properties\": {\"zip\": {\"type\": \"string\"}}}]}",
        "{\"type\": \"object\", \"additionalProperties\": {\"$ref\": \"#/components/schemas/Address\"}}",
        "{\"type\": \"object\", \"additionalProperties\": {\"type\": \"object\", \"properties\": {\"addresses\": {\"type\": \"object\", \"additionalProperties\": {\"$ref\": \"#/components/schemas/Address\"}}}}}",
        "{\"type\": \"string\", \"enum\": [\"A\", \"B\"]}",
        "{\"type\": \"object\", \"description\": \"Strict\", \"additionalProperties\": false, \"properties\": {\"city\": {\"type\": \"string\"}}}"
    })
    void arrayOfReferencesKeepsItemComponent(String itemComponent) throws Exception {
        String spec = """
                {
                  "openapi": "3.0.3",
                  "info": {"title": "Test 3.0", "version": "1.0.0"},
                  "paths": {
                    "/items": {
                      "get": {
                        "operationId": "listItems",
                        "responses": {
                          "200": {
                            "description": "OK",
                            "content": {
                              "application/json": {
                                "schema": {"type": "array", "items": {"$ref": "#/components/schemas/Item"}}
                              }
                            }
                          }
                        }
                      }
                    }
                  },
                  "components": {
                    "schemas": {
                      "Item": %s,
                      "Address": {"type": "object", "properties": {"city": {"type": "string"}}}
                    }
                  }
                }
                """.formatted(itemComponent);

        JsonNode responseSchema = parse(spec).getOperations().getFirst().getResponseSchemas().get("200").get("application/json");

        assertEquals("array", responseSchema.at("/type").asText());
        assertEquals(JSON_MAPPER.readTree(itemComponent.replace("#/components/schemas/", "#/definitions/")),
                responseSchema.get("items"));
        assertEquals(itemComponent.contains("$ref"), responseSchema.at("/definitions/Address").isObject());
        assertEquals("http://json-schema.org/draft-07/schema#", responseSchema.at("/$schema").asText());
    }
}
