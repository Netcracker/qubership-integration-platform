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
import org.qubership.integration.platform.runtime.catalog.model.system.OperationProtocol;
import org.qubership.integration.platform.runtime.catalog.model.system.exportimport.*;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.*;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.mapper.services.IntegrationSystemDtoMapper;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.mapper.services.SpecificationGroupDtoMapper;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.mapper.services.SystemModelDtoMapper;
import org.qubership.integration.platform.runtime.catalog.service.extractor.OperationSchemaExtractor;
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
import static org.qubership.integration.platform.runtime.catalog.service.exportimport.serializer.ServiceExportErrors.formatFailure;

@Component
public class ServiceSerializer {

    private static final String RESTORE_SOURCE = "Restore the API sources and retry. When CIP_EXPORT_REMOVE_UNUSED_SPECS=true, "
            + "you can export selected versions by sending one usedSystemModelId parameter per version to "
            + "/api/v1/cip/systems-catalog/export/system.";
    private static final String RETRY_IN_CURRENT_FORMAT =
            "Set CIP_EXPORT_LEGACY_FORMAT=false on Runtime Catalog, restart it, and retry the export.";
    private static final String SPECIFICATION_SOURCES = "specificationSources";
    private static final String FILE_NAME = "fileName";

    private final YAMLMapper yamlMapper;
    private final IntegrationSystemDtoMapper integrationSystemDtoMapper;
    private final SpecificationGroupDtoMapper specificationGroupDtoMapper;
    private final SystemModelDtoMapper systemModelDtoMapper;
    private final FileMigrationService fileMigrationService;
    private final WsdlBindingResolver wsdlBindings;
    private final LegacyOperationWriter legacyOperations;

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
        this.wsdlBindings = new WsdlBindingResolver(yamlMapper, schemaExtractor);
        this.legacyOperations = new LegacyOperationWriter(yamlMapper, schemaExtractor);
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
        Map<String, String> legacyMetadataEntries = legacy ? new HashMap<>() : Map.of();
        if (legacy) {
            legacyMetadataEntries.put(ServiceFileUtil.generateMainSystemFileExportName(system.getId(), true), "service metadata");
        }
        List<ObjectNode> groups = new ArrayList<>();
        List<SystemModel> models = new ArrayList<>();
        for (SpecificationGroup group : system.getSpecificationGroups()) {
            List<SystemModel> selected = group.getSystemModels().stream()
                    .filter(model -> selectedVersionIds == null || selectedVersionIds.contains(model.getId())).toList();
            if (selectedVersionIds != null && selected.isEmpty()) {
                continue;
            }
            groups.add(yamlMapper.valueToTree(specificationGroupDtoMapper.toExternalEntity(group)));
            models.addAll(selected);
            if (legacy) {
                legacyMetadataEntries.put(ServiceFileUtil.generateSpecificationGroupFileExportName(group.getId(), true),
                        "API group metadata");
                for (SystemModel model : selected) {
                    legacyMetadataEntries.put(ServiceFileUtil.generateSpecificationFileExportName(model.getId(), true),
                            "API metadata");
                }
            }
        }
        List<ObjectNode> versions = new ArrayList<>();
        for (SystemModel model : models) {
            versions.add(prepareVersion(model, legacy, resources, sourceOwners, legacyMetadataEntries));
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
            wsdlBindings.restore(node, model);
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
            legacyOperations.write(node, model);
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
}
