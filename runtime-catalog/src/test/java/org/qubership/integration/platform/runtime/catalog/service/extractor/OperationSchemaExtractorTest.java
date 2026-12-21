package org.qubership.integration.platform.runtime.catalog.service.extractor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import graphql.parser.ParserEnvironment;
import graphql.parser.ParserOptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.qubership.integration.platform.library.constants.CamelOptions;
import org.qubership.integration.platform.parsers.Parser;
import org.qubership.integration.platform.parsers.SpecificationParser;
import org.qubership.integration.platform.parsers.impl.GraphqlSpecificationParser;
import org.qubership.integration.platform.parsers.impl.OpenApiMapperResolver;
import org.qubership.integration.platform.parsers.impl.SwaggerSpecificationParser;
import org.qubership.integration.platform.parsers.model.ParsedOperation;
import org.qubership.integration.platform.parsers.model.ParsedSystemModel;
import org.qubership.integration.platform.parsers.model.ParsedSystemModelImpl;
import org.qubership.integration.platform.parsers.resolvers.SwaggerSchemaResolver;
import org.qubership.integration.platform.parsers.schemas.impl.DefaultSchemaProcessor;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.SpecificationImportException;
import org.qubership.integration.platform.runtime.catalog.model.system.OperationProtocol;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.IntegrationSystem;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.Operation;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationGroup;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationSource;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SystemModel;
import org.qubership.integration.platform.runtime.catalog.service.OperationService;
import org.qubership.integration.platform.runtime.catalog.service.ddsgenerator.elements.ElementTemplateUtils;
import org.qubership.integration.platform.runtime.catalog.service.ddsgenerator.elements.JsonSchemaParser;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OperationSchemaExtractorTest {

    private static final String SOURCE = """
            openapi: 3.0.3
            info: {title: Payments, version: "1.1"}
            paths:
              /payments:
                post:
                  operationId: createPayment
                  requestBody:
                    content:
                      application/json:
                        schema: {type: string}
                  responses:
                    "204": {description: Created}
            """;
    private final OperationSchemaExtractor extractor = ExtractorTestParsers.extractor();

    @Test
    void legacyExportParsesCurrentGraphqlSourceOnce() {
        graphql.parser.Parser parser = spy(new graphql.parser.Parser());
        GraphqlSpecificationParser graphql = new GraphqlSpecificationParser(
                parser, ParserOptions.getDefaultOperationParserOptions(), new ObjectMapper());
        OperationSchemaExtractor reader = new OperationSchemaExtractor(List.of(graphql));
        SystemModel model = model(true, OperationProtocol.GRAPHQL);
        model.addProvidedSpecificationSource(SpecificationSource.builder().name("schema.graphql")
                .isMainSource(true).source("type Query { status: String }").build());
        model.addProvidedOperation(Operation.builder().id("status").method("query").name("status").path("status: String").build());

        assertThat(reader.resolveAll(model)).containsOnlyKeys("status");
        verify(parser).parseDocument(any(ParserEnvironment.class));
    }

    @Test
    void legacyExportAcceptsHistoricalGraphqlFieldsAlongsideCurrentOperations() {
        SystemModel model = model(true, OperationProtocol.GRAPHQL);
        model.addProvidedSpecificationSource(SpecificationSource.builder().name("schema.graphql")
                .isMainSource(true).source("""
                        schema { query: Root }
                        type Root { status: String }
                        type Query { first: String second: String }
                        """).build());
        ObjectMapper mapper = new ObjectMapper();
        for (String name : List.of("status", "first", "second")) {
            String field = name + ": String";
            model.addProvidedOperation(Operation.builder().id(name).method("query").name(name).path(field)
                    .specification(mapper.createObjectNode().put("operation", field)).build());
        }

        assertThat(extractor.resolveAll(model)).containsOnlyKeys("status", "first", "second");
    }

    @Test
    void historicalGraphqlPreservesTheDifferenceBetweenAbsentAndExplicitEmptySchemas() {
        SystemModel model = model(false, OperationProtocol.GRAPHQL);
        Operation operation = Operation.builder().id("status").method("query").name("status").responseSchemas(Map.of()).build();
        model.addProvidedOperation(operation);

        OperationSchemaExtractor.Schemas schemas = extractor.resolve(operation);

        assertThat(schemas.requestSchema()).isNull();
        assertThat(schemas.responseSchemas()).isEmpty();
        assertThat(schemas.requestOrEmpty()).isEmpty();
    }

    @Test
    void historicalOperationRetainsStoredResponseWithoutSource() {
        Operation operation = operation(false, null);
        Map<String, JsonNode> response = Map.of("200", new ObjectMapper().createObjectNode());
        operation.setResponseSchemas(response);

        OperationSchemaExtractor.Schemas schemas = extractor.resolve(operation);

        assertThat(schemas.requestSchema()).isEmpty();
        assertThat(schemas.responseSchemas()).isEqualTo(response);
    }

    @Test
    void historicalOperationRetainsAnExplicitEmptyRequestAndDerivesTheMissingResponse() {
        Operation operation = operation(false, SOURCE);
        operation.setRequestSchema(Map.of());

        OperationSchemaExtractor.Schemas schemas = extractor.resolve(operation);

        assertThat(schemas.requestSchema()).isEmpty();
        assertThat(schemas.responseSchemas()).containsKey("204");
    }

    @Test
    void historicalOperationRetainsAnExplicitEmptyResponseAndDerivesTheMissingRequest() {
        Operation operation = operation(false, SOURCE);
        operation.setResponseSchemas(Map.of());

        OperationSchemaExtractor.Schemas schemas = extractor.resolve(operation);

        assertThat(schemas.requestSchema()).containsKey("application/json");
        assertThat(schemas.responseSchemas()).isEmpty();
    }

    @Test
    void newApiReadsItsSourceAndReturnsAnEmptyResponseBody() {
        Operation operation = operation(true, SOURCE);
        operation.setRequestSchema(Map.of());

        OperationSchemaExtractor.Schemas schemas = extractor.resolve(operation);

        assertThat(schemas.requestSchema()).containsKey("application/json");
        assertThat(schemas.responseSchemas()).containsEntry("204", new ObjectMapper().createObjectNode());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void typedOperationSpecificationUsesTheSameSourceAsTheResponseSchema(boolean typed) {
        String source = """
                openapi: 3.0.3
                info: {title: Payments, version: "1.1"}
                paths:
                  /payments:
                    post:
                      operationId: createPayment
                      summary: Revised payment
                      responses:
                        "200":
                          description: Created
                          content:
                            application/json:
                              schema: {type: integer}
                """;
        Operation operation = operation(typed, source);
        JsonNode stored = new ObjectMapper().createObjectNode().put("summary", "Original payment");
        operation.setSpecification(stored);

        OperationSchemaExtractor.Schemas schemas = extractor.resolve(operation);

        assertThat(schemas.responseSchemas().get("200").at("/application~1json/type").asText()).isEqualTo("integer");
        if (typed) {
            assertThat(schemas.specification().path("summary").asText()).isEqualTo("Revised payment");
            assertThat(schemas.specification().at("/responses/200/content/application~1json/schema/type").asText())
                    .isEqualTo("integer");
        } else {
            assertThat(schemas.specification()).isEqualTo(stored);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"/removed", "/payments"})
    void legacyExportReportsTheFirstUnmatchedOperation(String path) {
        Operation good = operation(true, SOURCE);
        good.setMethod("post");
        SystemModel model = good.getSystemModel();
        model.addProvidedOperation(Operation.builder().id("unmatched").name("unmatched").path(path).method("GET").build());

        assertThatThrownBy(() -> extractor.resolveAll(model)).isInstanceOf(SpecificationImportException.class)
                .hasMessageContainingAll("unmatched", "The source has no matching operation");
    }

    @Test
    void legacyExportIndexesEachParsedRouteOnce() {
        int routeCount = 40;
        SystemModel model = model(true, OperationProtocol.HTTP);
        model.addProvidedSpecificationSource(SpecificationSource.builder().name("openapi.yaml").source(SOURCE).build());
        AtomicInteger pathReads = new AtomicInteger();
        List<ParsedOperation> routes = new ArrayList<>();
        for (int index = 0; index < routeCount; index++) {
            String path = "/route-" + index;
            ParsedOperation parsed = mock(ParsedOperation.class);
            when(parsed.getPath()).thenAnswer(invocation -> {
                pathReads.incrementAndGet();
                return path;
            });
            when(parsed.getMethod()).thenReturn("get");
            routes.add(parsed);
            model.addProvidedOperation(Operation.builder().id("route-" + index).path(path).method("GET").build());
        }
        OperationSchemaExtractor indexed = new OperationSchemaExtractor(List.of(
                new FixedOpenApiParser(ParsedSystemModelImpl.builder().operations(routes).build())));

        assertThat(indexed.resolveAll(model)).hasSize(routeCount);
        assertThat(pathReads.get()).isEqualTo(routeCount);
    }

    @Parser("swagger")
    private record FixedOpenApiParser(ParsedSystemModel result) implements SpecificationParser {
        @Override
        public ParsedSystemModel parseSpecification(String groupId,
                Collection<org.qubership.integration.platform.parsers.SpecificationSource> sources, Consumer<String> messageHandler) {
            return result;
        }
    }

    @Test
    void operationsWithTheSameNameReadOnlyTheirOwnVersion() {
        Operation first = operation(true, SOURCE);
        first.setId("payment-v1-post");
        Operation second = operation(true, SOURCE.replace("type: string", "type: integer"));
        second.setId("payment-v2-post");
        second.getSystemModel().setId("payments-v3");

        JsonNode firstSchema = extractor.resolve(first).requestSchema().get("application/json");
        JsonNode secondSchema = extractor.resolve(second).requestSchema().get("application/json");

        assertThat(firstSchema.path("type").asText()).isEqualTo("string");
        assertThat(secondSchema.path("type").asText()).isEqualTo("integer");
    }

    @Test
    void newApiReportsTheSourceFileAndOperationWhenParsingFails() {
        Operation operation = operation(true, "invalid source");

        assertThatThrownBy(() -> extractor.resolve(operation))
                .isInstanceOf(SpecificationImportException.class)
                .hasMessageContaining("openapi.yaml")
                .hasMessageContaining("create-payment");
    }

    @Test
    void newApiReportsAMissingReferencedFileAndTheOperation() {
        String source = SOURCE.replace("{type: string}", "{$ref: './schemas.yaml#/Payment'}");
        Operation operation = operation(true, source);

        assertThatThrownBy(() -> extractor.resolve(operation))
                .isInstanceOf(SpecificationImportException.class)
                .hasMessageContaining("schemas.yaml")
                .hasMessageContaining("openapi.yaml")
                .hasMessageContaining("create-payment");
    }

    @Test
    void apiWithNoSourcesReportsTheOperationWhenResolvingItsSchema() {
        Operation operation = operation(true, null);
        assertThatThrownBy(() -> extractor.resolve(operation)).isInstanceOf(SpecificationImportException.class)
                .hasMessageContaining("create-payment").hasMessageContaining("<missing>");
    }

    @Test
    void missingProtobufSourceReportsItsArchivePathDuringLegacyExport() {
        SystemModel model = model(true, OperationProtocol.GRPC);
        model.addProvidedSpecificationSource(SpecificationSource.builder()
                .name("types.proto").archiveFilePath("shared/types.proto").build());
        model.addProvidedOperation(Operation.builder().id("payment").name("Create").build());

        assertThatThrownBy(() -> extractor.resolveAll(model)).isInstanceOf(SpecificationImportException.class)
                .hasMessageContaining("payment").hasMessageContaining("Missing source file 'shared/types.proto'");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void legacyExportIgnoresUnstoredOperationsButReportsARequiredBrokenOperation(boolean requireNeighbor) {
        Operation good = operation(true, SOURCE + """
                  /other:
                    get:
                      responses:
                        "200":
                          description: Other
                          content:
                            application/json:
                              schema: {$ref: './details.yaml'}
                """);
        SystemModel model = good.getSystemModel();
        if (requireNeighbor) {
            model.addProvidedOperation(Operation.builder().id("other").name("other").path("/other").method("GET").build());
            assertThatThrownBy(() -> extractor.resolveAll(model)).isInstanceOf(SpecificationImportException.class)
                    .hasMessageContainingAll("other", "details.yaml");
        } else {
            assertThat(extractor.resolveAll(model).get(good.getId()).responseSchemas()).containsKey("204");
        }
    }

    @Test
    void storedAsyncApiUsesTheOwningServiceProtocolForTheDirection() {
        SystemModel model = model(true, OperationProtocol.AMQP);
        model.addProvidedSpecificationSource(SpecificationSource.builder().name("orders.yaml").isMainSource(true).source("""
                asyncapi: '2.6.0'
                info: { title: Orders, version: '1.0.0' }
                servers:
                  kafka: { url: 'localhost:9092', protocol: kafka }
                  main: { url: 'localhost:5672', protocol: amqp }
                channels:
                  orders:
                    servers: [main]
                    publish:
                      operationId: input
                      message: { payload: { type: integer } }
                    subscribe:
                      operationId: output
                      message: { payload: { type: string } }
                """).build());
        Operation receive = Operation.builder().id("receive").name("orders").method("subscribe").path("orders").build();
        Operation send = Operation.builder().id("send").name("orders").method("publish").path("orders").build();
        model.addProvidedOperation(receive);
        model.addProvidedOperation(send);

        assertThat(extractor.resolve(receive).responseSchemas().get("payload").path("type").asText()).isEqualTo("integer");
        assertThat(extractor.resolve(send).responseSchemas().get("payload").path("type").asText()).isEqualTo("string");
    }

    @Test
    void storedOpenApiReadsAnExternalSchemaAnchor() {
        String source = SOURCE.replace("3.0.3", "3.1.0").replace("{type: string}", "{$ref: './types.yaml#payment'}");
        Operation operation = operation(true, source);
        operation.getSystemModel().addProvidedSpecificationSource(SpecificationSource.builder()
                .name("types.yaml").source("""
                        $defs:
                          Payment:
                            $anchor: payment
                            type: string
                        """).build());

        assertThat(extractor.resolve(operation).requestSchema().get("application/json").path("type").asText())
                .isEqualTo("string");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectsNonRootGraphqlFieldsWithoutMatchingHistoricalMetadata(boolean hasSavedField) {
        SystemModel model = model(true, OperationProtocol.GRAPHQL);
        model.addProvidedSpecificationSource(SpecificationSource.builder().name("schema.graphql")
                .isMainSource(true).source("""
                        schema { query: Query }
                        type Query { lastChange: Mutation }
                        type Mutation { audit: String }
                        """).build());
        String sdl = hasSavedField ? "audit: Int" : "audit: String";
        Operation operation = Operation.builder().id("audit").method("mutation").name("audit").path(sdl)
                .specification(hasSavedField ? new ObjectMapper().createObjectNode().put("operation", sdl) : null)
                .build();
        model.addProvidedOperation(operation);

        assertThatThrownBy(() -> extractor.resolve(operation))
                .isInstanceOf(SpecificationImportException.class)
                .hasMessageContaining("schema.graphql")
                .hasMessageContaining("operation 'audit'")
                .hasMessageContaining("The source has no matching operation");
    }

    @ParameterizedTest
    @ValueSource(strings = {"rpc", "package"})
    void savedProtobufOperationRequiresTheSameWireIdentity(String changed) {
        String proto = """
                syntax = "proto3";
                package payments;
                option java_package = "com.example";
                message Payment { string account = 1; }
                service Payments { rpc Pay(Payment) returns (Payment); }
                """;
        SystemModel model = model(true, OperationProtocol.GRPC);
        SpecificationSource source = SpecificationSource.builder().name("payments.proto").isMainSource(true).source(proto).build();
        model.addProvidedSpecificationSource(source);
        ObjectNode metadata = new ObjectMapper().createObjectNode();
        metadata.putObject("x-grpc").put("wireOperation", "payments.Payments.Pay");
        Operation operation = Operation.builder().id("payment").name("Payments.Pay").method("Pay").path("com.example.Payments")
                .specification(metadata).build();
        model.addProvidedOperation(operation);
        assertThat(extractor.resolve(operation).requestSchema().get("application/json").toString()).contains("account");

        source.setSource("rpc".equals(changed) ? proto.replace("rpc Pay", "rpc pay")
                : proto.replace("package payments", "package replacement"));

        assertThatThrownBy(() -> extractor.resolve(operation)).isInstanceOf(SpecificationImportException.class)
                .hasMessageContaining("The source has no matching operation");
    }

    static Operation operation(boolean api, String source) {
        SystemModel model = model(api, OperationProtocol.HTTP);
        if (source != null) {
            model.addProvidedSpecificationSource(SpecificationSource.builder()
                    .name("openapi.yaml").isMainSource(true).source(source).build());
        }
        Operation operation = Operation.builder().id("create-payment").name("createPayment").path("/payments").method("POST").build();
        model.addProvidedOperation(operation);
        return operation;
    }

    @Test
    void detailedDesignIncludesSchemasReadFromAnApiSource() {
        SystemModel model = model(true, OperationProtocol.HTTP);
        model.addProvidedSpecificationSource(SpecificationSource.builder().name("orders.yaml").isMainSource(true).source("""
                openapi: 3.0.3
                info: {title: Orders, version: '1.0'}
                paths:
                  /orders:
                    post:
                      operationId: createOrder
                      requestBody:
                        content:
                          application/json:
                            schema: {type: object, properties: {quantity: {type: integer}}}
                      responses:
                        '200':
                          description: Order created
                          content:
                            application/json:
                              schema: {type: object, properties: {orderId: {type: string}}}
                """).build());
        Operation operation = Operation.builder().id("create").name("createOrder").method("POST").path("/orders").build();
        model.addProvidedOperation(operation);
        OperationService operationService = mock(OperationService.class);
        when(operationService.getOperationWithSchemas("create", false))
                .thenAnswer(call -> new OperationService.OperationWithSchemas(operation, extractor.resolve(operation)));
        ObjectMapper mapper = new ObjectMapper();
        ElementTemplateUtils utils = new ElementTemplateUtils(new JsonSchemaParser(mapper), operationService);
        Map<String, Object> design = new HashMap<>();

        utils.addJSONSchemas(Map.of(CamelOptions.OPERATION_ID, "create"), design);

        JsonNode rendered = mapper.valueToTree(design);
        assertThat(rendered.path("requestSchema").path("application/json").toString()).contains("quantity");
        assertThat(rendered.path("responseSchema").path("200").path("application/json").toString()).contains("orderId");
    }

    @Test
    void resolveAllBatchesSelectedOpenApiOperationsWhenUnselectedEndpointFailsBulkParse() {
        SwaggerSpecificationParser spyParser = spy(new SwaggerSpecificationParser(
                new SwaggerSchemaResolver(),
                List.of(new DefaultSchemaProcessor(new ObjectMapper())),
                new OpenApiMapperResolver()));
        OperationSchemaExtractor batchExtractor = new OperationSchemaExtractor(List.of(spyParser));

        SystemModel model = model(true, OperationProtocol.HTTP);
        model.addProvidedSpecificationSource(SpecificationSource.builder().name("openapi.yaml").isMainSource(true).source("""
                openapi: 3.0.3
                info: {title: Orders, version: '1.0'}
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
                              schema: { $ref: 'missing.yaml#/components/schemas/Draft' }
                """).build());
        model.addProvidedSpecificationSource(SpecificationSource.builder().name("common.yaml").isMainSource(false).source("""
                components:
                  schemas:
                    OrderId: { type: integer }
                """).build());
        model.addProvidedOperation(Operation.builder().id("op-1").name("listOrders").method("GET").path("/orders").build());
        model.addProvidedOperation(Operation.builder().id("op-2").name("createPayment").method("POST").path("/payments").build());

        Map<String, OperationSchemaExtractor.Schemas> schemas = batchExtractor.resolveAll(model);

        assertThat(schemas.get("op-1").responseSchemas().get("200").at("/application~1json/type").asText()).isEqualTo("integer");
        assertThat(schemas.get("op-2").responseSchemas().get("200").at("/application~1json/type").asText()).isEqualTo("integer");
        verify(spyParser).parseOperations(anyCollection(), anyCollection(), any());
        verify(spyParser, never()).parseOperation(anyCollection(), any(), any(), any());
    }

    @Test
    void resolveAllResolvesSelectedOperationsAcrossReferencedPathItemsDespiteUnsavedDraft() {
        SystemModel model = model(true, OperationProtocol.HTTP);
        model.addProvidedSpecificationSource(SpecificationSource.builder().name("openapi.yaml").isMainSource(true).source("""
                openapi: 3.1.0
                info: {title: Orders, version: '1.0'}
                paths:
                  /orders:
                    $ref: 'orders-path.yaml'
                  /refunds:
                    $ref: 'refunds-path.yaml'
                """).build());
        model.addProvidedSpecificationSource(SpecificationSource.builder().name("orders-path.yaml").isMainSource(false).source("""
                get:
                  operationId: getOrders
                  responses:
                    '200':
                      description: OK
                      content:
                        application/json:
                          schema: { type: integer }
                post:
                  operationId: draftCreateOrder
                  responses:
                    '200':
                      description: OK
                      content:
                        application/json:
                          schema: { $ref: 'draft-schema.yaml#/components/schemas/Draft' }
                """).build());
        model.addProvidedSpecificationSource(SpecificationSource.builder().name("refunds-path.yaml").isMainSource(false).source("""
                post:
                  operationId: createRefund
                  responses:
                    '200':
                      description: OK
                      content:
                        application/json:
                          schema: { type: string }
                """).build());
        model.addProvidedOperation(Operation.builder().id("get-orders").name("getOrders").path("/orders").method("GET").build());
        model.addProvidedOperation(Operation.builder().id("create-refund").name("createRefund").path("/refunds").method("POST").build());

        Map<String, OperationSchemaExtractor.Schemas> resolved = extractor.resolveAll(model);

        assertThat(resolved).containsKeys("get-orders", "create-refund");
        assertThat(resolved.get("get-orders").responseSchemas().get("200").at("/application~1json/type").asText()).isEqualTo("integer");
        assertThat(resolved.get("create-refund").responseSchemas().get("200").at("/application~1json/type").asText()).isEqualTo("string");
    }

    @Test
    void resolveAllResolvesMultipleWsdlBindingsSharingOperationNameViaNameIndex() {
        SystemModel model = model(true, OperationProtocol.SOAP);
        model.addProvidedSpecificationSource(SpecificationSource.builder().name("service.wsdl").isMainSource(true).source("<definitions/>").build());
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode spec11 = mapper.createObjectNode().put("binding", "OrdersSoap11").put("bindingNamespace", "urn:orders").put("protocol", "SOAP");
        ObjectNode spec12 = mapper.createObjectNode().put("binding", "OrdersSoap12").put("bindingNamespace", "urn:orders").put("protocol", "SOAP12");
        ParsedOperation parsed11 = mock(ParsedOperation.class);
        when(parsed11.getPath()).thenReturn("");
        when(parsed11.getMethod()).thenReturn("POST");
        when(parsed11.getName()).thenReturn("ping");
        when(parsed11.getSpecification()).thenReturn(spec11);
        when(parsed11.getRequestSchema()).thenReturn(Map.of("application/xml", mapper.createObjectNode().put("type", "string")));
        ParsedOperation parsed12 = mock(ParsedOperation.class);
        when(parsed12.getPath()).thenReturn("");
        when(parsed12.getMethod()).thenReturn("POST");
        when(parsed12.getName()).thenReturn("ping");
        when(parsed12.getSpecification()).thenReturn(spec12);
        when(parsed12.getRequestSchema()).thenReturn(Map.of("application/xml", mapper.createObjectNode().put("type", "integer")));
        model.addProvidedOperation(Operation.builder()
                .id("ping-11").name("ping").path("").method("POST")
                .specification(spec11)
                .build());
        model.addProvidedOperation(Operation.builder()
                .id("ping-12").name("ping").path("").method("POST")
                .specification(spec12)
                .build());
        OperationSchemaExtractor indexed = new OperationSchemaExtractor(List.of(
                new FixedWsdlParser(ParsedSystemModelImpl.builder().operations(List.of(parsed11, parsed12)).build())));

        Map<String, OperationSchemaExtractor.Schemas> resolved = indexed.resolveAll(model);

        assertThat(resolved).containsKeys("ping-11", "ping-12");
        assertThat(resolved.get("ping-11").requestSchema().get("application/xml").path("type").asText()).isEqualTo("string");
        assertThat(resolved.get("ping-12").requestSchema().get("application/xml").path("type").asText()).isEqualTo("integer");
    }

    @Test
    void legacyExportIndexesEachParsedWsdlOperationNameOnce() {
        int operationCount = 50;
        SystemModel model = model(true, OperationProtocol.SOAP);
        model.addProvidedSpecificationSource(SpecificationSource.builder().name("service.wsdl").isMainSource(true).source("<definitions/>").build());
        ObjectMapper mapper = new ObjectMapper();
        AtomicInteger nameReads = new AtomicInteger();
        List<ParsedOperation> parsedOps = new ArrayList<>();
        for (int index = 0; index < operationCount; index++) {
            String opName = "op" + index;
            ObjectNode spec = mapper.createObjectNode().put("binding", "OrdersBinding").put("bindingNamespace", "urn:orders");
            ParsedOperation parsed = mock(ParsedOperation.class);
            when(parsed.getPath()).thenReturn("");
            when(parsed.getMethod()).thenReturn("POST");
            when(parsed.getName()).thenAnswer(invocation -> {
                nameReads.incrementAndGet();
                return opName;
            });
            when(parsed.getSpecification()).thenReturn(spec);
            parsedOps.add(parsed);
            model.addProvidedOperation(Operation.builder()
                    .id("id-" + index).name(opName).path("").method("POST").specification(spec).build());
        }
        OperationSchemaExtractor indexed = new OperationSchemaExtractor(List.of(
                new FixedWsdlParser(ParsedSystemModelImpl.builder().operations(parsedOps).build())));

        assertThat(indexed.resolveAll(model)).hasSize(operationCount);
        assertThat(nameReads.get()).isEqualTo(operationCount);
    }

    @Parser("soap")
    private record FixedWsdlParser(ParsedSystemModel result) implements SpecificationParser {
        @Override
        public ParsedSystemModel parseSpecification(String groupId,
                Collection<org.qubership.integration.platform.parsers.SpecificationSource> sources, Consumer<String> messageHandler) {
            return result;
        }
    }

    static SystemModel model(boolean api, OperationProtocol protocol) {
        SpecificationGroup group = SpecificationGroup.builder()
                .id("payments").system(IntegrationSystem.builder().protocol(protocol).build()).build();
        return SystemModel.builder().id("payments-v2").api(api).specificationGroup(group).build();
    }
}
