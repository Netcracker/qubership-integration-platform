package org.qubership.integration.platform.runtime.catalog.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.runtime.catalog.model.system.OperationProtocol;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.IntegrationSystem;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.Operation;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationGroup;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SystemModel;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.repository.operations.OperationRepository;
import org.qubership.integration.platform.runtime.catalog.service.extractor.OperationSchemaExtractor;
import org.qubership.integration.platform.runtime.catalog.service.helpers.ElementHelperService;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OperationServiceTest {

    private static final String OPERATION_ID = "operation-id";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Mock
    private OperationRepository operationRepository;

    @Mock
    private ElementHelperService elementHelperService;

    private OperationService operationService;
    private JsonNode schema;
    private final Operation operation = new Operation();

    @BeforeEach
    void setUp() {
        operationService = new OperationService(operationRepository, objectMapper, elementHelperService, new OperationSchemaExtractor(List.of()));
        schema = objectMapper.createObjectNode().put("type", "object");
        operation.setRequestSchema(Map.of("application/xml", schema));
        operation.setResponseSchemas(Map.of(
                "201", objectMapper.createObjectNode().set("application/json", schema)));
        when(operationRepository.findById(OPERATION_ID)).thenReturn(Optional.of(operation));
    }

    @Test
    @DisplayName("Returns the schema declared for the response code and content type")
    void returnsDeclaredSchema() {
        assertSame(schema, operationService.getResponseSchema(OPERATION_ID, "application/json", "201"));
    }

    @Test
    @DisplayName("Returns null for an undeclared response code, as the request form does for a miss")
    void returnsNullForUndeclaredResponseCode() {
        assertNull(operationService.getResponseSchema(OPERATION_ID, "application/json", "200"));
    }

    @Test
    @DisplayName("Returns null for an undeclared content type of a declared response code")
    void returnsNullForUndeclaredContentType() {
        assertNull(operationService.getResponseSchema(OPERATION_ID, "application/xml", "201"));
    }

    @Test
    void lightDetailsKeepMediaTypesAndResponseCodesWithoutTheSchemaBodies() {
        OperationService.OperationWithSchemas light = operationService.getOperationWithSchemas(OPERATION_ID, true);
        assertSame(operation, light.operation());
        assertEquals(Map.of("application/xml", objectMapper.createObjectNode()), light.schemas().requestSchema());
        assertEquals(Map.of("201", objectMapper.createObjectNode().set("application/json", objectMapper.createObjectNode())),
                light.schemas().responseSchemas());
        assertEquals(Map.of("application/xml", schema), operationService.getOperationWithSchemas(OPERATION_ID, false).schemas().requestSchema());
    }

    @Test
    void requestSchemaUsesTheRequestedMediaType() {
        assertSame(schema, operationService.getRequestSchema(OPERATION_ID, "application/xml"));
        assertNull(operationService.getRequestSchema(OPERATION_ID, "application/json"));
    }

    @Test
    void specificationEndpointReturnsTheSavedOperationDocument() {
        operation.setSpecification(objectMapper.createObjectNode().put("summary", "Create payment"));
        assertEquals(operation.getSpecification().toString(), operationService.getSpecification(OPERATION_ID));
    }

    @Test
    void derivesSpecificationForApiOperationWithMetadataStub() {
        IntegrationSystem system = IntegrationSystem.builder().protocol(OperationProtocol.HTTP).build();
        SpecificationGroup group = SpecificationGroup.builder().system(system).build();
        SystemModel model = SystemModel.builder().api(true).specificationGroup(group).build();
        operation.setSystemModel(model);
        operation.setSpecification(objectMapper.createObjectNode().put("summary", "Create payment").put("deprecated", false));

        JsonNode derived = objectMapper.createObjectNode().put("summary", "Create payment").set("responses", objectMapper.createObjectNode());
        OperationSchemaExtractor extractor = mock(OperationSchemaExtractor.class);
        when(extractor.needsDerivedSpecification(model, operation.getSpecification())).thenCallRealMethod();
        when(extractor.resolve(operation)).thenReturn(new OperationSchemaExtractor.Schemas(derived, Map.of(), Map.of()));

        OperationService service = new OperationService(operationRepository, objectMapper, elementHelperService, extractor);
        assertEquals(derived.toString(), service.getSpecification(OPERATION_ID));
    }
}
