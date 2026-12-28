/*
 * Copyright 2024-2025 NetCracker Technology Corporation
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.qubership.integration.platform.parsers.impl;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.SpecificationSource;
import org.qubership.integration.platform.parsers.model.ParsedOperation;
import org.qubership.integration.platform.parsers.model.ParsedSystemModel;
import tools.jackson.databind.JsonNode;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SwaggerSpecificationParser31Test extends AbstractSwaggerSpecificationParserTest {

    @Test
    void preservesQueryParameterSchema() {
        String spec = """
                {"openapi":"3.1.0", "info":{"title":"Test","version":"1"},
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
        ParsedSystemModel model = parse(SwaggerSpecificationParser30Test.largeJsonSpecification("3.1.0"));

        assertEquals(1, model.getOperations().size());
        assertEquals("largeDescription", model.getOperations().getFirst().getName());
    }

    @Test
    void keepsInheritedParametersForTheOtherAliasOfAPathItem() {
        List<SpecificationSource> sources = List.of(new SpecificationSource("root.yaml", """
            openapi: 3.1.0
            info: {title: Orders, version: '1'}
            paths:
              /orders: {$ref: '#/components/pathItems/Orders'}
              /archive: {$ref: '#/components/pathItems/Orders'}
            components:
              pathItems:
                Orders:
                  parameters: [{name: limit, in: query, schema: {type: integer, minimum: 3}}]
                  get:
                    parameters: [{name: limit, in: query, schema: {type: integer, minimum: 1}}]
                    responses: {'204': {description: OK}}
                  post:
                    responses: {'204': {description: OK}}
            """, true));
        List<ParsedOperation> ops = parser.parseOperations(sources, List.of(
            new SwaggerSpecificationParser.OperationLocation("/orders", "GET"),
            new SwaggerSpecificationParser.OperationLocation("/archive", "POST")), ignored -> { }).getOperations();
        ParsedOperation post = ops.stream().filter(operation -> "POST".equals(operation.getMethod())).findFirst().orElseThrow();
        JsonNode schema = post.getRequestSchema().get("parameters").at("/0/schema");
        assertEquals("integer", schema.path("type").asText());
        assertEquals(3, schema.path("minimum").asInt());
    }

    @ParameterizedTest
    @CsvSource({"'#/$defs/Zip', false", "'address-book.json#/$defs/Zip', false",
            "'#/$defs/Zip', true", "'address-book.json#/$defs/Zip', true"})
    void retainsConstraintsOfPeerDefinitionsInAnEmbeddedResource(String reference, boolean companion) {
        String text = """
                openapi: 3.1.0
                info: { title: Orders, version: '1' }
                paths:
                  /orders:
                    get:
                      operationId: findOrders
                      responses:
                        '200':
                          description: Orders
                          content:
                            application/json:
                              schema: { $ref: 'address-book.json#/$defs/Address' }
                components:
                  schemas:
                    AddressBook:
                      $id: address-book.json
                      $defs:
                        Address:
                          type: object
                          properties:
                            zip: { $ref: '%s' }
                        Zip: %s
                """.formatted(reference, companion ? "{ $ref: 'zip.yaml' }" : "{ type: string, minLength: 5 }");
        SpecificationSource root = new SpecificationSource("orders.yaml", text, true);
        List<SpecificationSource> sources = companion ? List.of(root, new SpecificationSource("zip.yaml", "type: string\nminLength: 5"))
                : List.of(root);
        ParsedOperation uploaded = parser.parseUploadedSpecification(sources, ignored -> { }).getOperations().getFirst();
        ParsedOperation reopened = parser.parseOperation(sources, "/orders", "get", ignored -> { }).getOperations().getFirst();
        JsonNode schema = uploaded.getResponseSchemas().get("200").get("application/json");

        assertAll(
                () -> assertEquals(5, schema.at("/properties/zip/minLength").asInt(), schema::toString),
                () -> assertEquals(schema, reopened.getResponseSchemas().get("200").get("application/json")));
    }

    @ParameterizedTest
    @CsvSource({"'#', ''", "'#category', '$anchor: category'", "'#', '$id: definitions/category.json'"})
    void preservesRecursionInAnUploadedResponseSchema(String reference, String identity) {
        List<SpecificationSource> sources = List.of(new SpecificationSource("orders.yaml", """
                openapi: 3.1.0
                info: { title: Orders, version: '1' }
                paths:
                  /categories:
                    get:
                      operationId: findCategories
                      responses:
                        '200':
                          description: Categories
                          content:
                            application/json:
                              schema: { $ref: category.yaml }
                """, true), new SpecificationSource("category.yaml", """
                %s
                type: object
                properties:
                  name: { type: string, minLength: 3 }
                  children:
                    type: array
                    items: { $ref: '%s' }
                """.formatted(identity, reference), false));
        ParsedSystemModel uploaded = parser.parseUploadedSpecification(sources, ignored -> { });
        ParsedSystemModel reopened = parser.parseOperation(sources, "/categories", "get", ignored -> { });
        JsonNode schema = uploaded.getOperations().getFirst().getResponseSchemas().get("200").get("application/json");
        JsonNode item = schema.at("/properties/children/items");
        String referenceToDefinition = item.path("$ref").asText();
        assertTrue(referenceToDefinition.startsWith("#/definitions/"), () -> "Recursive item schema: " + item);
        String pointer = referenceToDefinition.substring(1);
        assertAll(
                () -> assertEquals(3, schema.at(pointer + "/properties/name/minLength").asInt()),
                () -> assertEquals(item, schema.at(pointer + "/properties/children/items")),
                () -> assertEquals(schema, reopened.getOperations().getFirst().getResponseSchemas().get("200").get("application/json")));
    }

    @ParameterizedTest
    @CsvSource({"tree.json, '#/components/schemas/Tree'", "'https://example.test/tree.json', 'https://example.test/tree.json'"})
    void reopensRecursionInAnEmbeddedResource(String identity, String reference) {
        List<SpecificationSource> sources = List.of(new SpecificationSource("orders.yaml", """
                openapi: 3.1.0
                info: { title: Orders, version: '1' }
                paths:
                  /orders:
                    get:
                      responses:
                        '200':
                          description: Orders
                          content:
                            application/json:
                              schema: { $ref: '%s' }
                components:
                  schemas:
                    Tree:
                      $id: '%s'
                      type: object
                      required: [name]
                      properties:
                        name: { type: string }
                        children:
                          type: array
                          items: { $ref: '#' }
                """.formatted(reference, identity), true));

        ParsedSystemModel uploaded = parser.parseUploadedSpecification(sources, ignored -> { });
        ParsedSystemModel reopened = parser.parseOperation(sources, "/orders", "get", ignored -> { });
        JsonNode schema = uploaded.getOperations().getFirst().getResponseSchemas().get("200").get("application/json");
        JsonNode tree = schema.has("$ref") ? schema.at(schema.path("$ref").asText().substring(1)) : schema;
        String target = tree.at("/properties/children/items/$ref").asText();

        assertTrue(target.startsWith("#/definitions/"), schema::toString);
        assertAll(
                () -> assertEquals("name", schema.at(target.substring(1) + "/required/0").asText()),
                () -> assertEquals(target, schema.at(target.substring(1) + "/properties/children/items/$ref").asText()),
                () -> assertEquals(schema, reopened.getOperations().getFirst().getResponseSchemas().get("200").get("application/json")));
    }

    @ParameterizedTest
    @CsvSource({"array, items, false", "object, additionalProperties, false", "array, items, true"})
    void restoresRecursiveReferencesAcrossNestedResourceIds(String type, String keyword, boolean useAnchor) {
        List<SpecificationSource> sources = List.of(new SpecificationSource("orders.yaml", """
                openapi: 3.1.0
                info: { title: Orders, version: '1' }
                paths:
                  /categories:
                    get:
                      operationId: findCategories
                      responses:
                        '200':
                          description: Categories
                          content:
                            application/json:
                              schema: { $ref: category.yaml }
                """, true), new SpecificationSource("category.yaml", """
                $id: category.yaml
                %s
                type: object
                required: [name]
                properties:
                  name: { type: string }
                  children:
                    $id: nested/children.json
                    type: %s
                    %s: { $ref: '../category.yaml%s' }
                """.formatted(useAnchor ? "$anchor: category" : "", type, keyword, useAnchor ? "#category" : "")));
        ParsedSystemModel uploaded = parser.parseUploadedSpecification(sources, ignored -> { });
        ParsedSystemModel reopened = parser.parseOperation(sources, "/categories", "get", ignored -> { });
        for (ParsedSystemModel model : List.of(uploaded, reopened)) {
            JsonNode schema = model.getOperations().getFirst().getResponseSchemas().get("200").get("application/json");
            JsonNode rootDefinition = schema.path("definitions").values().iterator().next();
            JsonNode child = rootDefinition.at("/properties/children");
            URI rootId = URI.create(schema.path("$id").asText());
            URI base = rootId.resolve(child.path("$id").asText());
            URI reference = base.resolve(child.path(keyword).path("$ref").asText());
            assertEquals(rootId.resolve(reference.getFragment() == null ? "" : "#" + reference.getFragment()), reference);
            assertEquals("name", schema.at(reference.getFragment()).path("required").path(0).asText());
        }
    }

    @Test
    void keepsBothTargetsOfAMutuallyRecursiveResponse() {
        SpecificationSource root = new SpecificationSource("orders.yaml", """
                openapi: 3.1.0
                info: { title: Orders, version: '1' }
                paths:
                  /categories:
                    get:
                      responses:
                        '200':
                          description: Categories
                          content:
                            application/json:
                              schema: { $ref: category.yaml }
                """, true);
        SpecificationSource category = new SpecificationSource("category.yaml", """
                type: object
                properties:
                  name: { type: string, minLength: 3 }
                  collection: { $ref: collection.yaml }
                """);
        SpecificationSource collection = new SpecificationSource("collection.yaml", """
                type: object
                properties:
                  members:
                    type: array
                    items: { $ref: category.yaml }
                """);
        List<SpecificationSource> sources = List.of(root, category, collection);

        ParsedOperation operation = parser.parseOperation(sources, "/categories", "get", ignored -> { }).getOperations().getFirst();

        JsonNode schema = operation.getResponseSchemas().get("200").get("application/json");
        JsonNode collectionSchema = localDefinition(schema, schema.at("/properties/collection"));
        JsonNode categorySchema = localDefinition(schema, collectionSchema.at("/properties/members/items"));
        assertAll(
                () -> assertEquals(3, categorySchema.at("/properties/name/minLength").asInt()),
                () -> assertEquals(schema.at("/properties/collection"), categorySchema.at("/properties/collection")));
    }

    @ParameterizedTest
    @CsvSource({"'#', ''", "'#category', '$anchor: category'"})
    void retainsConstraintsOnARecursiveReference(String reference, String identity) {
        SpecificationSource root = new SpecificationSource("orders.yaml", """
                openapi: 3.1.0
                info: { title: Orders, version: '1' }
                paths:
                  /categories:
                    get:
                      responses:
                        '200':
                          description: Categories
                          content:
                            application/json:
                              schema: { $ref: category.yaml }
                """, true);
        SpecificationSource category = new SpecificationSource("category.yaml", """
                %s
                type: object
                properties:
                  name: { type: string, minLength: 3 }
                  children:
                    type: array
                    items: { $ref: '%s', maxProperties: 2 }
                """.formatted(identity, reference), false);

        ParsedOperation operation = parser.parseUploadedSpecification(List.of(root, category), ignored -> { })
                .getOperations().getFirst();
        JsonNode schema = operation.getResponseSchemas().get("200").get("application/json");
        JsonNode item = schema.at("/properties/children/items");

        assertAll(
                () -> assertEquals(2, item.path("maxProperties").asInt()),
                () -> assertFalse(item.has("$ref")),
                () -> assertEquals(3, localDefinition(schema, item.at("/allOf/0")).at("/properties/name/minLength").asInt()));
    }

    private static JsonNode localDefinition(JsonNode schema, JsonNode reference) {
        String pointer = reference.path("$ref").asText();
        assertTrue(pointer.startsWith("#/definitions/"), () -> "Expected a local definition reference in " + reference);
        return schema.at(pointer.substring(1));
    }

    @Test
    void appliesParameterOverridesAfterResolvingExternalParameters() {
        SpecificationSource root = new SpecificationSource("orders.yaml", """
                openapi: 3.0.3
                info: { title: Orders, version: '1' }
                paths:
                  /orders:
                    parameters: [{ $ref: inherited.yaml }]
                    get:
                      parameters: [{ name: limit, in: query, schema: { type: integer, minimum: 1 } }]
                      responses: { '200': { description: OK } }
                    post:
                      responses: { '204': { description: Saved } }
                """, true);
        SpecificationSource inherited = new SpecificationSource("inherited.yaml", """
                name: limit
                in: query
                schema: { type: integer, minimum: 3 }
                """);
        List<SpecificationSource> sources = List.of(root, inherited);

        List<ParsedOperation> operations = parser.parseUploadedSpecification(sources, ignored -> { }).getOperations();

        Map<String, ParsedOperation> byMethod = operations.stream().collect(Collectors.toMap(ParsedOperation::getMethod, Function.identity()));
        assertAll(
                () -> assertEquals(1, parameterMinimum(byMethod.get("GET"))),
                () -> assertEquals(3, parameterMinimum(byMethod.get("POST"))));
    }

    @Test
    void reopensAnOverrideWhenOnlyTheInheritedSchemaIsMissing() {
        SpecificationSource root = new SpecificationSource("orders.yaml", """
                openapi: 3.0.3
                info: { title: Orders, version: '1' }
                paths:
                  /orders:
                    parameters: [{ $ref: inherited.yaml }]
                    get:
                      parameters: [{ name: limit, in: query, schema: { type: integer, minimum: 1 } }]
                      responses: { '200': { description: OK } }
                    post:
                      responses: { '204': { description: Saved } }
                """, true);
        SpecificationSource inherited = new SpecificationSource("inherited.yaml", """
                name: limit
                in: query
                schema: { $ref: removed.yaml }
                """);
        List<SpecificationSource> sources = List.of(root, inherited);

        ParsedOperation operation = parser.parseOperation(sources, "/orders", "get", ignored -> { }).getOperations().getFirst();

        assertEquals(1, parameterMinimum(operation));
    }

    private static int parameterMinimum(ParsedOperation operation) {
        return operation.getRequestSchema().get("parameters").at("/0/schema/minimum").asInt();
    }

    @Test
    void reopensAnOperationThatReferencesAResponseInAnotherMethod() {
        List<SpecificationSource> sources = List.of(new SpecificationSource("orders.yaml", """
                openapi: 3.0.3
                info: { title: Orders, version: '1' }
                paths:
                  /orders: { $ref: './orders-path.yaml' }
                """, true), new SpecificationSource("orders-path.yaml", """
                get:
                  operationId: findOrder
                  responses:
                    '200': { $ref: './orders-path.yaml#/post/responses/200' }
                post:
                  operationId: createOrder
                  responses:
                    '200':
                      description: Order
                      content:
                        application/json:
                          schema: { type: integer, minimum: 5 }
                """, false));
        ParsedSystemModel model = parser.parseOperation(sources, "/orders", "get", ignored -> { });
        ParsedOperation operation = model.getOperations().getFirst();
        assertAll(
                () -> assertEquals(List.of("findOrder"), model.getOperations().stream().map(ParsedOperation::getName).toList()),
                () -> assertEquals(5, operation.getResponseSchemas().get("200").at("/application~1json/minimum").asInt()));
    }

    @ParameterizedTest
    @CsvSource({
        "3.0.3, #/components/responses/Order%2EResponse",
        "3.1.0, #/components/responses/Order%2EResponse",
        "3.0.3, #/paths/~1sample/get/responses/200",
        "3.1.0, #/paths/~1sample/get/responses/200"
    })
    void extractsLocalResponseByPointer(String version, String reference) {
        List<SpecificationSource> sources = List.of(new SpecificationSource("orders.yaml", """
                openapi: %s
                info: {title: Orders, version: '1'}
                paths:
                  /orders:
                    get:
                      operationId: findOrders
                      responses:
                        '200': { $ref: '%s' }
                  /sample:
                    get:
                      operationId: sample
                      responses:
                        '200':
                          description: Sample order
                          content:
                            application/json:
                              schema: { type: integer, minimum: 1 }
                components:
                  responses:
                    Order.Response:
                      description: Order
                      content:
                        application/json:
                          schema: { type: integer, minimum: 1 }
                """.formatted(version, reference), true));

        ParsedOperation operation = parser.parseOperation(sources, "/orders", "get", ignored -> { }).getOperations().getFirst();

        JsonNode schema = operation.getResponseSchemas().get("200").at("/application~1json");
        assertEquals("integer", schema.path("type").asText());
        assertEquals(1, schema.path("minimum").asInt());
    }

    @ParameterizedTest
    @CsvSource({
        "3.0.3, #/components/responses/Order%2EResponse",
        "3.1.0, #/components/responses/Order%2EResponse",
        "3.0.3, #/paths/~1sample/get/responses/200",
        "3.1.0, #/paths/~1sample/get/responses/200"
    })
    void followsLocalResponseAliasesIntoUploadedFiles(String version, String reference) {
        List<SpecificationSource> sources = List.of(
                new SpecificationSource("orders.yaml", """
                        openapi: %s
                        info: { title: Orders, version: '1' }
                        paths:
                          /orders:
                            get:
                              operationId: find
                              responses:
                                '200': { '$ref': '%s' }
                          /sample:
                            get:
                              operationId: sample
                              responses:
                                '200': { '$ref': 'parts/responses.yaml#/Order' }
                        components:
                          responses:
                            Order.Response: { '$ref': 'parts/responses.yaml#/Order' }
                        """.formatted(version, reference), true),
                new SpecificationSource("parts/responses.yaml", """
                        Order:
                          description: Order
                          content:
                            application/json:
                              schema: { '$ref': 'amount.yaml' }
                        """),
                new SpecificationSource("parts/amount.yaml", "type: integer\nminimum: 1"));

        ParsedOperation upload = parser.parseUploadedSpecification(sources, ignored -> { }).getOperations().getFirst();
        ParsedOperation stored = parser.parseOperation(sources, "/orders", "get", ignored -> { }).getOperations().getFirst();

        assertAll(
                () -> assertEquals(1, upload.getResponseSchemas().get("200").at("/application~1json/minimum").asInt()),
                () -> assertEquals(1, stored.getResponseSchemas().get("200").at("/application~1json/minimum").asInt()));
    }

    @ParameterizedTest
    @CsvSource({"3.0.3, false", "3.1.0, false", "3.0.3, true", "3.1.0, true"})
    void readsSelectedOperationWithAMalformedUnusedPathItem(String version, boolean externalSchema) {
        SpecificationSource source = new SpecificationSource("orders.yaml", """
                openapi: %s
                info: {title: Orders, version: '1'}
                paths:
                  /orders:
                    get:
                      operationId: findOrders
                      responses:
                        '200':
                          description: Order
                          content:
                            application/json:
                              schema: %s
                  /draft:
                    $ref: '#/components/pathItems/Draft%%'
                """.formatted(version, externalSchema ? "{ $ref: 'order.yaml' }" : "{ type: integer, minimum: 1 }"), true);
        List<SpecificationSource> sources = externalSchema
                ? List.of(source, new SpecificationSource("order.yaml", "type: integer\nminimum: 1"))
                : List.of(source);

        ParsedOperation operation = parser.parseOperation(sources, "/orders", "get", ignored -> { }).getOperations().getFirst();

        assertEquals(1, operation.getResponseSchemas().get("200").at("/application~1json/minimum").asInt());
    }

    @Test
    void preservesAnInlineAmountReusedAcrossSchemaResources() {
        SpecificationSource root = new SpecificationSource("orders.yaml", """
                openapi: 3.1.0
                info: { title: Orders, version: '1' }
                paths:
                  /orders:
                    get:
                      operationId: findOrders
                      responses:
                        '200':
                          description: Order
                          content:
                            application/json:
                              schema: { $ref: 'order.yaml' }
                """, true);
        SpecificationSource order = new SpecificationSource("order.yaml", """
                $id: 'https://schemas.example.test/order.json'
                type: object
                properties:
                  total: { $ref: 'https://schemas.example.test/amount.json' }
                  refund:
                    $id: 'https://schemas.example.test/refund.json'
                    type: object
                    properties:
                      amount: { $ref: 'https://schemas.example.test/amount.json' }
                """);
        SpecificationSource amount = new SpecificationSource("amount.yaml", """
                $id: 'https://schemas.example.test/amount.json'
                type: integer
                minimum: 1
                """);

        ParsedOperation operation = parser.parseOperation(List.of(root, order, amount), "/orders", "get", ignored -> { })
                .getOperations().getFirst();

        JsonNode schema = operation.getResponseSchemas().get("200").at("/application~1json");
        JsonNode refundAmount = schema.at("/properties/refund/properties/amount");
        assertEquals("integer", refundAmount.path("type").asText());
        assertEquals(1, refundAmount.path("minimum").asInt());
        assertFalse(refundAmount.has("$id"));
        assertEquals("https://schemas.example.test/amount.json", schema.at("/properties/total/$id").asText());
    }

    @Test
    void resolvesABooleanSchemaInAnUploadedSource() {
        SpecificationSource root = new SpecificationSource("orders.yaml", """
                openapi: 3.1.0
                info: {title: Orders, version: '1.0.0'}
                paths:
                  /orders:
                    get:
                      operationId: getOrders
                      responses:
                        '200':
                          description: Orders
                          content:
                            application/json:
                              schema: { $ref: 'disabled.yaml' }
                """, true);
        SpecificationSource companion = new SpecificationSource("disabled.yaml", "false", false);

        ParsedOperation operation = parser.parseUploadedSpecification(List.of(root, companion), ignored -> { })
                .getOperations().getFirst();

        assertTrue(operation.getResponseSchemas().get("200").at("/application~1json/not").isObject());
    }

    @Test
    void convertsInlineTuplesWithoutReferencesAndLeavesExamplesAlone() {
        List<SpecificationSource> sources = List.of(new SpecificationSource("point.yaml", """
                openapi: 3.1.0
                info: {title: Points, version: '1'}
                paths:
                  /points:
                    get:
                      operationId: findPoints
                      responses:
                        '200':
                          description: Points
                          content:
                            application/json:
                              schema:
                                type: array
                                prefixItems: [{type: number}, {type: string}]
                                items: false
                                example: {prefixItems: [1, 2], items: false}
                """, true));

        ParsedOperation uploaded = parser.parseUploadedSpecification(sources, ignored -> { }).getOperations().getFirst();
        ParsedOperation reopened = parser.parseOperation(sources, "/points", "get", ignored -> { }).getOperations().getFirst();
        JsonNode schema = uploaded.getResponseSchemas().get("200").get("application/json");

        assertAll(
                () -> assertEquals("number", schema.at("/items/0/type").asText()),
                () -> assertEquals("string", schema.at("/items/1/type").asText()),
                () -> assertEquals("false", schema.path("additionalItems").asText()),
                () -> assertEquals(2, schema.at("/example/prefixItems/1").asInt()),
                () -> assertEquals(schema, reopened.getResponseSchemas().get("200").get("application/json")));
    }

    @Test
    void resolvesComponentReferencesInDraft7TuplePositions() {
        String spec = """
                openapi: 3.1.0
                info: {title: Orders, version: '1.0.0'}
                paths:
                  /orders:
                    get:
                      operationId: getOrders
                      responses:
                        '200':
                          description: Orders
                          content:
                            application/json:
                              schema:
                                type: array
                                prefixItems:
                                  - $ref: '#/components/schemas/OrderId'
                                items: false
                components:
                  schemas:
                    OrderId: {type: integer}
                """;

        JsonNode response = parse(spec).getOperations().getFirst()
                .getResponseSchemas().get("200").get("application/json");

        assertAll(
                () -> assertFalse(response.has("prefixItems")),
                () -> assertEquals("#/definitions/OrderId", response.at("/items/0/$ref").asText()),
                () -> assertEquals("integer", response.at("/definitions/OrderId/type").asText()),
                () -> assertEquals("false", response.at("/additionalItems").asText()));
    }

    @Test
    @DisplayName("OpenAPI 3.1: `type` is preserved on properties and $ref is inlined into definitions")
    void openApi31PreservesTypeAndResolvesRefs() {
        String spec = """
                {
                  "openapi": "3.1.0",
                  "info": {"title": "Test", "version": "1.0.0"},
                  "paths": {
                    "/things": {
                      "post": {
                        "operationId": "createThing",
                        "requestBody": {
                          "required": true,
                          "content": {
                            "application/json": {
                              "schema": {"$ref": "#/components/schemas/ThingRequest"}
                            }
                          }
                        },
                        "responses": {
                          "200": {
                            "description": "OK",
                            "content": {
                              "application/json": {
                                "schema": {"$ref": "#/components/schemas/ThingResponse"}
                              }
                            }
                          }
                        }
                      }
                    }
                  },
                  "components": {
                    "schemas": {
                      "ThingRequest": {
                        "properties": {
                          "name": {"type": "string"},
                          "labels": {
                            "type": "array",
                            "items": {"$ref": "#/components/schemas/LabelDTO"}
                          }
                        }
                      },
                      "ThingResponse": {
                        "properties": {
                          "id": {"type": "string"}
                        }
                      },
                      "LabelDTO": {
                        "properties": {
                          "name": {"type": "string"}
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

        // 1. `type` survives on primitive properties.
        //    (The top-level ThingRequest schema has no `type` in source; that's valid 3.1
        //    where the shape is implied by `properties`. We're checking leaf types.)
        assertEquals("string", requestSchema.at("/properties/name/type").asText());
        assertEquals("array", requestSchema.at("/properties/labels/type").asText());

        // 2. Nested $ref is rewritten to #/definitions/... and the target is inlined.
        //    This exercises the resolver's structural recursion (no `type` on top level).
        assertEquals("#/definitions/LabelDTO",
                requestSchema.at("/properties/labels/items/$ref").asText());
        JsonNode labelDef = requestSchema.at("/definitions/LabelDTO");
        assertFalse(labelDef.isMissingNode(), "LabelDTO must be inlined into definitions");
        assertEquals("string", labelDef.at("/properties/name/type").asText());

        // Response schema gets the same treatment.
        JsonNode responseSchema = op.getResponseSchemas().get("200").get("application/json");
        assertNotNull(responseSchema, "response schema for 200/application/json is missing");
        assertEquals("string", responseSchema.at("/properties/id/type").asText());
    }

    @Test
    @DisplayName("OpenAPI 3.1 resolves nested component refs without rewriting data values")
    void openApi31ResolvesNestedSchemaKeywords() {
        String spec = """
                {
                  "openapi": "3.1.0",
                  "info": {"title": "Test", "version": "1.0.0"},
                  "paths": {
                    "/things": {
                      "get": {
                        "operationId": "getThings",
                        "responses": {
                          "200": {
                            "description": "OK",
                            "content": {
                              "application/json": {
                                "schema": {
                                  "type": "object",
                                  "properties": {
                                    "byId": {
                                      "type": "object",
                                      "additionalProperties": {"$ref": "#/components/schemas/Address"}
                                    },
                                    "matrix": {
                                      "type": "array",
                                      "items": {
                                        "type": "array",
                                        "items": {"$ref": "#/components/schemas/Address"}
                                      }
                                    },
                                    "composite": {
                                      "properties": {"code": {"$ref": "#/components/schemas/Code"}},
                                      "allOf": [{"properties": {"alias": {"$ref": "#/components/schemas/Address"}}}]
                                    },
                                    "excluded": {
                                      "not": {"properties": {"value": {"$ref": "#/components/schemas/Address"}}}
                                    },
                                    "records": {
                                      "type": "object",
                                      "patternProperties": {"^item-": {"$ref": "#/components/schemas/Address"}}
                                    },
                                    "literal": {
                                      "const": {"$ref": "#/components/schemas/Address"},
                                      "enum": [{"$ref": "#/components/schemas/Address"}],
                                      "default": {"$ref": "#/components/schemas/Address"},
                                      "example": {"$ref": "#/components/schemas/Address"},
                                      "examples": [{"$ref": "#/components/schemas/Address"}]
                                    }
                                  },
                                  "definitions": {"Local": {"properties": {"value": {"$ref": "#/components/schemas/Address"}}}},
                                  "$defs": {"DollarLocal": {"properties": {"value": {"$ref": "#/components/schemas/Code"}}}}
                                }
                              }
                            }
                          }
                        }
                      }
                    }
                  },
                  "components": {
                    "schemas": {
                      "Address": {"type": "object", "properties": {"city": {"type": "string"}}},
                      "Code": {"type": "integer"}
                    }
                  }
                }
                """;

        ParsedOperation operation = parse(spec).getOperations().getFirst();
        JsonNode responseSchema = operation.getResponseSchemas().get("200").get("application/json");

        Map<String, String> expected = Map.ofEntries(
                Map.entry("/properties/byId/additionalProperties/$ref", "#/definitions/Address"),
                Map.entry("/properties/matrix/items/items/$ref", "#/definitions/Address"),
                Map.entry("/properties/composite/properties/code/$ref", "#/definitions/Code"),
                Map.entry("/properties/composite/allOf/0/properties/alias/$ref", "#/definitions/Address"),
                Map.entry("/properties/excluded/not/properties/value/$ref", "#/definitions/Address"),
                Map.entry("/properties/records/patternProperties/^item-/$ref", "#/definitions/Address"),
                Map.entry("/definitions/Local/properties/value/$ref", "#/definitions/Address"),
                Map.entry("/$defs/DollarLocal/properties/value/$ref", "#/definitions/Code"),
                Map.entry("/properties/literal/const/$ref", "#/components/schemas/Address"),
                Map.entry("/properties/literal/enum/0/$ref", "#/components/schemas/Address"),
                Map.entry("/properties/literal/default/$ref", "#/components/schemas/Address"),
                Map.entry("/properties/literal/example/$ref", "#/components/schemas/Address"),
                Map.entry("/properties/literal/examples/0/$ref", "#/components/schemas/Address"),
                Map.entry("/definitions/Address/type", "object"),
                Map.entry("/definitions/Code/type", "integer"));
        assertAll(expected.entrySet().stream().map(entry -> () ->
                assertEquals(entry.getValue(), responseSchema.at(entry.getKey()).asText(), entry.getKey())));
    }

    @Test
    @DisplayName("OpenAPI 3.1: JSON Schema 2020-12 keywords (const, numeric exclusiveMinimum) survive import")
    void openApi31PreservesJsonSchemaKeywords() {
        String spec = """
                {
                  "openapi": "3.1.0",
                  "info": {"title": "Test", "version": "1.0.0"},
                  "paths": {
                    "/money": {
                      "post": {
                        "operationId": "createMoney",
                        "requestBody": {
                          "content": {
                            "application/json": {
                              "schema": {"$ref": "#/components/schemas/Money"}
                            }
                          }
                        },
                        "responses": {"200": {"description": "OK"}}
                      }
                    }
                  },
                  "components": {
                    "schemas": {
                      "Money": {
                        "properties": {
                          "amount": {"type": "number", "exclusiveMinimum": 0},
                          "currency": {"const": "USD"}
                        }
                      }
                    }
                  }
                }
                """;

        ParsedSystemModel model = parse(spec);

        assertNotNull(model);
        ParsedOperation op = model.getOperations().getFirst();
        JsonNode requestSchema = op.getRequestSchema().get("application/json");
        assertNotNull(requestSchema, "request schema for application/json is missing");

        // 3.1 keeps exclusiveMinimum as a number, not the 3.0 boolean.
        JsonNode exclusiveMinimum = requestSchema.at("/properties/amount/exclusiveMinimum");
        assertFalse(exclusiveMinimum.isMissingNode(), "exclusiveMinimum must survive import");
        assertEquals(0, exclusiveMinimum.asInt());

        // const replaces a single-element enum in 3.1.
        assertEquals("USD", requestSchema.at("/properties/currency/const").asText());
    }

    @Test
    @DisplayName("OpenAPI 3.1: a top-level array response inlines its item $ref into definitions")
    void openApi31TopLevelArrayResponseInlinesItemRef() {
        String spec = """
                {
                  "openapi": "3.1.0",
                  "info": {"title": "Test", "version": "1.0.0"},
                  "paths": {
                    "/pets": {
                      "get": {
                        "operationId": "listPets",
                        "responses": {
                          "200": {
                            "description": "OK",
                            "content": {
                              "application/json": {
                                "schema": {"$ref": "#/components/schemas/Pets"}
                              }
                            }
                          }
                        }
                      }
                    }
                  },
                  "components": {
                    "schemas": {
                      "Pet": {
                        "type": "object",
                        "required": ["id", "name"],
                        "properties": {
                          "id": {"type": "integer", "format": "int64"},
                          "name": {"type": "string"},
                          "tag": {"type": "string"}
                        }
                      },
                      "Pets": {
                        "type": "array",
                        "items": {"$ref": "#/components/schemas/Pet"},
                        "x-response-example": {"if": {"$ref": "#/components/schemas/Pet"}}
                      }
                    }
                  }
                }
                """;

        ParsedSystemModel model = parse(spec);

        assertNotNull(model);
        ParsedOperation op = model.getOperations().getFirst();
        JsonNode responseSchema = op.getResponseSchemas().get("200").get("application/json");
        assertNotNull(responseSchema, "response schema for 200/application/json is missing");

        // The array keeps its shape and must NOT pick up a spurious top-level $ref.
        assertEquals("array", responseSchema.at("/type").asText());
        assertTrue(responseSchema.at("/$ref").isMissingNode(), "array schema must not get a spurious $ref");
        assertEquals("#/definitions/Pet", responseSchema.at("/items/$ref").asText());
        assertEquals("#/components/schemas/Pet", responseSchema.at("/x-response-example/if/$ref").asText());

        // The item component is inlined as the real object, not a copy of the array node.
        JsonNode petDef = responseSchema.at("/definitions/Pet");
        assertFalse(petDef.isMissingNode(), "Pet must be inlined into definitions");
        assertEquals("object", petDef.at("/type").asText());
        assertEquals("string", petDef.at("/properties/name/type").asText());
        assertTrue(petDef.at("/$ref").isMissingNode(), "inlined Pet must not be the self-referential array node");
    }

    @Test
    @DisplayName("OpenAPI 3.1: boolean schemas (items: false) do not break sibling $ref resolution")
    void openApi31BooleanSchemasDoNotBreakRefResolution() {
        // `items: false` is a JSON Schema 2020-12 boolean schema, valid in 3.1 (e.g. closing a
        // prefixItems tuple). The resolver must skip it as a non-ref node rather than fail.
        String spec = """
                {
                  "openapi": "3.1.0",
                  "info": {"title": "Test", "version": "1.0.0"},
                  "paths": {
                    "/images": {
                      "post": {
                        "operationId": "createImage",
                        "requestBody": {
                          "content": {
                            "application/json": {
                              "schema": {"$ref": "#/components/schemas/Image"}
                            }
                          }
                        },
                        "responses": {"200": {"description": "OK"}}
                      }
                    }
                  },
                  "components": {
                    "schemas": {
                      "Image": {
                        "type": "object",
                        "properties": {
                          "tag": {"$ref": "#/components/schemas/Tag"},
                          "aspectRatio": {
                            "type": "array",
                            "prefixItems": [{"type": "integer"}, {"type": "integer"}],
                            "items": false
                          }
                        },
                        "additionalProperties": false
                      },
                      "Tag": {
                        "type": "object",
                        "properties": {"name": {"type": "string"}}
                      }
                    }
                  }
                }
                """;

        ParsedSystemModel model = parse(spec);

        assertNotNull(model);
        ParsedOperation op = model.getOperations().getFirst();
        JsonNode requestSchema = op.getRequestSchema().get("application/json");
        assertNotNull(requestSchema, "request schema for application/json is missing");

        JsonNode ratio = requestSchema.at("/properties/aspectRatio");
        assertEquals(2, ratio.path("items").size());
        assertTrue(ratio.path("additionalItems").isBoolean());
        assertFalse(ratio.path("additionalItems").asBoolean());

        // The sibling $ref still resolves and inlines despite the boolean schema next to it.
        assertEquals("#/definitions/Tag", requestSchema.at("/properties/tag/$ref").asText());
        assertEquals("string", requestSchema.at("/definitions/Tag/properties/name/type").asText());
    }

    @Test
    void escapesNestedComponentPointersInExtractedDefinitions() {
        String spec = """
                openapi: 3.1.0
                info: {title: Orders, version: '1.0.0'}
                paths:
                  /orders:
                    get:
                      operationId: getOrder
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema:
                                type: object
                                properties:
                                  count: { $ref: '#/components/schemas/Order/$defs/Count' }
                                  total: { $ref: '#/components/schemas/Order/$defs/Total' }
                components:
                  schemas:
                    Order:
                      type: object
                      $defs:
                        Count: { type: integer }
                        Total: { type: number }
                """;

        JsonNode response = parse(spec).getOperations().getFirst()
                .getResponseSchemas().get("200").get("application/json");
        String countRef = response.at("/properties/count/$ref").asText();
        String totalRef = response.at("/properties/total/$ref").asText();

        assertAll(
                () -> assertEquals("#/definitions/Order~1$defs~1Count", countRef),
                () -> assertEquals("#/definitions/Order~1$defs~1Total", totalRef),
                () -> assertEquals("integer", response.at(countRef.substring(1) + "/type").asText()),
                () -> assertEquals("number", response.at(totalRef.substring(1) + "/type").asText()));
    }

    @Test
    void parseOperationsResolvesSelectedBatchWhileIgnoringUnselectedMissingCompanion() {
        SpecificationSource root = new SpecificationSource("openapi.yaml", """
                openapi: 3.0.3
                info: {title: Orders, version: '1.0.0'}
                paths:
                  /orders:
                    get:
                      operationId: listOrders
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema: { $ref: 'common.yaml#/components/schemas/OrderId' }
                  /payments:
                    post:
                      operationId: createPayment
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema: { $ref: 'common.yaml#/components/schemas/OrderId' }
                  /draft:
                    get:
                      operationId: draftEndpoint
                      responses:
                        '200':
                          description: Draft
                          content:
                            application/json:
                              schema: { $ref: 'missing-draft.yaml#/components/schemas/Draft' }
                """, true);
        SpecificationSource common = new SpecificationSource("common.yaml", """
                components:
                  schemas:
                    OrderId: { type: integer }
                """, false);
        List<SpecificationSource> sources = List.of(root, common);

        assertThrows(SpecificationParserException.class, () -> parser.parseStoredSpecification(sources));

        ParsedSystemModel batch = parser.parseOperations(sources, List.of(
                new SwaggerSpecificationParser.OperationLocation("/orders", "GET"),
                new SwaggerSpecificationParser.OperationLocation("/payments", "POST")), ignored -> { });

        assertEquals(2, batch.getOperations().size());
        assertEquals("integer", batch.getOperations().get(0).getResponseSchemas().get("200")
                .at("/application~1json/type").asText());
        assertEquals("integer", batch.getOperations().get(1).getResponseSchemas().get("200")
                .at("/application~1json/type").asText());

        assertThrows(SpecificationParserException.class, () -> parser.parseOperations(sources, List.of(
                new SwaggerSpecificationParser.OperationLocation("/draft", "GET")), ignored -> { }));
    }

    @Test
    void resolvesPercentEncodedNestedDefinitionsWithSpacesSlashesAndPercentSigns() {
        String spec = """
                openapi: 3.1.0
                info: {title: Orders, version: '1.0.0'}
                paths:
                  /orders:
                    get:
                      operationId: getOrder
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema:
                                type: object
                                properties:
                                  taxRate: { $ref: '#/components/schemas/Order/$defs/Tax%20Rate' }
                                  taxSlash: { $ref: '#/components/schemas/Order/$defs/Tax%20~1%20Rate' }
                                  pct: { $ref: '#/components/schemas/Order/$defs/100%25%20Tax' }
                                  count: { $ref: '#/components/schemas/Order/$defs/Count' }
                components:
                  schemas:
                    Order:
                      type: object
                      $defs:
                        'Tax Rate': { type: integer }
                        'Tax / Rate': { type: number }
                        '100% Tax': { type: string }
                        Count: { type: integer }
                """;

        JsonNode response = parse(spec).getOperations().getFirst()
                .getResponseSchemas().get("200").get("application/json");
        String taxRateRef = response.at("/properties/taxRate/$ref").asText();
        String taxSlashRef = response.at("/properties/taxSlash/$ref").asText();
        String pctRef = response.at("/properties/pct/$ref").asText();
        String countRef = response.at("/properties/count/$ref").asText();

        assertAll(
                () -> assertEquals("#/definitions/Order~1$defs~1Tax%20Rate", taxRateRef),
                () -> assertEquals("#/definitions/Order~1$defs~1Tax%20~01%20Rate", taxSlashRef),
                () -> assertEquals("#/definitions/Order~1$defs~1100%25%20Tax", pctRef),
                () -> assertEquals("#/definitions/Order~1$defs~1Count", countRef),
                () -> assertEquals("integer", response.at(java.net.URI.create(taxRateRef).getFragment() + "/type").asText()),
                () -> assertEquals("number", response.at(java.net.URI.create(taxSlashRef).getFragment() + "/type").asText()),
                () -> assertEquals("string", response.at(java.net.URI.create(pctRef).getFragment() + "/type").asText()),
                () -> assertEquals("integer", response.at(java.net.URI.create(countRef).getFragment() + "/type").asText()));
    }

    @Test
    void parseOperationsTracksMethodsPerReferencedPathItemAndSupportsSharedPathItems() {
        for (String version : List.of("3.0.3", "3.1.0")) {
            for (boolean missingInRequestBody : List.of(false, true)) {
                String draftPost = missingInRequestBody
                        ? """
                                post:
                                  operationId: draftCreateOrder
                                  requestBody:
                                    content:
                                      application/json:
                                        schema: { $ref: 'draft-schema.yaml#/components/schemas/Draft' }
                                  responses:
                                    '200': { description: OK }
                                """
                        : """
                                post:
                                  operationId: draftCreateOrder
                                  responses:
                                    '200':
                                      description: OK
                                      content:
                                        application/json:
                                          schema: { $ref: 'draft-schema.yaml#/components/schemas/Draft' }
                                """;
                SpecificationSource root = new SpecificationSource("openapi.yaml", """
                        openapi: %s
                        info: {title: Orders, version: '1.0.0'}
                        paths:
                          /orders:
                            $ref: 'orders-path.yaml'
                          /refunds:
                            $ref: 'refunds-path.yaml'
                        """.formatted(version), true);
                SpecificationSource ordersPath = new SpecificationSource("orders-path.yaml", """
                        get:
                          operationId: getOrders
                          responses:
                            '200':
                              description: OK
                              content:
                                application/json:
                                  schema: { type: integer }
                        %s
                        """.formatted(draftPost), false);
                SpecificationSource refundsPath = new SpecificationSource("refunds-path.yaml", """
                        post:
                          operationId: createRefund
                          responses:
                            '200':
                              description: OK
                              content:
                                application/json:
                                  schema: { type: string }
                        """, false);

                ParsedSystemModel batch = parser.parseOperations(List.of(root, ordersPath, refundsPath), List.of(
                        new SwaggerSpecificationParser.OperationLocation("/orders", "GET"),
                        new SwaggerSpecificationParser.OperationLocation("/refunds", "POST")), ignored -> { });

                assertEquals(2, batch.getOperations().size());
                assertEquals("integer", batch.getOperations().stream()
                        .filter(op -> "/orders".equals(op.getPath()))
                        .findFirst().orElseThrow()
                        .getResponseSchemas().get("200").at("/application~1json/type").asText());
                assertEquals("string", batch.getOperations().stream()
                        .filter(op -> "/refunds".equals(op.getPath()))
                        .findFirst().orElseThrow()
                        .getResponseSchemas().get("200").at("/application~1json/type").asText());
            }
        }

        // Two selected paths sharing one Path Item with distinct local overlays and an unsaved draft DELETE.
        SpecificationSource sharedRoot = new SpecificationSource("openapi.yaml", """
                openapi: 3.1.0
                info: {title: Shared, version: '1.0.0'}
                paths:
                  /orders-a:
                    $ref: 'shared-path.yaml'
                    summary: Orders A
                  /orders-b:
                    $ref: 'shared-path.yaml'
                    summary: Orders B
                """, true);
        SpecificationSource sharedPath = new SpecificationSource("shared-path.yaml", """
                get:
                  operationId: getShared
                  responses:
                    '200':
                      description: OK
                      content:
                        application/json:
                          schema: { type: integer }
                post:
                  operationId: postShared
                  responses:
                    '200':
                      description: OK
                      content:
                        application/json:
                          schema: { type: string }
                delete:
                  operationId: draftDelete
                  responses:
                    '200':
                      description: OK
                      content:
                        application/json:
                          schema: { $ref: 'missing-delete.yaml#/components/schemas/Deleted' }
                """, false);

        ParsedSystemModel sharedBatch = parser.parseOperations(List.of(sharedRoot, sharedPath), List.of(
                new SwaggerSpecificationParser.OperationLocation("/orders-a", "GET"),
                new SwaggerSpecificationParser.OperationLocation("/orders-b", "POST")), ignored -> { });

        assertEquals(2, sharedBatch.getOperations().size());
        assertEquals("integer", sharedBatch.getOperations().stream()
                .filter(op -> "/orders-a".equals(op.getPath()) && "GET".equals(op.getMethod()))
                .findFirst().orElseThrow()
                .getResponseSchemas().get("200").at("/application~1json/type").asText());
        assertEquals("string", sharedBatch.getOperations().stream()
                .filter(op -> "/orders-b".equals(op.getPath()) && "POST".equals(op.getMethod()))
                .findFirst().orElseThrow()
                .getResponseSchemas().get("200").at("/application~1json/type").asText());
    }

    @Test
    void resolvesOpenApi31CompanionSchemasByDeclaredRelativeAndAbsoluteIdsAndAnchors() {
        SpecificationSource root = new SpecificationSource("orders.yaml", """
                openapi: 3.1.0
                info: {title: Orders, version: '1.0.0'}
                paths:
                  /relative:
                    get:
                      operationId: getRelative
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema: { $ref: './defs/address-id.json' }
                  /via-companion:
                    get:
                      operationId: getViaCompanion
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema: { $ref: './defs/order.json' }
                  /absolute-pointer:
                    get:
                      operationId: getAbsolutePointer
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema: { $ref: 'https://example.com/schemas/billing#/$defs/Zip' }
                  /absolute-anchor:
                    get:
                      operationId: getAbsoluteAnchor
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema: { $ref: 'https://example.com/schemas/billing#zipAnchor' }
                """, true);
        SpecificationSource address = new SpecificationSource("defs/address.json",
                "{\"$id\":\"address-id.json\",\"type\":\"integer\"}", false);
        SpecificationSource order = new SpecificationSource("defs/order.json",
                "{\"type\":\"object\",\"properties\":{\"addr\":{\"$ref\":\"./address-id.json\"}}}", false);
        SpecificationSource billing = new SpecificationSource("defs/billing.json",
                "{\"$id\":\"https://example.com/schemas/billing\",\"$defs\":{\"Zip\":{\"$anchor\":\"zipAnchor\",\"type\":\"string\"}}}",
                false);
        SpecificationSource otherVersion = new SpecificationSource("v2.yaml", """
                openapi: 3.1.0
                info: {title: Orders, version: '2.0.0'}
                components:
                  schemas:
                    Override:
                      $id: 'https://example.com/schemas/billing'
                      $defs:
                        Zip: { type: boolean }
                paths: {}
                """, false);

        ParsedSystemModel parsed = parser.parseUploadedSpecification(List.of(root, address, order, billing, otherVersion), ignored -> { });

        assertEquals("integer", parsed.getOperations().stream()
                .filter(op -> "/relative".equals(op.getPath())).findFirst().orElseThrow()
                .getResponseSchemas().get("200").at("/application~1json/type").asText());
        assertEquals("integer", parsed.getOperations().stream()
                .filter(op -> "/via-companion".equals(op.getPath())).findFirst().orElseThrow()
                .getResponseSchemas().get("200").at("/application~1json/properties/addr/type").asText());
        assertEquals("string", parsed.getOperations().stream()
                .filter(op -> "/absolute-pointer".equals(op.getPath())).findFirst().orElseThrow()
                .getResponseSchemas().get("200").at("/application~1json/type").asText());
        assertEquals("string", parsed.getOperations().stream()
                .filter(op -> "/absolute-anchor".equals(op.getPath())).findFirst().orElseThrow()
                .getResponseSchemas().get("200").at("/application~1json/type").asText());
    }

    @Test
    void standaloneParseSpecificationAllowsUnresolvedExternalResponseRefsWhileStrictPathsRejectThem() {
        for (String version : List.of("3.0.3", "3.1.0")) {
            String spec = """
                    openapi: %s
                    info: {title: Orders, version: '1.0.0'}
                    paths:
                      /orders:
                        get:
                          operationId: find
                          responses:
                            '200': { $ref: 'response.yaml' }
                    """.formatted(version);
            List<SpecificationSource> sources = List.of(new SpecificationSource("orders.yaml", spec, true));

            ParsedSystemModel standalone = parser.parseSpecification("orders", sources, warning -> { });
            assertEquals(1, standalone.getOperations().size());
            ParsedOperation operation = standalone.getOperations().getFirst();
            assertEquals("find", operation.getName());
            assertTrue(operation.getResponseSchemas().containsKey("200"));
            assertTrue(operation.getResponseSchemas().get("200").isEmpty());

            assertThrows(SpecificationParserException.class,
                    () -> parser.parseUploadedSpecification(sources, warning -> { }));
            assertThrows(SpecificationParserException.class,
                    () -> parser.parseStoredSpecification(sources));
        }
    }

    @Test
    void resolvesSingleFileOpenApi31EmbeddedResourceIdsAndAnchors() {
        SpecificationSource root = new SpecificationSource("orders.yaml", """
                openapi: 3.1.0
                info: {title: Orders, version: '1.0.0'}
                paths:
                  /relative:
                    get:
                      operationId: getRelative
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema: { $ref: 'value.json' }
                  /relative-anchor:
                    get:
                      operationId: getRelativeAnchor
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema: { $ref: 'value.json#nestedAmount' }
                  /absolute:
                    get:
                      operationId: getAbsolute
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema: { $ref: 'https://example.com/schemas/abs-value.json' }
                  /absolute-anchor:
                    get:
                      operationId: getAbsoluteAnchor
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema: { $ref: 'https://example.com/schemas/abs-value.json#absAmount' }
                components:
                  schemas:
                    RelativeAmount:
                      $id: value.json
                      type: integer
                      $defs:
                        Nested:
                          $anchor: nestedAmount
                          type: integer
                    AbsoluteAmount:
                      $id: 'https://example.com/schemas/abs-value.json'
                      type: integer
                      $defs:
                        Nested:
                          $anchor: absAmount
                          type: integer
                """, true);

        for (ParsedSystemModel parsed : List.of(
                parser.parseUploadedSpecification(List.of(root), ignored -> { }),
                parser.parseStoredSpecification(List.of(root)))) {
            for (String path : List.of("/relative", "/relative-anchor", "/absolute", "/absolute-anchor")) {
                assertEquals("integer", parsed.getOperations().stream()
                        .filter(op -> path.equals(op.getPath())).findFirst().orElseThrow()
                        .getResponseSchemas().get("200").at("/application~1json/type").asText(), path);
            }
        }
    }

    @Test
    void resolvesCompanionRelativeResourceScopeWithoutDoubleBaseResolution() {
        SpecificationSource root = new SpecificationSource("orders.yaml", """
                openapi: 3.1.0
                info: {title: Orders, version: '1.0.0'}
                paths:
                  /scoped-id:
                    get:
                      operationId: getScopedId
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema: { $ref: 'order.yaml' }
                  /physical-control:
                    get:
                      operationId: getPhysicalControl
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema: { $ref: 'physical-order.yaml' }
                  /flat-id-control:
                    get:
                      operationId: getFlatIdControl
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema: { $ref: 'flat-order.yaml' }
                """, true);
        SpecificationSource order = new SpecificationSource("order.yaml", """
                $id: schemas/order.json
                type: object
                properties:
                  amount: { $ref: 'value.json' }
                  nestedAmount: { $ref: 'value.json#/$defs/Nested' }
                """, false);
        SpecificationSource otherFile = new SpecificationSource("schemas/other-file.yaml", """
                $id: value.json
                type: integer
                $defs:
                  Nested:
                    type: integer
                """, false);
        SpecificationSource physicalOrder = new SpecificationSource("physical-order.yaml", """
                $id: schemas/physical-order.json
                type: object
                properties:
                  amount: { $ref: 'physical-value.json' }
                """, false);
        SpecificationSource physicalValue = new SpecificationSource("schemas/physical-value.json",
                "{\"type\":\"integer\"}", false);
        SpecificationSource flatOrder = new SpecificationSource("flat-order.yaml", """
                type: object
                properties:
                  amount: { $ref: 'flat-value.json' }
                """, false);
        SpecificationSource flatOther = new SpecificationSource("flat-other.yaml", """
                $id: flat-value.json
                type: integer
                """, false);

        ParsedSystemModel parsed = parser.parseUploadedSpecification(
                List.of(root, order, otherFile, physicalOrder, physicalValue, flatOrder, flatOther), ignored -> { });

        JsonNode scopedSchema = parsed.getOperations().stream()
                .filter(op -> "/scoped-id".equals(op.getPath())).findFirst().orElseThrow()
                .getResponseSchemas().get("200").at("/application~1json");
        assertEquals("integer", scopedSchema.at("/properties/amount/type").asText());
        assertEquals("integer", scopedSchema.at("/properties/nestedAmount/type").asText());
        assertEquals("integer", parsed.getOperations().stream()
                .filter(op -> "/physical-control".equals(op.getPath())).findFirst().orElseThrow()
                .getResponseSchemas().get("200").at("/application~1json/properties/amount/type").asText());
        assertEquals("integer", parsed.getOperations().stream()
                .filter(op -> "/flat-id-control".equals(op.getPath())).findFirst().orElseThrow()
                .getResponseSchemas().get("200").at("/application~1json/properties/amount/type").asText());
    }

    @Test
    void resolvesRootEmbeddedSchemaResourceIdAndAnchorFromNestedCompanion() {
        SpecificationSource root = new SpecificationSource("inventory.yaml", """
                openapi: 3.1.0
                info: {title: Inventory, version: '2'}
                paths:
                  /stock:
                    get:
                      operationId: findStock
                      responses:
                        '200':
                          description: Stock
                          content:
                            application/json:
                              schema: { $ref: 'components/stock.yaml' }
                components:
                  schemas:
                    Amount:
                      $id: number.json
                      $anchor: amount
                      type: integer
                      minimum: 1
                """, true);
        SpecificationSource stock = new SpecificationSource("components/stock.yaml", """
                type: object
                properties:
                  count: { $ref: '../number.json' }
                  anchoredCount: { $ref: '../number.json#amount' }
                """, false);

        for (ParsedSystemModel parsed : List.of(
                parser.parseUploadedSpecification(List.of(root, stock), ignored -> { }),
                parser.parseStoredSpecification(List.of(root, stock)))) {
            JsonNode schema = parsed.getOperations().getFirst()
                    .getResponseSchemas().get("200").at("/application~1json");
            assertEquals("integer", schema.at("/properties/count/type").asText());
            assertEquals(1, schema.at("/properties/count/minimum").asInt());
            assertEquals("#/properties/count", schema.at("/properties/anchoredCount/$ref").asText());
        }
    }

    @Test
    void duplicateOpenApiSourcePathDiagnosticOmitsSourceContents() {
        String firstBody = """
                openapi: 3.1.0
                info: {title: SecretOrdersFirst, version: '1.0.0'}
                paths: {}
                """;
        String secondBody = """
                openapi: 3.1.0
                info: {title: SecretOrdersSecond, version: '2.0.0'}
                paths: {}
                """;
        SpecificationSource first = new SpecificationSource("orders.yaml", firstBody, true);
        SpecificationSource second = new SpecificationSource("./orders.yaml", secondBody, true);

        SpecificationParserException rootSelectionError = assertThrows(
                SpecificationParserException.class,
                () -> SwaggerSpecificationParser.selectUploadRoot(List.of(first, second)));
        assertTrue(rootSelectionError.getMessage().contains("orders.yaml"));
        assertFalse(rootSelectionError.getMessage().contains("SecretOrdersFirst"));
        assertFalse(rootSelectionError.getMessage().contains("SecretOrdersSecond"));

        SpecificationParserException parseError = assertThrows(
                SpecificationParserException.class,
                () -> parser.parseUploadedSpecification(List.of(first, second), ignored -> { }));
        String parseDiagnostic = parseError.getMessage() + " "
                + (parseError.getCause() == null ? "" : parseError.getCause().getMessage());
        assertTrue(parseDiagnostic.contains("orders.yaml"));
        assertFalse(parseDiagnostic.contains("SecretOrdersFirst"));
        assertFalse(parseDiagnostic.contains("SecretOrdersSecond"));
    }
}
