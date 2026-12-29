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

package org.qubership.integration.platform.io.readers.chain;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.chain.impl.ElementImpl;
import org.qubership.integration.platform.chain.model.Connection;
import org.qubership.integration.platform.chain.model.Element;
import org.qubership.integration.platform.chain.model.EnvironmentSourceType;
import org.qubership.integration.platform.chain.model.Folder;
import org.qubership.integration.platform.chain.model.ImportChain;
import org.qubership.integration.platform.chain.model.Label;
import org.qubership.integration.platform.chain.model.ServiceEnvironment;
import org.qubership.integration.platform.io.model.exportimport.MetaInfoExternalEntity;
import org.qubership.integration.platform.io.model.exportimport.chain.ChainCommitRequestAction;
import org.qubership.integration.platform.io.model.exportimport.chain.ChainElementExternalEntity;
import org.qubership.integration.platform.io.model.exportimport.chain.ChainExternalContentEntity;
import org.qubership.integration.platform.io.model.exportimport.chain.ChainExternalEntity;
import org.qubership.integration.platform.io.model.exportimport.chain.DependencyExternalEntity;
import org.qubership.integration.platform.io.model.exportimport.chain.DeploymentExternalEntity;
import org.qubership.integration.platform.io.model.exportimport.chain.MaskedFieldExternalEntity;
import org.qubership.integration.platform.library.components.ElementDescriptorHelper;
import org.qubership.integration.platform.library.components.LibraryElementsService;
import org.qubership.integration.platform.library.configuration.ElementDescriptorProperties;
import org.qubership.integration.platform.library.model.ElementDescriptor;
import org.qubership.integration.platform.library.model.ElementType;
import org.springframework.util.PropertyPlaceholderHelper;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChainModelMapperTest {

    private ChainModelMapper mapper;

    @BeforeEach
    void setUp() {
        LibraryElementsService libraryService = new LibraryElementsService(
                new YAMLMapper(),
                new PropertyPlaceholderHelper("${", "}"),
                new ElementDescriptorProperties(new Properties()));
        libraryService.registerElement(descriptor("http-trigger", ElementType.TRIGGER, false));
        libraryService.registerElement(descriptor("async-api-trigger", ElementType.TRIGGER, false));
        libraryService.registerElement(descriptor("http-sender", ElementType.MODULE, false));
        libraryService.registerElement(descriptor("service-call", ElementType.MODULE, false));
        libraryService.registerElement(descriptor("swimlane", ElementType.SWIMLANE, false));

        ChainElementPropertiesSubstitutor substitutor = new ChainElementPropertiesSubstitutor(new ObjectMapper());
        mapper = new ChainModelMapper(new ElementDescriptorHelper(libraryService), substitutor);
    }

    @DisplayName("Import copies every scalar chain field from the external content")
    @Test
    void mapsScalarChainFields() {
        ChainExternalEntity external = chain(ChainExternalContentEntity.builder()
                .description("A description")
                .businessDescription("A business description")
                .assumptions("Some assumptions")
                .outOfScope("Out of scope notes")
                .build());

        ImportChain result = mapper.map(external, null);

        assertEquals("chain-1", result.getId());
        assertEquals("Payments", result.getName());
        assertEquals("A description", result.getDescription());
        assertEquals("A business description", result.getBusinessDescription());
        assertEquals("Some assumptions", result.getAssumptions());
        assertEquals("Out of scope notes", result.getOutOfScope());
    }

    @DisplayName("Import fills the ImportChain-only fields and clears overriddenByChainId when not overridden")
    @Test
    void mapsImportOnlyFieldsWithoutOverride() {
        ChainExternalEntity external = chain(ChainExternalContentEntity.builder()
                .lastImportHash("hash-42")
                .overridesChainId("overrides-1")
                .overriddenByChainId("overridden-by-1")
                .overridden(false)
                .deployments(List.of(
                        DeploymentExternalEntity.builder().domain("default").build(),
                        DeploymentExternalEntity.builder().domain("secure").build()))
                .deployAction(ChainCommitRequestAction.DEPLOY)
                .build());

        ImportChain result = mapper.map(external, null);

        assertEquals("hash-42", result.getLastImportHash());
        assertEquals("overrides-1", result.getOverridesChainId());
        assertFalse(result.isOverridden());
        assertNull(result.getOverriddenByChainId(), "overriddenByChainId must be cleared when not overridden");
        assertEquals(List.of("default", "secure"), result.getDeployments());
        assertEquals(ChainCommitRequestAction.DEPLOY, result.getDeployAction());
    }

    @DisplayName("Import keeps overriddenByChainId when the content is marked as overridden")
    @Test
    void keepsOverriddenByChainIdWhenOverridden() {
        ChainExternalEntity external = chain(ChainExternalContentEntity.builder()
                .overridesChainId("overrides-1")
                .overriddenByChainId("overridden-by-1")
                .overridden(true)
                .build());

        ImportChain result = mapper.map(external, null);

        assertTrue(result.isOverridden());
        assertEquals("overridden-by-1", result.getOverriddenByChainId());
    }

    @DisplayName("Import turns each label into a non-technical label")
    @Test
    void mapsLabelsAsNonTechnical() {
        ChainExternalEntity external = chain(ChainExternalContentEntity.builder()
                .labels(List.of("prod", "billing"))
                .build());

        ImportChain result = mapper.map(external, null);

        Set<String> names = result.getLabels().stream().map(Label::getName).collect(Collectors.toSet());
        assertEquals(Set.of("prod", "billing"), names);
        assertTrue(result.getLabels().stream().noneMatch(Label::isTechnical));
    }

    @DisplayName("Import turns each masked-field name into a masked field")
    @Test
    void mapsMaskedFieldsByName() {
        ChainExternalEntity external = chain(ChainExternalContentEntity.builder()
                .maskedFields(Set.of(
                        new MaskedFieldExternalEntity(null, "password"),
                        new MaskedFieldExternalEntity(null, "token")))
                .build());

        ImportChain result = mapper.map(external, null);

        Set<String> names = result.getMaskedFields().stream()
                .map(org.qubership.integration.platform.chain.model.MaskedField::getName)
                .collect(Collectors.toSet());
        assertEquals(Set.of("password", "token"), names);
    }

    @DisplayName("Import builds a folder hierarchy from metaInfo.group, leaf first")
    @Test
    void mapsGroupToFolderHierarchy() {
        ChainExternalEntity external = ChainExternalEntity.builder()
                .id("chain-1")
                .name("Payments")
                .metaInfo(MetaInfoExternalEntity.builder().group("A/B/C").build())
                .content(ChainExternalContentEntity.builder().build())
                .build();

        ImportChain result = mapper.map(external, null);

        Folder leaf = result.getParentFolder().orElseThrow();
        assertEquals("C", leaf.getName());
        assertEquals("B", leaf.getParentFolder().orElseThrow().getName());
        assertEquals("A", leaf.getParentFolder().orElseThrow().getParentFolder().orElseThrow().getName());
        assertTrue(leaf.getParentFolder().orElseThrow().getParentFolder().orElseThrow().getParentFolder().isEmpty());
    }

    @DisplayName("Import leaves the chain at the root when the group is empty")
    @Test
    void mapsEmptyGroupToRoot() {
        ChainExternalEntity external = ChainExternalEntity.builder()
                .id("chain-1")
                .name("Payments")
                .metaInfo(MetaInfoExternalEntity.builder().group("").build())
                .content(ChainExternalContentEntity.builder().build())
                .build();

        ImportChain result = mapper.map(external, null);

        assertTrue(result.getParentFolder().isEmpty());
    }

    @DisplayName("Import flattens the element tree, keeping container nesting, parent links, and chain binding")
    @Test
    void mapsElementHierarchy() {
        ChainElementExternalEntity child = ChainElementExternalEntity.builder()
                .id("child-1")
                .type("http-sender")
                .name("Sender")
                .properties(Map.of("path", "/out"))
                .build();
        ChainElementExternalEntity container = ChainElementExternalEntity.builder()
                .id("container-1")
                .type("container")
                .children(List.of(child))
                .build();

        ImportChain result = mapper.map(chain(container), null);

        Map<String, Element> byId = result.getElements().stream()
                .collect(Collectors.toMap(Element::getId, element -> element));
        assertEquals(Set.of("container-1", "child-1"), byId.keySet());
        assertSame(result, byId.get("container-1").getChain());
        assertSame(result, byId.get("child-1").getChain());

        Element resultContainer = byId.get("container-1");
        assertTrue(resultContainer.isContainer());
        assertEquals(List.of("child-1"),
                resultContainer.getChildren().stream().map(Element::getId).toList());
        assertSame(resultContainer, byId.get("child-1").getParent().orElseThrow());
        assertEquals("http-sender", byId.get("child-1").getType());
        assertEquals("/out", byId.get("child-1").getProperties().get("path"));
    }

    @DisplayName("Import wires a service-call element's serviceEnvironment and originalId")
    @Test
    void mapsServiceEnvironmentAndOriginalId() {
        org.qubership.integration.platform.io.model.exportimport.system.ServiceEnvironment env =
                new org.qubership.integration.platform.io.model.exportimport.system.ServiceEnvironment();
        env.setId("env-1");
        env.setName("Prod");
        env.setSystemId("system-9");
        env.setAddress("https://api.example.com");
        env.setSourceType(EnvironmentSourceType.MAAS_BY_CLASSIFIER);
        env.setProperties(Map.of("timeout", 30));
        env.setNotActivated(true);
        env.setCreatedWhen(1_700_000_000_000L);
        env.setModifiedWhen(1_700_000_500_000L);

        ChainElementExternalEntity serviceCall = ChainElementExternalEntity.builder()
                .id("sc-1")
                .type("service-call")
                .originalId("origin-7")
                .serviceEnvironment(env)
                .build();

        ImportChain result = mapper.map(chain(serviceCall), null);

        Element element = result.getElements().iterator().next();
        assertEquals("origin-7", element.getOriginalId().orElseThrow());
        ServiceEnvironment mapped = element.getEnvironment().orElseThrow();
        assertEquals("env-1", mapped.getId());
        assertEquals("system-9", mapped.getSystemId());
        assertEquals("https://api.example.com", mapped.getAddress());
        assertEquals(EnvironmentSourceType.MAAS_BY_CLASSIFIER, mapped.getSourceType());
        assertEquals(30, mapped.getProperties().get("timeout"));
        assertFalse(mapped.isActivated(), "notActivated=true must map to activated=false");
        assertEquals(1_700_000_000_000L, mapped.getCreatedWhen(), "createdWhen must survive the import round-trip");
        assertEquals(1_700_000_500_000L, mapped.getModifiedWhen(), "modifiedWhen must survive the import round-trip");
    }

    @DisplayName("Import wires default and reuse swimlanes and per-element swimlane membership")
    @Test
    void mapsSwimlanes() {
        ChainElementExternalEntity defaultSwimlane = ChainElementExternalEntity.builder()
                .id("sl-default").type("swimlane").build();
        ChainElementExternalEntity reuseSwimlane = ChainElementExternalEntity.builder()
                .id("sl-reuse").type("swimlane").build();
        ChainElementExternalEntity member = ChainElementExternalEntity.builder()
                .id("member-1").type("http-sender").swimlaneId("sl-default").build();

        ChainExternalEntity external = chain(ChainExternalContentEntity.builder()
                .defaultSwimlaneId("sl-default")
                .reuseSwimlaneId("sl-reuse")
                .elements(List.of(defaultSwimlane, reuseSwimlane, member))
                .build());

        ImportChain result = mapper.map(external, null);

        Element defaultLane = result.getDefaultSwimlane().orElseThrow();
        Element reuseLane = result.getReuseSwimlane().orElseThrow();
        assertEquals("sl-default", defaultLane.getId());
        assertEquals("sl-reuse", reuseLane.getId());
        assertTrue(assertInstanceOf(ElementImpl.class, defaultLane).isSwimlane());
        assertTrue(assertInstanceOf(ElementImpl.class, reuseLane).isSwimlane());

        Element member1 = result.getElements().stream()
                .filter(element -> "member-1".equals(element.getId())).findFirst().orElseThrow();
        assertSame(defaultLane, member1.getSwimlane().orElseThrow());
    }

    @DisplayName("Import rejects a default swimlane id that is not a swimlane element")
    @Test
    void rejectsUnknownDefaultSwimlane() {
        ChainElementExternalEntity element = ChainElementExternalEntity.builder()
                .id("e-1").type("http-sender").build();
        ChainExternalEntity external = chain(ChainExternalContentEntity.builder()
                .defaultSwimlaneId("missing")
                .elements(List.of(element))
                .build());

        assertThrows(IllegalArgumentException.class, () -> mapper.map(external, null));
    }

    @DisplayName("Import wires dependencies into element input and output connections, resolving container children")
    @Test
    void mapsDependenciesToConnections() {
        ChainElementExternalEntity trigger = ChainElementExternalEntity.builder()
                .id("trigger-1").type("http-trigger").build();
        ChainElementExternalEntity child = ChainElementExternalEntity.builder()
                .id("child-1").type("http-sender").build();
        ChainElementExternalEntity container = ChainElementExternalEntity.builder()
                .id("container-1").type("container").children(List.of(child)).build();

        ChainExternalEntity external = chain(ChainExternalContentEntity.builder()
                .elements(List.of(trigger, container))
                .dependencies(List.of(new DependencyExternalEntity("trigger-1", "child-1")))
                .build());

        ImportChain result = mapper.map(external, null);

        Map<String, Element> byId = result.getElements().stream()
                .collect(Collectors.toMap(Element::getId, element -> element));
        Element from = byId.get("trigger-1");
        Element to = byId.get("child-1");
        assertEquals(1, from.getOutputConnections().size());
        assertEquals(1, to.getInputConnections().size());
        Connection connection = from.getOutputConnections().iterator().next();
        assertSame(connection, to.getInputConnections().iterator().next());
        assertSame(from, connection.getFrom());
        assertSame(to, connection.getTo());
        assertTrue(from.getInputConnections().isEmpty());
        assertTrue(to.getOutputConnections().isEmpty());
        assertEquals(1, result.getConnections().size());
    }

    @DisplayName("Import restores an element property exported to a separate JSON file")
    @Test
    void mapsFileBackedProperty() {
        ChainElementExternalEntity element = ChainElementExternalEntity.builder()
                .id("e-file")
                .type("http-sender")
                .propertiesFilename("config.json")
                .build();
        PropertyFileSource fileSource = fileName ->
                "config.json".equals(fileName) ? "{\"host\":\"db\",\"port\":5432}" : null;

        ImportChain result = mapper.map(chain(element), fileSource);

        Map<String, Object> properties = result.getElements().iterator().next().getProperties();
        assertEquals("db", properties.get("host"));
        assertEquals(5432, properties.get("port"));
        assertFalse(properties.containsKey("propertiesFilename"),
                "the file-name marker must not leak into the restored properties");
    }

    @DisplayName("Import serializes inline object and boolean validation schemas to JSON strings even without a file source")
    @Test
    void normalizesInlineStructuredValidationSchemasWithoutFileSource() {
        Map<String, Object> nullableField = new LinkedHashMap<>();
        nullableField.put("const", null);
        Map<String, Object> httpSchema = new LinkedHashMap<>();
        httpSchema.put("type", "object");
        httpSchema.put("properties", Map.of("nullableField", nullableField));

        ChainElementExternalEntity httpObjectTrigger = ChainElementExternalEntity.builder()
                .id("ht-obj")
                .type("http-trigger")
                .properties(Map.of("validationSchema", httpSchema))
                .build();
        ChainElementExternalEntity httpBooleanTrigger = ChainElementExternalEntity.builder()
                .id("ht-bool")
                .type("http-trigger")
                .properties(Map.of("validationSchema", Boolean.TRUE))
                .build();

        Map<String, Object> asyncExistingStringEntry = Map.of(
                "code", "AlreadyString",
                "label", "AlreadyString",
                "schema", "{\"type\":\"string\"}");
        Map<String, Object> asyncObjectEntry = Map.of(
                "code", "OrderCreated",
                "label", "OrderCreated",
                "schema", Map.of("type", "object"));
        Map<String, Object> asyncEmptyObjectEntry = Map.of(
                "code", "EmptySchema",
                "label", "EmptySchema",
                "schema", Map.of());
        Map<String, Object> asyncBooleanEntry = Map.of(
                "code", "AllowAll",
                "label", "AllowAll",
                "schema", Boolean.TRUE);
        ChainElementExternalEntity asyncTrigger = ChainElementExternalEntity.builder()
                .id("at-1")
                .type("async-api-trigger")
                .properties(Map.of(
                        "after",
                        List.of(asyncExistingStringEntry, asyncObjectEntry, asyncEmptyObjectEntry, asyncBooleanEntry)))
                .build();

        Map<String, Object> serviceObjectEntry = Map.of(
                "id", "200-application/json",
                "code", "200",
                "label", "200-application/json",
                "contentType", "application/json",
                "type", "responseValidation",
                "schema", Map.of("type", "object"));
        Map<String, Object> serviceBooleanEntry = Map.of(
                "id", "201-application/json",
                "code", "201",
                "label", "201-application/json",
                "contentType", "application/json",
                "type", "responseValidation",
                "schema", Boolean.FALSE);
        ChainElementExternalEntity serviceCall = ChainElementExternalEntity.builder()
                .id("sc-1")
                .type("service-call")
                .properties(Map.of("afterValidation", List.of(serviceObjectEntry, serviceBooleanEntry)))
                .build();

        ImportChain result = mapper.map(
                chain(ChainExternalContentEntity.builder()
                        .elements(List.of(httpObjectTrigger, httpBooleanTrigger, asyncTrigger, serviceCall))
                        .build()),
                null);

        Map<String, Element> byId = result.getElements().stream()
                .collect(Collectors.toMap(Element::getId, element -> element));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> mappedAsyncAfter =
                (List<Map<String, Object>>) byId.get("at-1").getProperties().get("after");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> mappedServiceValidations =
                (List<Map<String, Object>>) byId.get("sc-1").getProperties().get("afterValidation");

        Map<String, Object> expectedOriginalHttpSchema = new LinkedHashMap<>();
        expectedOriginalHttpSchema.put("type", "object");
        expectedOriginalHttpSchema.put("properties", Map.of("nullableField", nullableField));

        assertAll(
                () -> assertEquals(
                        "{\"type\":\"object\",\"properties\":{\"nullableField\":{\"const\":null}}}",
                        byId.get("ht-obj").getProperties().get("validationSchema"),
                        "http-trigger object schema"),
                () -> assertEquals(
                        expectedOriginalHttpSchema,
                        httpObjectTrigger.getProperties().get("validationSchema"),
                        "normalization must not mutate input external entity"),
                () -> assertEquals(
                        "true",
                        byId.get("ht-bool").getProperties().get("validationSchema"),
                        "http-trigger boolean schema"),
                () -> assertEquals("{\"type\":\"string\"}", mappedAsyncAfter.get(0).get("schema"), "async existing string"),
                () -> assertEquals("{\"type\":\"object\"}", mappedAsyncAfter.get(1).get("schema"), "async object"),
                () -> assertEquals("{}", mappedAsyncAfter.get(2).get("schema"), "async empty object"),
                () -> assertEquals("true", mappedAsyncAfter.get(3).get("schema"), "async boolean"),
                () -> assertEquals("{\"type\":\"object\"}", mappedServiceValidations.get(0).get("schema"), "service-call object"),
                () -> assertEquals("false", mappedServiceValidations.get(1).get("schema"), "service-call boolean"));
    }

    @DisplayName("Import leaves strings, nulls, non-schema types, and unrelated element paths unchanged")
    @Test
    void leavesStringsNullsNonSchemaValuesAndUnrelatedPathsUntouched() {
        Map<String, Object> nullEntry = new HashMap<>();
        nullEntry.put("code", "NullSchema");
        nullEntry.put("label", "NullSchema");
        nullEntry.put("schema", null);

        Map<String, Object> asyncEntriesString = Map.of("code", "Keep", "label", "Keep", "schema", "  {not-json ");
        Map<String, Object> asyncEntriesEmpty = Map.of("code", "Empty", "label", "Empty", "schema", "");
        Map<String, Object> asyncEntriesArray = Map.of("code", "Array", "label", "Array", "schema", List.of("a"));
        Map<String, Object> asyncEntriesNumber = Map.of("code", "Num", "label", "Num", "schema", 42);
        ChainElementExternalEntity asyncTrigger = ChainElementExternalEntity.builder()
                .id("at-1")
                .type("async-api-trigger")
                .properties(Map.of(
                        "after", List.of(nullEntry, asyncEntriesString, asyncEntriesEmpty, asyncEntriesArray, asyncEntriesNumber),
                        "validationSchema", Map.of("untouched", true)))
                .build();

        Map<String, Object> serviceHandler = Map.of("code", "200", "type", "script", "schema", Map.of("kept", true));
        ChainElementExternalEntity serviceCall = ChainElementExternalEntity.builder()
                .id("sc-1")
                .type("service-call")
                .properties(Map.of("after", List.of(serviceHandler)))
                .build();

        Map<String, Object> httpAfter = Map.of("code", "200", "schema", Map.of("kept", true));
        ChainElementExternalEntity httpTrigger = ChainElementExternalEntity.builder()
                .id("ht-1")
                .type("http-trigger")
                .properties(Map.of("after", List.of(httpAfter), "validationSchema", List.of("not-a-schema")))
                .build();

        ChainElementExternalEntity sender = ChainElementExternalEntity.builder()
                .id("hs-1")
                .type("http-sender")
                .properties(Map.of("validationSchema", Map.of("kept", true)))
                .build();

        ImportChain result = mapper.map(
                chain(ChainExternalContentEntity.builder()
                        .elements(List.of(asyncTrigger, serviceCall, httpTrigger, sender))
                        .build()),
                null);

        Map<String, Element> byId = result.getElements().stream()
                .collect(Collectors.toMap(Element::getId, element -> element));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> mappedAsyncAfter =
                (List<Map<String, Object>>) byId.get("at-1").getProperties().get("after");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> mappedServiceAfter =
                (List<Map<String, Object>>) byId.get("sc-1").getProperties().get("after");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> mappedHttpAfter =
                (List<Map<String, Object>>) byId.get("ht-1").getProperties().get("after");

        assertAll(
                () -> assertNull(mappedAsyncAfter.get(0).get("schema"), "async null schema"),
                () -> assertEquals("  {not-json ", mappedAsyncAfter.get(1).get("schema"), "async raw string"),
                () -> assertEquals("", mappedAsyncAfter.get(2).get("schema"), "async empty string"),
                () -> assertEquals(List.of("a"), mappedAsyncAfter.get(3).get("schema"), "async array value"),
                () -> assertEquals(42, mappedAsyncAfter.get(4).get("schema"), "async numeric value"),
                () -> assertEquals(Map.of("untouched", true), byId.get("at-1").getProperties().get("validationSchema"),
                        "unrelated validationSchema on async-api-trigger"),
                () -> assertEquals(Map.of("kept", true), mappedServiceAfter.get(0).get("schema"),
                        "service-call after handler schema"),
                () -> assertEquals(Map.of("kept", true), mappedHttpAfter.get(0).get("schema"),
                        "http-trigger after entry schema"),
                () -> assertEquals(List.of("not-a-schema"), byId.get("ht-1").getProperties().get("validationSchema"),
                        "http-trigger array validationSchema"),
                () -> assertEquals(Map.of("kept", true), byId.get("hs-1").getProperties().get("validationSchema"),
                        "unrelated element type validationSchema"));
    }

    @DisplayName("Import gives validation schema file references precedence over inline object schemas")
    @Test
    void validationSchemaFileTakesPrecedenceOverInlineObject() {
        Map<String, Object> httpProperties = new HashMap<>();
        httpProperties.put("validationSchema", Map.of("type", "object"));
        httpProperties.put("validationSchemaFilename", "http.schema.json");
        ChainElementExternalEntity httpTrigger = ChainElementExternalEntity.builder()
                .id("ht-file")
                .type("http-trigger")
                .properties(httpProperties)
                .build();

        Map<String, Object> asyncEntry = new HashMap<>();
        asyncEntry.put("code", "OrderCreated");
        asyncEntry.put("label", "OrderCreated");
        asyncEntry.put("schema", Map.of("type", "object"));
        asyncEntry.put("validationSchemaFilename", "order.schema.json");
        Map<String, Object> asyncProperties = new HashMap<>();
        asyncProperties.put("after", new ArrayList<>(List.of(asyncEntry)));
        ChainElementExternalEntity asyncTrigger = ChainElementExternalEntity.builder()
                .id("at-file")
                .type("async-api-trigger")
                .properties(asyncProperties)
                .build();

        Map<String, Object> serviceEntry = new HashMap<>();
        serviceEntry.put("id", "200-application/json");
        serviceEntry.put("code", "200");
        serviceEntry.put("label", "200-application/json");
        serviceEntry.put("contentType", "application/json");
        serviceEntry.put("type", "responseValidation");
        serviceEntry.put("schema", Map.of("type", "object"));
        serviceEntry.put("validationSchemaFilename", "service.schema.json");
        Map<String, Object> serviceProperties = new HashMap<>();
        serviceProperties.put("afterValidation", new ArrayList<>(List.of(serviceEntry)));
        ChainElementExternalEntity serviceCall = ChainElementExternalEntity.builder()
                .id("sc-file")
                .type("service-call")
                .properties(serviceProperties)
                .build();

        Map<String, String> schemaFiles = Map.of(
                "http.schema.json", "{\"type\":\"number\"}",
                "order.schema.json", "{\"type\":\"string\"}",
                "service.schema.json", "{\"type\":\"boolean\"}");

        ImportChain result = mapper.map(
                chain(ChainExternalContentEntity.builder()
                        .elements(List.of(httpTrigger, asyncTrigger, serviceCall))
                        .build()),
                schemaFiles::get);

        Map<String, Element> byId = result.getElements().stream()
                .collect(Collectors.toMap(Element::getId, element -> element));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> mappedAsyncAfter =
                (List<Map<String, Object>>) byId.get("at-file").getProperties().get("after");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> mappedServiceValidations =
                (List<Map<String, Object>>) byId.get("sc-file").getProperties().get("afterValidation");

        assertAll(
                () -> assertEquals("{\"type\":\"number\"}", byId.get("ht-file").getProperties().get("validationSchema"),
                        "http-trigger file schema"),
                () -> assertFalse(byId.get("ht-file").getProperties().containsKey("validationSchemaFilename"),
                        "http-trigger file marker stripped"),
                () -> assertEquals("{\"type\":\"string\"}", mappedAsyncAfter.get(0).get("schema"),
                        "async-api-trigger file schema"),
                () -> assertFalse(mappedAsyncAfter.get(0).containsKey("validationSchemaFilename"),
                        "async-api-trigger file marker stripped"),
                () -> assertEquals("{\"type\":\"boolean\"}", mappedServiceValidations.get(0).get("schema"),
                        "service-call file schema"),
                () -> assertFalse(mappedServiceValidations.get(0).containsKey("validationSchemaFilename"),
                        "service-call file marker stripped"));
    }

    private static ElementDescriptor descriptor(String name, ElementType type, boolean container) {
        ElementDescriptor descriptor = new ElementDescriptor();
        descriptor.setName(name);
        descriptor.setType(type);
        descriptor.setContainer(container);
        return descriptor;
    }

    private static ChainExternalEntity chain(ChainExternalContentEntity content) {
        return ChainExternalEntity.builder()
                .id("chain-1")
                .name("Payments")
                .content(content)
                .build();
    }

    private static ChainExternalEntity chain(ChainElementExternalEntity singleElement) {
        return chain(ChainExternalContentEntity.builder().elements(List.of(singleElement)).build());
    }
}
