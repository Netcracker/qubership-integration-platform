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

package org.qubership.integration.platform.runtime.catalog.service.exportimport.serializer;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import lombok.extern.slf4j.Slf4j;
import org.qubership.integration.platform.io.model.exportimport.system.IntegrationSystemDto;
import org.qubership.integration.platform.io.model.exportimport.system.ServiceDocument;
import org.qubership.integration.platform.io.model.exportimport.system.SpecificationGroupDto;
import org.qubership.integration.platform.io.model.exportimport.system.SystemModelDto;
import org.qubership.integration.platform.io.readers.migrations.FileMigrationService;
import org.qubership.integration.platform.parsers.impl.ProtobufSpecificationParser;
import org.qubership.integration.platform.parsers.impl.ProtobufSpecificationParser.ServicePackages;
import org.qubership.integration.platform.parsers.model.ParsedOperation;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.SpecificationImportException;
import org.qubership.integration.platform.runtime.catalog.model.system.OperationProtocol;
import org.qubership.integration.platform.runtime.catalog.model.system.exportimport.*;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.*;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.mapper.services.IntegrationSystemDtoMapper;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.mapper.services.SpecificationGroupDtoMapper;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.mapper.services.SystemEntitySeam;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.mapper.services.SystemModelDtoMapper;
import org.qubership.integration.platform.runtime.catalog.service.extractor.OperationSchemaExtractor;
import org.qubership.integration.platform.runtime.catalog.service.parsers.OperationIds;
import org.qubership.integration.platform.runtime.catalog.util.ExportImportUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.CONTENT;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.ID;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.PARENT_ID;
import static org.qubership.integration.platform.io.model.exportimport.system.ServiceDocument.*;

@Component
@Slf4j
public class ServiceSerializer {

    private static final String OPERATIONS = "operations";
    private static final String SPECIFICATION_SOURCES = "specificationSources";
    private static final String SPECIFICATION = "specification";
    private static final String REQUEST_SCHEMA = "requestSchema";
    private static final String RESPONSE_SCHEMAS = "responseSchemas";

    private final YAMLMapper yamlMapper;
    private final IntegrationSystemDtoMapper integrationSystemDtoMapper;
    private final SpecificationGroupDtoMapper specificationGroupDtoMapper;
    private final SystemModelDtoMapper systemModelDtoMapper;
    private final FileMigrationService fileMigrationService;
    private final OperationSchemaExtractor schemaExtractor;

    @Autowired
    public ServiceSerializer(
            YAMLMapper yamlExportImportMapper,
            IntegrationSystemDtoMapper integrationSystemDtoMapper,
            SpecificationGroupDtoMapper specificationGroupDtoMapper,
            SystemModelDtoMapper systemModelDtoMapper,
            FileMigrationService fileMigrationService,
            OperationSchemaExtractor schemaExtractor
    ) {
        this.yamlMapper = yamlExportImportMapper;
        this.integrationSystemDtoMapper = integrationSystemDtoMapper;
        this.specificationGroupDtoMapper = specificationGroupDtoMapper;
        this.systemModelDtoMapper = systemModelDtoMapper;
        this.fileMigrationService = fileMigrationService;
        this.schemaExtractor = schemaExtractor;
    }

    public ExportedSystemObject serialize(IntegrationSystem system) {
        IntegrationSystemDto integrationSystemDto = integrationSystemDtoMapper.toExternalEntity(system);
        ObjectNode systemNode = yamlMapper.valueToTree(integrationSystemDto);
        if (!fileMigrationService.isLegacyExport() && system.getIntegrationSystemType() != null) {
            String kind = serviceKind(SystemEntitySeam.toModelType(system.getIntegrationSystemType()));
            systemNode.put(SCHEMA, schema(kind));
            ((ObjectNode) systemNode.path(CONTENT)).remove("integrationSystemType");
        }
        systemNode = fileMigrationService.revertMigrationIfNeeded(systemNode);

        Map<String, String> exportedSources = new HashMap<>();
        List<ExportedSpecificationGroup> exportedSpecificationGroups = system.getSpecificationGroups()
                .stream()
                .map(group -> serialize(group, exportedSources))
                .toList();

        return new ExportedIntegrationSystem(system.getId(), systemNode, exportedSpecificationGroups);
    }

    public ExportedSpecificationGroup serialize(SpecificationGroup specificationGroup) {
        return serialize(specificationGroup, new HashMap<>());
    }

    private ExportedSpecificationGroup serialize(SpecificationGroup specificationGroup, Map<String, String> exportedSources) {
        SpecificationGroupDto dto = specificationGroupDtoMapper.toExternalEntity(specificationGroup);
        ObjectNode node = yamlMapper.valueToTree(dto);

        List<ExportedSpecification> exportedSpecifications = specificationGroup.getSystemModels()
                .stream()
                .map(model -> serialize(model, exportedSources))
                .toList();
        if (!fileMigrationService.isLegacyExport()) {
            node.put(SCHEMA, schema(API_GROUP));
            ArrayNode apiIds = ((ObjectNode) node.path(CONTENT)).putArray(APIS);
            exportedSpecifications.stream().filter(specification -> hasSchema(specification.getObjectNode(), API))
                    .map(ExportedSpecification::getId).forEach(apiIds::add);
        }
        return new ExportedSpecificationGroup(
                specificationGroup.getId(), fileMigrationService.revertMigrationIfNeeded(node), exportedSpecifications);
    }

