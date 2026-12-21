package org.qubership.integration.platform.runtime.catalog.service.rolloutimport.converter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.qubership.integration.platform.io.model.exportimport.system.ServiceDocument;
import org.qubership.integration.platform.io.readers.system.ApiOwnershipException;
import org.qubership.integration.platform.runtime.catalog.configuration.ApplicationJsonSchemaProperties;
import org.qubership.integration.platform.runtime.catalog.rest.v3.dto.rolloutimport.RolloutImportConfigurationItem;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ServiceConfigurationsToFilesConverterTest {

    private static final String APP_NAME = "cip";
    private static final String SERVICE_ID = "service-abc";
    private static final String SPEC_GROUP_ID = "specgroup-xyz";
    private static final String SPEC_ID = "spec-001";

    private ObjectMapper objectMapper;
    private ApplicationJsonSchemaProperties schemas;
    private ServiceConfigurationsToFilesConverter converter;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        schemas = new ApplicationJsonSchemaProperties();
        converter = new ServiceConfigurationsToFilesConverter(objectMapper, Collections.emptyList(), schemas);
    }

    @Test
    @DisplayName("All empty inputs return empty map")
    void allEmptyInputsReturnEmptyMap() throws JsonProcessingException {
        Map<Path, byte[]> result = converter.convert(
                emptyConfigMap(),
                emptyConfigMap(),
                emptyConfigMap(),
                emptyConfigMap(),
                emptyResourceMap()
        );

        assertThat(result).isEmpty();
    }

    @Test
    @DisplayName("Single service creates {serviceId}/{serviceId}.service.cip.yaml")
    void singleServiceCreatesCorrectFilePath() throws JsonProcessingException {
        Map<String, RolloutImportConfigurationItem> services = Map.of(SERVICE_ID, item(SERVICE_ID, objectMapper.createObjectNode()));
        Path expected = Path.of(SERVICE_ID).resolve(SERVICE_ID + ".service." + APP_NAME + ".yaml");

        Map<Path, byte[]> result = converter.convert(services, emptyConfigMap(), emptyConfigMap(), emptyConfigMap(), emptyResourceMap());

        assertThat(result).containsKey(expected);
    }

    @Test
    @DisplayName("Single contextService creates {serviceId}/{serviceId}.context-service.cip.yaml")
    void singleContextServiceCreatesCorrectFilePath() throws JsonProcessingException {
        Map<String, RolloutImportConfigurationItem> contextServices = Map.of(SERVICE_ID, item(SERVICE_ID, objectMapper.createObjectNode()));
        Path expected = Path.of(SERVICE_ID).resolve(SERVICE_ID + ".context-service." + APP_NAME + ".yaml");

        Map<Path, byte[]> result = converter.convert(emptyConfigMap(), emptyConfigMap(), emptyConfigMap(), contextServices, emptyResourceMap());

        assertThat(result).containsKey(expected);
    }

    @Test
    @DisplayName("SpecGroup without parentId in content is skipped")
    void specGroupWithoutParentIdIsSkipped() throws JsonProcessingException {
        Map<String, RolloutImportConfigurationItem> services = Map.of(SERVICE_ID, item(SERVICE_ID, objectMapper.createObjectNode()));
        Map<String, RolloutImportConfigurationItem> specGroups = Map.of(SPEC_GROUP_ID, item(SPEC_GROUP_ID, objectMapper.createObjectNode()));

        Map<Path, byte[]> result = converter.convert(services, emptyConfigMap(), specGroups, emptyConfigMap(), emptyResourceMap());

        Path specGroupPath = Path.of(SERVICE_ID).resolve(SPEC_GROUP_ID + ".specification-group." + APP_NAME + ".yaml");
        assertThat(result).doesNotContainKey(specGroupPath);
    }

    @Test
    @DisplayName("SpecGroup with parentId pointing to non-existing service is skipped")
    void specGroupWithNonExistingServiceIsSkipped() throws JsonProcessingException {
        ObjectNode sgContent = objectMapper.createObjectNode();
        sgContent.put("parentId", "non-existing-service");
        Map<String, RolloutImportConfigurationItem> specGroups = Map.of(SPEC_GROUP_ID, item(SPEC_GROUP_ID, sgContent));

        Map<Path, byte[]> result = converter.convert(emptyConfigMap(), emptyConfigMap(), specGroups, emptyConfigMap(), emptyResourceMap());

        Path specGroupPath = Path.of("non-existing-service").resolve(SPEC_GROUP_ID + ".specification-group." + APP_NAME + ".yaml");
        assertThat(result).doesNotContainKey(specGroupPath);
    }

    @Test
    @DisplayName("SpecGroup with valid service parentId creates file under service directory")
    void specGroupWithValidParentCreatesFileUnderServiceDir() throws JsonProcessingException {
        Map<String, RolloutImportConfigurationItem> services = Map.of(SERVICE_ID, item(SERVICE_ID, objectMapper.createObjectNode()));
        ObjectNode sgContent = objectMapper.createObjectNode();
        sgContent.put("parentId", SERVICE_ID);
        Map<String, RolloutImportConfigurationItem> specGroups = Map.of(SPEC_GROUP_ID, item(SPEC_GROUP_ID, sgContent));

        Map<Path, byte[]> result = converter.convert(services, emptyConfigMap(), specGroups, emptyConfigMap(), emptyResourceMap());

        Path expected = Path.of(SERVICE_ID).resolve(SPEC_GROUP_ID + ".specification-group." + APP_NAME + ".yaml");
        assertThat(result).containsKey(expected);
    }

    @Test
    void doesNotSubstituteAnUnrelatedResourceWithTheSameFilename() {
        ObjectNode owner = objectMapper.createObjectNode().put("parentId", SERVICE_ID);
        owner.putArray("apis").add(SPEC_ID);
        RolloutImportConfigurationItem group = item(SPEC_GROUP_ID, owner);
        group.setSchema(schemas.getApiGroup());
        ObjectNode content = objectMapper.createObjectNode();
        content.putArray("specifications").addObject().put("filePath", "shared/openapi.yaml");
        RolloutImportConfigurationItem api = item(SPEC_ID, content);
        api.setSchema(schemas.getApi());
        Map<String, RolloutImportConfigurationItem> services = Map.of(SERVICE_ID, item(SERVICE_ID, objectMapper.createObjectNode()));
        Map<String, byte[]> resources = Map.of("openapi.yaml", "orders".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> converter.convert(services, Map.of(SPEC_ID, api), Map.of(SPEC_GROUP_ID, group),
                Map.of(), resources)).hasMessageContaining("shared/openapi.yaml");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void apiGroupOwnsApiAndKeepsItsResourcePath(boolean customSchemas) throws Exception {
        if (customSchemas) {
            schemas.setApi("https://schemas.example.test/interface");
            schemas.setApiGroup("https://schemas.example.test/interface-group");
            schemas.setInternalService("https://schemas.example.test/local");
        }
        ObjectNode groupContent = objectMapper.createObjectNode().put("parentId", SERVICE_ID);
        groupContent.putArray("apis").add(SPEC_ID);
        RolloutImportConfigurationItem group = item(SPEC_GROUP_ID, groupContent);
        group.setSchema(schemas.getApiGroup());

        ObjectNode apiContent = objectMapper.createObjectNode();
        String resource = "source-payments/openapi.yaml";
        apiContent.putArray("specifications").addObject().put("filePath", resource);
        RolloutImportConfigurationItem api = item(SPEC_ID, apiContent);
        api.setSchema(schemas.getApi());
        RolloutImportConfigurationItem service = item(SERVICE_ID, objectMapper.createObjectNode());
        service.setSchema(schemas.getInternalService());

        Map<Path, byte[]> files = converter.convert(
                Map.of(SERVICE_ID, service),
                Map.of(SPEC_ID, api),
                Map.of(SPEC_GROUP_ID, group),
                Map.of(),
                Map.of(resource, "openapi: 3.1.0".getBytes(StandardCharsets.UTF_8)));

        Path directory = Path.of(SERVICE_ID);
        assertThat(files).containsKeys(
                directory.resolve(SPEC_GROUP_ID + ".api-group.cip.yaml"),
                directory.resolve(SPEC_ID + ".api.cip.yaml"),
                directory.resolve("resources/" + resource));
        assertThat(files).containsEntry(directory.resolve("resources/" + resource),
                "openapi: 3.1.0".getBytes(StandardCharsets.UTF_8));
        assertThat(objectMapper.readTree(files.get(directory.resolve(SERVICE_ID + ".service.cip.yaml")))
                .path("$schema").asText()).isEqualTo(ServiceDocument.schema("internal-service"));
        assertThat(service.getSchema()).isEqualTo(schemas.getInternalService());
    }

    @Test
    void rejectsAnApiWithoutAGroup() {
        RolloutImportConfigurationItem api = item(SPEC_ID, objectMapper.createObjectNode());
        api.setSchema(schemas.getApi());

        Map<String, RolloutImportConfigurationItem> apis = Map.of(SPEC_ID, api);
        Map<String, RolloutImportConfigurationItem> empty = Map.of();
        Map<String, byte[]> emptyResources = Map.of();

        assertThatThrownBy(() -> converter.convert(empty, apis, empty, empty, emptyResources))
                .isInstanceOf(ApiOwnershipException.class)
                .hasMessageContainingAll(SPEC_ID, "has no group");
    }

    @Test
    void reportsBothGroupsThatListTheSameApi() {
        RolloutImportConfigurationItem api = item(SPEC_ID, objectMapper.createObjectNode());
        api.setSchema(schemas.getApi());
        String paymentsId = "payments-group";
        String refundsId = "refunds-group";
        Map<String, RolloutImportConfigurationItem> groups = Map.of(paymentsId, owningGroup(paymentsId),
                refundsId, owningGroup(refundsId));

        Map<String, RolloutImportConfigurationItem> apis = Map.of(SPEC_ID, api);
        Map<String, RolloutImportConfigurationItem> empty = Map.of();
        Map<String, byte[]> emptyResources = Map.of();

        assertThatThrownBy(() -> converter.convert(empty, apis, groups, empty, emptyResources))
                .isInstanceOf(ApiOwnershipException.class)
                .hasMessageContainingAll(SPEC_ID, paymentsId, refundsId);
    }

    private RolloutImportConfigurationItem owningGroup(String id) {
        ObjectNode content = objectMapper.createObjectNode().put("parentId", SERVICE_ID);
        content.putArray("apis").add(SPEC_ID);
        RolloutImportConfigurationItem group = item(id, content);
        group.setSchema(schemas.getApiGroup());
        return group;
    }

    @Test
    @DisplayName("Specification without parentId is skipped")
    void specificationWithoutParentIdIsSkipped() throws JsonProcessingException {
        Map<String, RolloutImportConfigurationItem> services = Map.of(SERVICE_ID, item(SERVICE_ID, objectMapper.createObjectNode()));
        Map<String, RolloutImportConfigurationItem> specs = Map.of(SPEC_ID, item(SPEC_ID, objectMapper.createObjectNode()));

        Map<Path, byte[]> result = converter.convert(services, specs, emptyConfigMap(), emptyConfigMap(), emptyResourceMap());

        Path specPath = Path.of(SERVICE_ID).resolve(SPEC_ID + ".specification." + APP_NAME + ".yaml");
        assertThat(result).doesNotContainKey(specPath);
    }

    @Test
    @DisplayName("Specification with valid specGroup/service chain creates spec file in service directory")
    void specificationWithValidChainCreatesSpecFile() throws JsonProcessingException {
        Map<String, RolloutImportConfigurationItem> services = Map.of(SERVICE_ID, item(SERVICE_ID, objectMapper.createObjectNode()));

        ObjectNode sgContent = objectMapper.createObjectNode();
        sgContent.put("parentId", SERVICE_ID);
        Map<String, RolloutImportConfigurationItem> specGroups = Map.of(SPEC_GROUP_ID, item(SPEC_GROUP_ID, sgContent));

        ObjectNode specContent = objectMapper.createObjectNode();
        specContent.put("parentId", SPEC_GROUP_ID);
        Map<String, RolloutImportConfigurationItem> specs = Map.of(SPEC_ID, item(SPEC_ID, specContent));

        Map<Path, byte[]> result = converter.convert(services, specs, specGroups, emptyConfigMap(), emptyResourceMap());

        Path expected = Path.of(SERVICE_ID).resolve(SPEC_ID + ".specification." + APP_NAME + ".yaml");
        assertThat(result).containsKey(expected);
    }

    @Test
    @DisplayName("Specification referencing an existing resource adds resource bytes to result")
    void specificationWithExistingResourceIncludesResourceBytes() throws JsonProcessingException {
        Map<String, RolloutImportConfigurationItem> services = Map.of(SERVICE_ID, item(SERVICE_ID, objectMapper.createObjectNode()));

        ObjectNode sgContent = objectMapper.createObjectNode();
        sgContent.put("parentId", SERVICE_ID);
        Map<String, RolloutImportConfigurationItem> specGroups = Map.of(SPEC_GROUP_ID, item(SPEC_GROUP_ID, sgContent));

        ObjectNode specContent = objectMapper.createObjectNode();
        specContent.put("parentId", SPEC_GROUP_ID);
        specContent.put("fileName", "openapi.json");
        Map<String, RolloutImportConfigurationItem> specs = Map.of(SPEC_ID, item(SPEC_ID, specContent));

        String resourceContent = "{\"openapi\": \"3.0\"}";
        Map<String, byte[]> resources = Map.of("openapi.json", resourceContent.getBytes(StandardCharsets.UTF_8));

        Map<Path, byte[]> result = converter.convert(services, specs, specGroups, emptyConfigMap(), resources);

        Path expectedResource = Path.of(SERVICE_ID).resolve("openapi.json");
        assertThat(result).containsKey(expectedResource);
        assertThat(result.get(expectedResource)).isEqualTo(resourceContent.getBytes());
    }

    private Map<String, RolloutImportConfigurationItem> emptyConfigMap() {
        return Collections.emptyMap();
    }

    private Map<String, byte[]> emptyResourceMap() {
        return Collections.emptyMap();
    }

    private RolloutImportConfigurationItem item(String id, ObjectNode content) {
        RolloutImportConfigurationItem item = new RolloutImportConfigurationItem();
        item.setId(id);
        item.setContent(content);
        return item;
    }
}
