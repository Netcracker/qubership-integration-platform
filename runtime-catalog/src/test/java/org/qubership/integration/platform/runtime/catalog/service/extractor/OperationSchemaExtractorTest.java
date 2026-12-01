package org.qubership.integration.platform.runtime.catalog.service.extractor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.qubership.integration.platform.library.constants.CamelOptions;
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

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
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

    @Test
    void operationsWithTheSameNameReadOnlyTheirOwnVersion() {
        Operation first = operation(true, SOURCE);
        first.setId("payment-v1-post");
        Operation second = operation(true, SOURCE.replace("type: string", "type: integer"));
        second.setId("payment-v2-post");
        second.getSystemModel().setId("payments-v3");

        var firstSchema = extractor.resolve(first).requestSchema().get("application/json");
        var secondSchema = extractor.resolve(second).requestSchema().get("application/json");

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
    void legacyExportCanReadAnOperationWithABrokenNeighbor() {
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
        model.addProvidedOperation(Operation.builder().id("other").name("other").path("/other").method("GET").build());

        Map<String, OperationSchemaExtractor.Schemas> schemas = extractor.resolveAll(model);
        assertThat(schemas).containsOnlyKeys(good.getId());
        assertThat(schemas.get(good.getId()).responseSchemas()).containsKey("204");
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
        var mapper = new ObjectMapper();
        var utils = new ElementTemplateUtils(new JsonSchemaParser(mapper), operationService);
        Map<String, Object> design = new HashMap<>();

        utils.addJSONSchemas(Map.of(CamelOptions.OPERATION_ID, "create"), design);

        JsonNode rendered = mapper.valueToTree(design);
        assertThat(rendered.path("requestSchema").path("application/json").toString()).contains("quantity");
        assertThat(rendered.path("responseSchema").path("200").path("application/json").toString()).contains("orderId");
    }

    static SystemModel model(boolean api, OperationProtocol protocol) {
        SpecificationGroup group = SpecificationGroup.builder()
                .id("payments").system(IntegrationSystem.builder().protocol(protocol).build()).build();
        return SystemModel.builder().id("payments-v2").api(api).specificationGroup(group).build();
    }
}