    public ExportedSpecification serialize(SystemModel specification) {
        return serialize(specification, new HashMap<>());
    }

    private ExportedSpecification serialize(SystemModel specification, Map<String, String> exportedSources) {
        SystemModelDto dto = systemModelDtoMapper.toExternalEntity(specification);
        ObjectNode node = yamlMapper.valueToTree(dto);
        OperationProtocol protocol = specification.getSpecificationGroup().getSystem().getProtocol();
        String specificationType = specificationType(SystemEntitySeam.toModelProtocol(protocol));
        if (fileMigrationService.isLegacyExport()) {
            restoreLegacySchemas(node, specification);
            node = fileMigrationService.revertMigrationIfNeeded(node);
        } else if (specificationType != null && (specification.isApi() || hasSources(specification))) {
            if (specification.getSpecificationSources().isEmpty()) {
                throw new IllegalArgumentException("API " + specification.getId() + " has no source files");
            }
            toApiDocument(node, specificationType, specification.getSpecificationSources());
        }

        List<ExportedSpecificationSource> exportedSpecificationSources = new ArrayList<>();
        for (SpecificationSource source : specification.getSpecificationSources()) {
            String path = ExportImportUtils.getFullSpecificationFileName(source).replace('\\', '/');
            String content = source.getSource();
            String previous = content == null ? null : exportedSources.putIfAbsent(path, content);
            if (previous == null) {
                exportedSpecificationSources.add(new ExportedSpecificationSource(source.getId(), content, path));
            } else if (!previous.equals(content)) {
                throw new IllegalArgumentException("Different API sources use the same archive path '" + path + "'");
            }
        }

        return new ExportedSpecification(specification.getId(), node, exportedSpecificationSources);
    }

    private static boolean hasSources(SystemModel model) {
        return !model.getSpecificationSources().isEmpty()
                && model.getSpecificationSources().stream().allMatch(source -> source.getSource() != null);
    }

    private void toApiDocument(ObjectNode document, String type, List<SpecificationSource> sources) {
        ObjectNode content = (ObjectNode) document.path(CONTENT);
        JsonNode operations = content.path(OPERATIONS);
        Map<String, JsonNode> wsdlOperations = Map.of();
        if ("wsdl".equals(type)) {
            wsdlOperations = readMissingWsdlMetadata(document.path(ID).asText(), operations, sources);
            for (JsonNode operation : operations) {
                if (needsWsdlBindingFromSchemas(operation) && !wsdlOperations.containsKey(operation.path(ID).asText())) {
                    return;
                }
            }
        }

        document.put(SCHEMA, schema(API));
        content.remove(PARENT_ID);
        content.put(SPECIFICATION_TYPE, type);
        String version = specificationVersion(type, sources);
        if (version != null) {
            content.put(SPECIFICATION_VERSION, version);
        }

        content.remove(SPECIFICATION_SOURCES);
        ArrayNode resources = content.putArray(SPECIFICATIONS);
        for (SpecificationSource source : sources) {
            ObjectNode resource = resources.addObject();
            resource.put(ID, source.getId());
            resource.put("name", source.getName());
            resource.put("filePath", ExportImportUtils.getFullSpecificationFileName(source).replace('\\', '/'));
            resource.put("isRoot", source.isMainSource());
            if (source.getSourceHash() != null) {
                resource.put("sourceHash", source.getSourceHash());
            }
        }

        ServicePackages protobufPackages = ServicePackages.EMPTY;
        if ("protobuf".equals(type) && !operations.isEmpty()) {
            var parserSources = sources.stream()
                    .map(source -> new org.qubership.integration.platform.parsers.SpecificationSource(source.getName(), source.getSource()))
                    .toList();
            protobufPackages = ProtobufSpecificationParser.readServicePackages(parserSources);
        }
        for (JsonNode operation : operations) {
            ObjectNode operationObject = (ObjectNode) operation;
            ServiceDocument.writeApiOperation(operationObject, type, protobufPackages);
            if ("wsdl".equals(type) && !operation.hasNonNull("binding")) {
                JsonNode parsed = wsdlOperations.get(operation.path(ID).asText());
                if (parsed != null) {
                    operationObject.put("protocol", parsed.path("protocol").asText("SOAP"));
                    if (parsed.hasNonNull("bindingNamespace")) {
                        operationObject.set("bindingNamespace", parsed.get("bindingNamespace"));
                    }
                }
                operationObject.put("binding", parsed == null ? "" : parsed.path("binding").asText());
            }
        }
    }

