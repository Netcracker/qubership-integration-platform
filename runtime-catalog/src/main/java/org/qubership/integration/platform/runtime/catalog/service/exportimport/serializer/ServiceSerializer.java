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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import org.qubership.integration.platform.io.readers.migrations.FileMigrationService;
import org.qubership.integration.platform.io.readers.migrations.system.ServiceDocuments;
import org.qubership.integration.platform.io.readers.migrations.system.ServiceFormatException;
import org.qubership.integration.platform.io.readers.migrations.system.V103ServiceFileMigration;
import org.qubership.integration.platform.io.readers.migrations.system.V103ServiceFileRevert;
import org.qubership.integration.platform.io.readers.system.ServiceFileUtil;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.impl.SwaggerSpecificationParser;
import org.qubership.integration.platform.parsers.impl.WsdlSpecificationParser;
import org.qubership.integration.platform.parsers.impl.WsdlSpecificationParser.MissingWsdlDependencyException;
import org.qubership.integration.platform.parsers.model.ParsedOperation;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.SpecificationImportException;
import org.qubership.integration.platform.runtime.catalog.model.system.OperationProtocol;
import org.qubership.integration.platform.runtime.catalog.model.system.exportimport.*;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.*;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.mapper.services.IntegrationSystemDtoMapper;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.mapper.services.SpecificationGroupDtoMapper;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.mapper.services.SystemModelDtoMapper;
import org.qubership.integration.platform.runtime.catalog.service.extractor.OperationSchemaExtractor;
import org.qubership.integration.platform.runtime.catalog.service.parsers.OperationIds;
import org.qubership.integration.platform.runtime.catalog.util.ExportImportUtils;
import org.qubership.integration.platform.util.XmlSourceEncoding;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.ARCHIVE_RESOURCES_PREFIX;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.CONTENT;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.ID;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.PARENT_ID;
import static org.qubership.integration.platform.io.model.exportimport.system.ServiceDocument.APIS;
import static org.qubership.integration.platform.io.model.exportimport.system.ServiceDocument.SPECIFICATIONS;
import static org.qubership.integration.platform.io.readers.migrations.system.V103ServiceFileMigration.RETRY_IN_LEGACY_FORMAT;

@Component
public class ServiceSerializer {

