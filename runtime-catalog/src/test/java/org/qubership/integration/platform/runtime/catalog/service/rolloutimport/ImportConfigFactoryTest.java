package org.qubership.integration.platform.runtime.catalog.service.rolloutimport;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.qubership.integration.platform.io.readers.system.ApiOwnershipException;
import org.qubership.integration.platform.runtime.catalog.configuration.ApplicationJsonSchemaProperties;
import org.qubership.integration.platform.runtime.catalog.model.ImportConfig;
import org.qubership.integration.platform.runtime.catalog.rest.v3.dto.rolloutimport.RolloutImportConfigurationItem;
import org.qubership.integration.platform.runtime.catalog.rest.v3.dto.rolloutimport.RolloutImportPackageContent;
import org.qubership.integration.platform.runtime.catalog.rest.v3.dto.rolloutimport.RolloutImportResourceItem;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ImportConfigFactoryTest {

    private static final String CHAIN_SCHEMA = "http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/chain";
    private static final String SERVICE_SCHEMA = "http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/service";
    private static final String CONTEXT_SERVICE_SCHEMA = "http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/context-service";
    private static final String SPECIFICATION_GROUP_SCHEMA = "http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/specification-group";
    private static final String SPECIFICATION_SCHEMA = "http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/specification";

    private static final String CHAIN_CONFIG_ID = "chain-1";
    private static final String SERVICE_CONFIG_ID = "svc-1";
    private static final String CONTEXT_SERVICE_CONFIG_ID = "ctx-1";
    private static final String RESOURCE_FILE_NAME = "res.txt";

    private ImportConfigFactory factory;

    @BeforeEach
    void setUp() {
        factory = new ImportConfigFactory(new ApplicationJsonSchemaProperties());
    }

    @Test
    @DisplayName("fromPackageContent with null returns empty ImportConfig")
    void fromPackageContentNullReturnsEmpty() {
        ImportConfig result = factory.fromPackageContent(null);

        assertThat(result.isEmpty()).isTrue();
    }

    @Test
    @DisplayName("fromPackageContent with null configurations list returns empty maps")
    void fromPackageContentNullConfigurationsReturnsEmptyMaps() {
        RolloutImportPackageContent packageContent = new RolloutImportPackageContent();
        packageContent.setConfigurations(null);

        ImportConfig result = factory.fromPackageContent(packageContent);

        assertThat(result.getChains()).isEmpty();
        assertThat(result.getServices()).isEmpty();
        assertThat(result.getSpecificationGroups()).isEmpty();
        assertThat(result.getSpecifications()).isEmpty();
        assertThat(result.getContextServices()).isEmpty();
    }

    @Test
    @DisplayName("Configuration with chain schema is routed to chains map")
    void chainSchemaRoutedToChains() {
        RolloutImportConfigurationItem item = configItem(CHAIN_CONFIG_ID, CHAIN_SCHEMA);

        ImportConfig result = factory.fromConfigurationsAndResources(List.of(item), null);

        assertThat(result.getChains()).containsKey(CHAIN_CONFIG_ID);
        assertThat(result.getServices()).doesNotContainKey(CHAIN_CONFIG_ID);
        assertThat(result.getContextServices()).doesNotContainKey(CHAIN_CONFIG_ID);
    }

    @Test
    @DisplayName("Configuration with service schema is routed to services map")
    void serviceSchemaRoutedToServices() {
        RolloutImportConfigurationItem item = configItem(SERVICE_CONFIG_ID, SERVICE_SCHEMA);

        ImportConfig result = factory.fromConfigurationsAndResources(List.of(item), null);

        assertThat(result.getServices()).containsKey(SERVICE_CONFIG_ID);
        assertThat(result.getChains()).doesNotContainKey(SERVICE_CONFIG_ID);
    }

    @Test
    @DisplayName("Configuration with specificationGroup schema is routed to specificationGroups map")
    void specGroupSchemaRoutedToSpecGroups() {
        RolloutImportConfigurationItem item = configItem("sg-1", SPECIFICATION_GROUP_SCHEMA);

        ImportConfig result = factory.fromConfigurationsAndResources(List.of(item), null);

        assertThat(result.getSpecificationGroups()).containsKey("sg-1");
    }

    @Test
    @DisplayName("Configuration with specification schema is routed to specifications map")
    void specificationSchemaRoutedToSpecifications() {
        RolloutImportConfigurationItem item = configItem("spec-1", SPECIFICATION_SCHEMA);

        ImportConfig result = factory.fromConfigurationsAndResources(List.of(item), null);

        assertThat(result.getSpecifications()).containsKey("spec-1");
    }

    @Test
    @DisplayName("Configuration with contextService schema is routed to contextServices map")
    void contextServiceSchemaRoutedToContextServices() {
        RolloutImportConfigurationItem item = configItem(CONTEXT_SERVICE_CONFIG_ID, CONTEXT_SERVICE_SCHEMA);

        ImportConfig result = factory.fromConfigurationsAndResources(List.of(item), null);

        assertThat(result.getContextServices()).containsKey(CONTEXT_SERVICE_CONFIG_ID);
        assertThat(result.getServices()).doesNotContainKey(CONTEXT_SERVICE_CONFIG_ID);
    }

    static Stream<Arguments> legacySchemas() {
        return Stream.of(
                Arguments.of("http://qubership.org/schemas/product/qip/chain", mapOf(ImportConfig::getChains)),
                Arguments.of("http://qubership.org/schemas/product/qip/service", mapOf(ImportConfig::getServices)),
                Arguments.of("http://qubership.org/schemas/product/qip/specification-group",
                        mapOf(ImportConfig::getSpecificationGroups)),
                Arguments.of("http://qubership.org/schemas/product/qip/specification",
                        mapOf(ImportConfig::getSpecifications)),
                Arguments.of("http://qubership.org/schemas/product/qip/context-service",
                        mapOf(ImportConfig::getContextServices))
        );
    }

    @ParameterizedTest
    @MethodSource("legacySchemas")
    @DisplayName("Configuration with a legacy qip schema is routed like the current one")
    void legacySchemaRoutedLikeCurrent(
            String schema,
            Function<ImportConfig, Map<String, RolloutImportConfigurationItem>> target
    ) {
        RolloutImportConfigurationItem item = configItem("legacy-1", schema);

        ImportConfig result = factory.fromConfigurationsAndResources(List.of(item), null);

        assertThat(target.apply(result)).containsOnlyKeys("legacy-1");
    }

    @Test
    @DisplayName("Configuration with the legacy schema file URI is not added to any map")
    void legacySchemaFileUriNotAddedToAnyMap() {
        RolloutImportConfigurationItem item = configItem(
                "legacy-file-1", "http://qubership.org/schemas/product/qip/chain.schema.yaml");

        ImportConfig result = factory.fromConfigurationsAndResources(List.of(item), null);

        assertThat(result.getChains()).isEmpty();
        assertThat(result.getServices()).isEmpty();
        assertThat(result.getSpecificationGroups()).isEmpty();
        assertThat(result.getSpecifications()).isEmpty();
        assertThat(result.getContextServices()).isEmpty();
    }

    @Test
    @DisplayName("Configuration with unknown schema is not added to any map")
    void unknownSchemaNotAddedToAnyMap() {
        RolloutImportConfigurationItem item = configItem("unknown-1", "http://unknown.schema/type");

        ImportConfig result = factory.fromConfigurationsAndResources(List.of(item), null);

        assertThat(result.getChains()).isEmpty();
        assertThat(result.getServices()).isEmpty();
        assertThat(result.getSpecificationGroups()).isEmpty();
        assertThat(result.getSpecifications()).isEmpty();
        assertThat(result.getContextServices()).isEmpty();
    }

    @Test
    void routesConfiguredApiSchemasAndRejectsUnconfiguredUrisWithTheSameSuffix() {
        ApplicationJsonSchemaProperties schemas = new ApplicationJsonSchemaProperties();
        schemas.setApi("https://schemas.example.test/interface");
        schemas.setApiGroup("https://schemas.example.test/interface-group");
        schemas.setExternalService("https://schemas.example.test/inbound");
        schemas.setInternalService("https://schemas.example.test/local");
        schemas.setImplementedService("https://schemas.example.test/implemented");

        ImportConfig result = new ImportConfigFactory(schemas).fromConfigurationsAndResources(List.of(
                configItem("api", schemas.getApi()),
                configItem("group", schemas.getApiGroup()),
                configItem("external", schemas.getExternalService()),
                configItem("internal", schemas.getInternalService()),
                configItem("implemented", schemas.getImplementedService()),
                configItem("built-in", "http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/api"),
                configItem("unconfigured-api", "https://unconfigured.example.test/api"),
                configItem("unconfigured-group", "https://unconfigured.example.test/api-group"),
                configItem("unconfigured-service", "https://unconfigured.example.test/external-service")), null);

        assertThat(result.getSpecifications()).containsOnlyKeys("api", "built-in");
        assertThat(result.getSpecificationGroups()).containsOnlyKeys("group");
        assertThat(result.getServices()).containsOnlyKeys("external", "internal", "implemented");
    }

    @Test
    void recognizesTypedServiceUrisWithFragmentAndSchemaYamlSuffix() {
        ImportConfig result = factory.fromConfigurationsAndResources(List.of(
                configItem("ext-frag", "http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/external-service#"),
                configItem("int-qip", "http://qubership.org/schemas/product/qip/internal-service.schema.yaml"),
                configItem("impl-qip", "http://qubership.org/schemas/product/qip/implemented-service.schema.yaml#")), null);

        assertThat(result.getServices()).containsOnlyKeys("ext-frag", "int-qip", "impl-qip");
    }

    @Test
    void rejectsDuplicateGroupAndVersionIdsAcrossLegacyAndTypedDocumentsInEitherOrder() {
        String apiGroupSchema = "http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/api-group";
        String apiSchema = "http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/api";

        RolloutImportConfigurationItem legacyVersion = configItem("v1", SPECIFICATION_SCHEMA);
        RolloutImportConfigurationItem typedVersion = configItem("v1", apiSchema);
        assertThatThrownBy(() -> factory.fromConfigurationsAndResources(List.of(legacyVersion, typedVersion), null))
                .isInstanceOf(ApiOwnershipException.class)
                .hasMessageContaining("v1");
        assertThatThrownBy(() -> factory.fromConfigurationsAndResources(List.of(typedVersion, legacyVersion), null))
                .isInstanceOf(ApiOwnershipException.class)
                .hasMessageContaining("v1");

        RolloutImportConfigurationItem legacyGroup = configItem("g1", SPECIFICATION_GROUP_SCHEMA);
        RolloutImportConfigurationItem typedGroup = configItem("g1", apiGroupSchema);
        assertThatThrownBy(() -> factory.fromConfigurationsAndResources(List.of(legacyGroup, typedGroup), null))
                .isInstanceOf(ApiOwnershipException.class)
                .hasMessageContaining("g1");
        assertThatThrownBy(() -> factory.fromConfigurationsAndResources(List.of(typedGroup, legacyGroup), null))
                .isInstanceOf(ApiOwnershipException.class)
                .hasMessageContaining("g1");

        // Mixed group with distinct version IDs stays accepted.
        ImportConfig mixed = factory.fromConfigurationsAndResources(List.of(
                configItem("g1", apiGroupSchema),
                configItem("v1", SPECIFICATION_SCHEMA),
                configItem("v2", apiSchema)), null);
        assertThat(mixed.getSpecificationGroups()).containsOnlyKeys("g1");
        assertThat(mixed.getSpecifications()).containsOnlyKeys("v1", "v2");
    }

    @Test
    void rejectsConflictingResourceBytesInEitherOrder() {
        RolloutImportResourceItem first = resourceItem("openapi.yaml", "orders", false);
        RolloutImportResourceItem second = resourceItem("openapi.yaml", "payments", false);
        List<RolloutImportResourceItem> resources = List.of(first, second);

        assertThatThrownBy(() -> factory.fromConfigurationsAndResources(null, resources)).hasMessageContaining("openapi.yaml");
        assertThatThrownBy(() -> factory.fromConfigurationsAndResources(null, resources.reversed())).hasMessageContaining("openapi.yaml");
        assertThat(factory.fromConfigurationsAndResources(null, List.of(first, first)).getResources()).hasSize(1);
    }

    @Test
    @DisplayName("Resource with encoded=false is stored with content as-is")
    void resourceNotEncodedStoredAsIs() {
        RolloutImportResourceItem resource = resourceItem(RESOURCE_FILE_NAME, "plain content", false);

        ImportConfig result = factory.fromConfigurationsAndResources(null, List.of(resource));

        assertThat(result.getResources()).containsEntry(RESOURCE_FILE_NAME, "plain content".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("Resource with encoded=true is Base64-decoded before storing")
    void resourceEncodedIsDecoded() {
        String original = "decoded content";
        String encoded = Base64.getEncoder().encodeToString(original.getBytes(StandardCharsets.UTF_8));
        RolloutImportResourceItem resource = resourceItem(RESOURCE_FILE_NAME, encoded, true);

        ImportConfig result = factory.fromConfigurationsAndResources(null, List.of(resource));

        assertThat(result.getResources()).containsEntry(RESOURCE_FILE_NAME, original.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("empty() returns ImportConfig where isEmpty() is true")
    void emptyReturnsEmptyConfig() {
        ImportConfig result = factory.empty();

        assertThat(result.isEmpty()).isTrue();
        assertThat(result.getChains()).isEmpty();
        assertThat(result.getServices()).isEmpty();
        assertThat(result.getResources()).isEmpty();
    }

    // Gives a method reference a target type inside Arguments.of(...).
    private static Function<ImportConfig, Map<String, RolloutImportConfigurationItem>> mapOf(
            Function<ImportConfig, Map<String, RolloutImportConfigurationItem>> getter
    ) {
        return getter;
    }

    private RolloutImportConfigurationItem configItem(String id, String schema) {
        RolloutImportConfigurationItem item = new RolloutImportConfigurationItem();
        item.setId(id);
        item.setSchema(schema);
        return item;
    }

    private RolloutImportResourceItem resourceItem(String name, String content, boolean encoded) {
        RolloutImportResourceItem item = new RolloutImportResourceItem();
        item.setName(name);
        item.setResourceContent(content);
        item.setEncoded(encoded);
        return item;
    }
}