    private Map<String, JsonNode> readMissingWsdlMetadata(String modelId, JsonNode operations, List<SpecificationSource> sources) {
        if (sources.stream().anyMatch(source -> source.getSource() == null)) {
            return Map.of();
        }
        List<JsonNode> missing = new ArrayList<>();
        operations.forEach(operation -> {
            if (!operation.path(SPECIFICATION).hasNonNull("binding")) {
                missing.add(operation);
            }
        });
        if (missing.isEmpty()) {
            return Map.of();
        }

        Map<String, JsonNode> byId = new HashMap<>();
        Map<String, List<ParsedOperation>> byName = new HashMap<>();
        Set<String> usedIds = new HashSet<>();
        try {
            for (ParsedOperation candidate : schemaExtractor.readHistoricalWsdlOperations(sources)) {
                String id = OperationIds.allocate(modelId, candidate.getName(), usedIds, ignored -> { });
                byId.put(id, candidate.getSpecification());
                byName.computeIfAbsent(candidate.getName(), ignored -> new ArrayList<>()).add(candidate);
            }
        } catch (SpecificationImportException e) {
            log.warn("Cannot read WSDL binding data for {}", sources.getFirst().getName(), e);
            return Map.of();
        }
        Map<String, JsonNode> bindings = new HashMap<>();
        for (JsonNode operation : missing) {
            String id = operation.path(ID).asText();
            List<ParsedOperation> named = byName.getOrDefault(operation.path("name").asText(), List.of());
            JsonNode metadata;
            if (needsWsdlBindingFromSchemas(operation)) {
                metadata = matchWsdlBinding(operation, named);
            } else {
                JsonNode uniqueMatch = named.size() == 1 ? named.getFirst().getSpecification() : null;
                metadata = byId.getOrDefault(id, uniqueMatch);
            }
            if (metadata != null) {
                bindings.put(id, metadata);
            }
        }
        return bindings;
    }

    private static boolean needsWsdlBindingFromSchemas(JsonNode operation) {
        JsonNode specification = operation.path(SPECIFICATION);
        return !specification.hasNonNull("binding") && specification.hasNonNull("operationId");
    }

    private JsonNode matchWsdlBinding(JsonNode operation, List<ParsedOperation> candidates) {
        // Older VS Code exports used one operation ID per name, regardless of binding.
        List<JsonNode> matches = candidates.stream()
                .filter(candidate -> matchesSavedSchema(operation, REQUEST_SCHEMA, candidate.getRequestSchema())
                        && matchesSavedSchema(operation, RESPONSE_SCHEMAS, candidate.getResponseSchemas()))
                .map(ParsedOperation::getSpecification)
                .distinct()
                .toList();
        return matches.size() == 1 ? matches.getFirst() : null;
    }

    private boolean matchesSavedSchema(JsonNode operation, String field, Map<String, JsonNode> candidate) {
        return !operation.hasNonNull(field) || operation.get(field).equals(yamlMapper.valueToTree(candidate));
    }

    private String specificationVersion(String type, List<SpecificationSource> sources) {
        if (!"openapi".equals(type) && !"asyncapi".equals(type)) {
            return null;
        }
        SpecificationSource root = sources.stream().filter(SpecificationSource::isMainSource)
                .findFirst().orElse(sources.getFirst());
        if (root.getSource() == null) {
            return null;
        }
        try {
            JsonNode source = yamlMapper.readTree(root.getSource());
            if (source == null) {
                return null;
            }
            return source.path(type).asText(source.path("swagger").asText(null));
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    private void restoreLegacySchemas(ObjectNode document, SystemModel model) {
        JsonNode operations = document.path(CONTENT).path(OPERATIONS);
        if (operations.isEmpty() || model.getSpecificationSources().isEmpty()) {
            return;
        }
        Map<String, OperationSchemaExtractor.Schemas> schemas;
        try {
            schemas = schemaExtractor.resolveAll(model);
        } catch (SpecificationImportException e) {
            log.warn("Cannot derive operation schemas for legacy export of API {}", model.getId(), e);
            return;
        }
        for (JsonNode operation : operations) {
            OperationSchemaExtractor.Schemas extracted = schemas.get(operation.path(ID).asText());
            if (extracted != null && operation instanceof ObjectNode operationObject) {
                setDerivedSchema(operationObject, REQUEST_SCHEMA, extracted.requestSchema());
                setDerivedSchema(operationObject, RESPONSE_SCHEMAS, extracted.responseSchemas());
                if (!operation.hasNonNull(SPECIFICATION) && extracted.specification() != null) {
                    operationObject.set(SPECIFICATION, extracted.specification());
                }
            }
        }
    }

    private void setDerivedSchema(ObjectNode operation, String field, Map<String, JsonNode> schema) {
        if (!operation.hasNonNull(field)) {
            operation.set(field, yamlMapper.valueToTree(schema));
        }
    }
}