    private static final String RESTORE_SOURCE = "Restore the API sources and retry. To export selected versions, pass their IDs in usedSystemModelIds to "
            + "/api/v1/cip/systems-catalog/export/system when CIP_EXPORT_REMOVE_UNUSED_SPECS=true.";
    private static final String RETRY_IN_CURRENT_FORMAT =
            "Set CIP_EXPORT_LEGACY_FORMAT=false on Runtime Catalog, restart it, and retry the export.";
    private static final String OPERATIONS = "operations";
    private static final String SPECIFICATION_SOURCES = "specificationSources";
    private static final String FILE_NAME = "fileName";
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
        return serialize(system, null, fileMigrationService.isLegacyExport());
    }

    public ExportedSystemObject serialize(IntegrationSystem system, Set<String> selectedVersionIds, boolean legacy) {
        if (legacy && !ServiceFileUtil.archiveNameForId(system.getId()).equals(system.getId().replace("%", "%25"))) {
            throw new ServiceFormatException(system.getId(), "The service ID cannot be used as a legacy filename", RETRY_IN_CURRENT_FORMAT);
        }
        Map<String, String> resources = new HashMap<>();
        Map<String, String> sourceOwners = new HashMap<>();
        Map<String, String> legacyMetadataEntries = legacy ? collectLegacyMetadataEntries(system, selectedVersionIds) : Map.of();
        List<ObjectNode> groups = new ArrayList<>();
        List<ObjectNode> versions = new ArrayList<>();
        for (SpecificationGroup group : system.getSpecificationGroups()) {
            List<SystemModel> selected = group.getSystemModels().stream()
                    .filter(model -> selectedVersionIds == null || selectedVersionIds.contains(model.getId())).toList();
            if (selectedVersionIds != null && selected.isEmpty()) {
                continue;
            }
            groups.add(yamlMapper.valueToTree(specificationGroupDtoMapper.toExternalEntity(group)));
            for (SystemModel model : selected) {
                versions.add(prepareVersion(model, legacy, resources, sourceOwners, legacyMetadataEntries));
            }
        }

        ObjectNode service = yamlMapper.valueToTree(integrationSystemDtoMapper.toExternalEntity(system));
        ServiceDocuments documents = new ServiceDocuments(service, groups, versions, resources);
        if (legacy) {
            documents = new V103ServiceFileRevert(fileMigrationService).revert(documents);
        } else {
            new V103ServiceFileMigration(yamlMapper).migrate(documents);
        }
        return toExportedSystem(documents, legacy);
    }

    public ExportedSpecification serialize(SystemModel model) {
        IntegrationSystem system = model.getSpecificationGroup().getSystem();
        ExportedIntegrationSystem exported = (ExportedIntegrationSystem) serialize(
                system, Set.of(model.getId()), fileMigrationService.isLegacyExport());
        return exported.getSpecificationGroups().getFirst().getSpecifications().getFirst();
    }

    private static Map<String, String> collectLegacyMetadataEntries(
            IntegrationSystem system, Set<String> selectedVersionIds
    ) {
        Map<String, String> entries = new HashMap<>();
        entries.put(ServiceFileUtil.generateMainSystemFileExportName(system.getId(), true), "service metadata");
        for (SpecificationGroup group : system.getSpecificationGroups()) {
            List<SystemModel> selected = group.getSystemModels().stream()
                    .filter(model -> selectedVersionIds == null || selectedVersionIds.contains(model.getId())).toList();
            if (selectedVersionIds != null && selected.isEmpty()) {
                continue;
            }
            entries.put(ServiceFileUtil.generateSpecificationGroupFileExportName(group.getId(), true),
                    "API group metadata");
            for (SystemModel model : selected) {
                entries.put(ServiceFileUtil.generateSpecificationFileExportName(model.getId(), true),
                        "API metadata");
            }
        }
        return entries;
    }

    private ObjectNode prepareVersion(
            SystemModel model, boolean legacy, Map<String, String> resources, Map<String, String> sourceOwners,
            Map<String, String> legacyMetadataEntries) {
        ObjectNode node = yamlMapper.valueToTree(systemModelDtoMapper.toExternalEntity(model));
        if (!legacy && model.isApi() && model.getSpecificationSources().isEmpty()) {
            throw formatFailure(model, "Missing API source files", RESTORE_SOURCE);
        }
        if (!legacy && model.protocol() == OperationProtocol.SOAP
                && hasSources(model)) {
            if (model.getSpecificationSources().stream().filter(SpecificationSource::isMainSource).count() > 1) {
                throw formatFailure(model, "Cannot identify one WSDL root among multiple main sources", RETRY_IN_LEGACY_FORMAT);
            }
            restoreWsdlBindings(node, model);
        }
        for (SpecificationSource source : model.getSpecificationSources()) {
            if (source.getSource() == null) {
                if (!legacy) {
                    throw formatFailure(model, "Missing source file " + source.getName(),
                            model.isApi() ? RESTORE_SOURCE : RETRY_IN_LEGACY_FORMAT);
                }
                continue;
            }
            if (legacy) {
                validateLegacySource(model, source);
            }
            String path = sourcePath(ExportImportUtils.getFullSpecificationFileName(source), legacy);
            if (legacy && legacyMetadataEntries.containsKey(path)) {
                throw formatFailure(model,
                        "Legacy export would write both " + legacyMetadataEntries.get(path)
                                + " and an API source to '" + path + "'",
                        "Rename the source file or export in the current format.");
            }
            String previous = resources.putIfAbsent(path, source.getSource());
            if (previous != null && !previous.equals(source.getSource())) {
                throw formatFailure(model,
                        "API versions " + sourceOwners.get(path) + " and " + model.getId()
                                + " use different source files at '" + path + "'",
                        "Give the source files distinct paths or export the versions separately.");
            }
            sourceOwners.putIfAbsent(path, model.getId());
        }
        for (JsonNode resource : node.path(CONTENT).path(SPECIFICATION_SOURCES)) {
            ObjectNode source = (ObjectNode) resource;
            source.put(FILE_NAME, sourcePath(source.path(FILE_NAME).asText(), legacy));
        }
        if (legacy && model.isApi()) {
            restoreLegacySchemas(node, model);
        }
        return node;
    }

    private static String sourcePath(String path, boolean legacy) {
        String normalized = Path.of(path.replace('\\', '/')).normalize().toString().replace('\\', '/');
        return !legacy && normalized.startsWith(ARCHIVE_RESOURCES_PREFIX)
                ? normalized.substring(ARCHIVE_RESOURCES_PREFIX.length()) : normalized;
    }

    private static void validateLegacySource(SystemModel model, SpecificationSource source) {
        if (XmlSourceEncoding.requiresOriginalEncoding(source.getSource())) {
            throw formatFailure(model,
                    "Runtime Catalog 1.8.0 requires UTF-8 for source file " + source.getName(),
                    RETRY_IN_CURRENT_FORMAT);
        }
    }

    private ExportedIntegrationSystem toExportedSystem(ServiceDocuments documents, boolean legacy) {
        String parentPath = legacy ? "/" + PARENT_ID : "/" + CONTENT + "/" + APIS;
        Map<String, List<ObjectNode>> versionsByGroup = new HashMap<>();
        if (legacy) {
            for (ObjectNode version : documents.versions()) {
                versionsByGroup.computeIfAbsent(version.at(parentPath).asText(), ignored -> new ArrayList<>()).add(version);
            }
        } else {
            Map<String, ObjectNode> versionsById = new HashMap<>();
            documents.versions().forEach(version -> versionsById.put(version.path(ID).asText(), version));
            for (ObjectNode group : documents.groups()) {
                List<ObjectNode> versions = new ArrayList<>();
                group.at(parentPath).forEach(id -> versions.add(versionsById.get(id.asText())));
                versionsByGroup.put(group.path(ID).asText(), versions);
            }
        }
        Set<String> writtenResources = new HashSet<>();
        List<ExportedSpecificationGroup> groups = documents.groups().stream().map(group -> {
            String id = group.path(ID).asText();
            List<ExportedSpecification> versions = versionsByGroup.getOrDefault(id, List.of()).stream()
                    .map(version -> toExportedVersion(documents, version, legacy, writtenResources)).toList();
            String name = legacy ? ServiceFileUtil.generateSpecificationGroupFileExportName(id, true)
                    : ServiceFileUtil.generateApiGroupFileExportName(id);
            return new ExportedSpecificationGroup(id, group, versions, name);
        }).toList();
        String serviceId = documents.service().path(ID).asText();
        return new ExportedIntegrationSystem(serviceId, documents.service(), groups,
                ServiceFileUtil.generateMainSystemFileExportName(serviceId, legacy));
    }

    private ExportedSpecification toExportedVersion(
            ServiceDocuments documents, ObjectNode version, boolean legacy, Set<String> writtenResources
    ) {
        JsonNode resources = legacy ? version.path(SPECIFICATION_SOURCES) : version.path(CONTENT).path(SPECIFICATIONS);
        List<ExportedSpecificationSource> sources = new ArrayList<>();
        for (JsonNode resource : resources) {
            String path = resource.path(legacy ? FILE_NAME : "filePath").asText();
            if (writtenResources.add(path)) {
                sources.add(new ExportedSpecificationSource(
                        resource.path(ID).textValue(), documents.resources().get(path), ServiceFileUtil.sourceEntryName(path, legacy)));
            }
        }
        String id = version.path(ID).asText();
        String name = legacy ? ServiceFileUtil.generateSpecificationFileExportName(id, true)
                : ServiceFileUtil.generateApiFileExportName(id);
        return new ExportedSpecification(id, version, sources, name);
    }

    private static boolean hasSources(SystemModel model) {
        return !model.getSpecificationSources().isEmpty()
                && model.getSpecificationSources().stream().allMatch(source -> source.getSource() != null);
    }

    private void restoreWsdlBindings(ObjectNode document, SystemModel model) {
        JsonNode operations = document.path(CONTENT).path(OPERATIONS);
        List<SpecificationSource> sources = model.getSpecificationSources();
        Map<String, List<ParsedOperation>> locators;
        Map<String, JsonNode> bindings;
        try {
            locators = schemaExtractor.readWsdlOperationLocators(sources);
            bindings = readMissingWsdlMetadata(document.path(ID).asText(), operations, sources);
        } catch (SpecificationImportException | SpecificationParserException e) {
            throw wsdlBindingFailure(model, sources, e);
        }
        for (JsonNode operation : operations) {
            String operationId = operation.path(ID).asText();
            JsonNode parsed = bindings.get(operationId);
            if (parsed != null) {
                ObjectNode object = (ObjectNode) operation;
                ObjectNode metadata = object.get(SPECIFICATION) instanceof ObjectNode existing
                        ? existing : object.putObject(SPECIFICATION);
                parsed.fields().forEachRemaining(field -> metadata.set(field.getKey(), field.getValue()));
            }
            JsonNode locator = operation.path(SPECIFICATION);
            if (locator.hasNonNull("binding")) {
                ParsedOperation match = WsdlSpecificationParser.findUniqueBinding(
                        locators.getOrDefault(operation.path("name").asText(), List.of()), locator);
                if (match == null) {
                    String recovery = "Correct the operation name, binding, or binding namespace in the API document or WSDL, then retry.";
                    if (!model.isApi()) {
                        recovery += " " + RETRY_IN_LEGACY_FORMAT;
                    }
                    throw formatFailure(model, "Operation " + operationId + " has no unique match in the WSDL sources",
                            recovery);
                }
                if (!locator.hasNonNull("protocol")) {
                    ((ObjectNode) locator).set("protocol", match.getSpecification().path("protocol"));
                }
            }
        }
    }

    private Map<String, JsonNode> readMissingWsdlMetadata(
            String modelId, JsonNode operations, List<SpecificationSource> sources) {
        List<JsonNode> missing = new ArrayList<>();
        operations.forEach(operation -> {
            if (!operation.path(SPECIFICATION).hasNonNull("binding")) {
                missing.add(operation);
            }
        });
        if (missing.isEmpty()) {
            return Map.of();
        }
        List<ParsedOperation> candidates = schemaExtractor.readHistoricalWsdlOperations(sources);

        Map<String, JsonNode> byId = new HashMap<>();
        Map<String, List<ParsedOperation>> byName = new HashMap<>();
        Set<String> usedIds = new HashSet<>();
        for (ParsedOperation candidate : candidates) {
            String id = OperationIds.allocate(modelId, candidate.getName(), usedIds, ignored -> { });
            byId.put(id, candidate.getSpecification());
            byName.computeIfAbsent(candidate.getName(), ignored -> new ArrayList<>()).add(candidate);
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

    private void restoreLegacySchemas(ObjectNode document, SystemModel model) {
        JsonNode operations = document.path(CONTENT).path(OPERATIONS);
        if (operations.isEmpty()) {
            return;
        }
        Map<String, OperationSchemaExtractor.Schemas> schemas;
        try {
            schemas = schemaExtractor.resolveAll(model);
        } catch (OperationSchemaExtractor.OperationNotMatchedException e) {
            throw formatFailure(
                    model,
                    "Operation " + e.getOperationId() + " does not match an operation in " + e.getSourceNames(),
                    "Correct the operation in the API version or in " + e.getSourceNames() + ", then retry the export.",
                    e);
        } catch (SpecificationImportException e) {
            throw legacySchemaFailure(model, e.getMessage(), e);
        }
        boolean openApi = model.isApi() && model.protocol() == OperationProtocol.HTTP;
        for (JsonNode operation : operations) {
            String operationId = operation.path(ID).asText();
            OperationSchemaExtractor.Schemas extracted = schemas.get(operationId);
            if (extracted == null) {
                throw legacySchemaFailure(model, "Cannot derive schemas for operation " + operationId, null);
            }
            ObjectNode operationObject = (ObjectNode) operation;
            setDerivedSchema(operationObject, REQUEST_SCHEMA, extracted.requestSchema());
            setDerivedSchema(operationObject, RESPONSE_SCHEMAS, extracted.responseSchemas());
            if (extracted.specification() != null
                    && (!operation.hasNonNull(SPECIFICATION)
                    || schemaExtractor.isMetadataStub(model, operation.get(SPECIFICATION)))) {
                operationObject.set(SPECIFICATION, extracted.specification());
            } else if (openApi && extracted.specification() != null) {
                SwaggerSpecificationParser.alignComponentReferences(operationObject.path(SPECIFICATION), extracted.specification());
            }
        }
    }

    private static ServiceFormatException wsdlBindingFailure(
            SystemModel model, List<SpecificationSource> sources, Exception e
    ) {
        String cause = rootCauseMessage(e);
        if (sources.stream().noneMatch(SpecificationSource::isMainSource)) {
            return formatFailure(
                    model,
                    "No WSDL source is marked as the root",
                    "Mark the root source or export in the legacy format.",
                    e);
        }
        Throwable parserFailure = e instanceof SpecificationImportException imported && imported.getOriginalException() != null
                ? imported.getOriginalException() : e;
        for (Throwable failure = parserFailure; failure != null; failure = failure.getCause()) {
            if (failure instanceof MissingWsdlDependencyException dependency) {
                return formatFailure(model, dependency.reason(), "Restore the source or correct its reference.", e);
            }
        }
        String missingPrefix = "Missing WSDL source ";
        if (cause != null && cause.startsWith(missingPrefix)) {
            String location = cause.substring(missingPrefix.length());
            return formatFailure(
                    model,
                    "Referenced WSDL source " + location + " is missing",
                    "Restore the source or correct its reference in the importing WSDL or XSD.",
                    e);
        }
        return formatFailure(
                model,
                cause,
                "Fix the XML syntax in the WSDL source and retry the export.",
                e);
    }

    private static ServiceFormatException formatFailure(SystemModel model, String reason, String action) {
        return formatFailure(model, reason, action, null);
    }

    private static ServiceFormatException formatFailure(SystemModel model, String reason, String action, Throwable cause) {
        SpecificationGroup group = model.getSpecificationGroup();
        return new ServiceFormatException(group.getSystem().getId(), group.getId(), model.getId(), reason, action, cause);
    }

    private static ServiceFormatException legacySchemaFailure(SystemModel model, String reason, Throwable cause) {
        return formatFailure(model, reason, "Restore the API sources and retry.", cause);
    }

    private static String rootCauseMessage(Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null
                && current.getCause().getMessage() != null
                && !current.getCause().getMessage().isBlank()) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message != null && message.endsWith(".") ? message.substring(0, message.length() - 1) : message;
    }

    private void setDerivedSchema(ObjectNode operation, String field, Map<String, JsonNode> schema) {
        if (!operation.hasNonNull(field)) {
            operation.set(field, yamlMapper.valueToTree(schema));
        }
    }
}
