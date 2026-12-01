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

package org.qubership.integration.platform.io.readers.system;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.qubership.integration.platform.chain.impl.ImportSpecificationSourceImpl;
import org.qubership.integration.platform.chain.impl.ImportSystemImpl;
import org.qubership.integration.platform.chain.impl.ImportSystemModelImpl;
import org.qubership.integration.platform.chain.model.ImportSpecificationGroup;
import org.qubership.integration.platform.chain.model.ImportSpecificationSource;
import org.qubership.integration.platform.chain.model.ImportSystem;
import org.qubership.integration.platform.chain.model.ImportSystemModel;
import org.qubership.integration.platform.codegen.graphql.configuration.GraphQLCodegenConfiguration;
import org.qubership.integration.platform.io.model.exportimport.system.IntegrationSystemContentDto;
import org.qubership.integration.platform.io.model.exportimport.system.IntegrationSystemDto;
import org.qubership.integration.platform.io.model.exportimport.system.IntegrationSystemType;
import org.qubership.integration.platform.io.model.exportimport.system.ServiceDocument;
import org.qubership.integration.platform.io.model.exportimport.system.SpecificationGroupContentDto;
import org.qubership.integration.platform.io.model.exportimport.system.SpecificationGroupDto;
import org.qubership.integration.platform.io.model.exportimport.system.SpecificationSourceDto;
import org.qubership.integration.platform.io.model.exportimport.system.SystemModelDto;
import org.qubership.integration.platform.io.readers.migrations.FileMigrationService;
import org.qubership.integration.platform.io.readers.migrations.ImportFileMigration;
import org.qubership.integration.platform.io.readers.migrations.MigrationException;
import org.qubership.integration.platform.io.readers.migrations.common.MigrationUtil;
import org.qubership.integration.platform.io.readers.migrations.system.ServiceImportFileMigration;
import org.qubership.integration.platform.io.readers.migrations.versions.VersionsGetterService;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.SpecificationSource;
import org.qubership.integration.platform.parsers.impl.GraphqlSpecificationParser;
import org.qubership.integration.platform.parsers.impl.ProtobufSpecificationParser;
import org.qubership.integration.platform.parsers.impl.ProtobufSpecificationParser.ServicePackages;
import org.qubership.integration.platform.util.XmlSourceEncoding;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.API_FILE_POSTFIX;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.API_GROUP_FILE_POSTFIX;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.CONTENT;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.ID;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.PARENT_ID;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.RESOURCES_FOLDER_PREFIX;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.SPECIFICATION_FILE_POSTFIX;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.SPECIFICATION_FILE_PREFIX;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.SPECIFICATION_GROUP_FILE_POSTFIX;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.SPECIFICATION_GROUP_FILE_PREFIX;
import static org.qubership.integration.platform.io.model.exportimport.system.ServiceDocument.SPECIFICATIONS;
import static org.qubership.integration.platform.io.model.exportimport.system.ServiceDocument.SPECIFICATION_TYPE;

/**
 * Reads an integration-system export into the library {@link ImportSystem} model.
 *
 * <p>The reader owns the whole export, mirroring the chain-side {@code ChainReader}: it migrates the
 * system YAML to the current file version, deserializes it, and assembles the complete graph of
 * specification groups, system models, operations, and specification sources. The catalog turns the
 * finished model into its JPA entities in a later step and no longer walks the archive itself.
 *
 * <p>A modern export keeps each specification group and system model in its own file that shares the
 * archive directory with the system YAML; the reader walks that directory to collect them. A legacy
 * export instead embeds the groups in the system YAML. The reader maps each embedded group, stamps
 * it with its parent system, and descends into the system models the group carries inline, so a
 * legacy archive imports the same graph a modern one does.
 */
@Slf4j
@Component
public class IntegrationSystemReader {

    private static final String SOURCE_PREFIX = "source-";
    private static final String SPECIFICATION_GROUPS_FIELD = "specificationGroups";
    private static final String SYSTEM_MODELS_FIELD = "systemModels";
    private static final String SYNCHRONIZATION_FIELD = "synchronization";
    private static final String OPERATIONS_FIELD = "operations";
    private static final String SPECIFICATION_SOURCES_FIELD = "specificationSources";

    private final YAMLMapper yamlMapper;
    private final FileMigrationService fileMigrationService;
    private final VersionsGetterService versionsGetterService;
    private final Collection<ServiceImportFileMigration> serviceImportFileMigrations;
    private final GraphqlSpecificationParser graphqlParser;

    public IntegrationSystemReader(
            YAMLMapper yamlMapper,
            FileMigrationService fileMigrationService,
            VersionsGetterService versionsGetterService,
            Collection<ServiceImportFileMigration> serviceImportFileMigrations
    ) {
        this(yamlMapper, fileMigrationService, versionsGetterService, serviceImportFileMigrations,
                new GraphqlSpecificationParser(GraphQLCodegenConfiguration.graphqlParser(),
                        GraphQLCodegenConfiguration.graphqlOperationParserOptions(), yamlMapper));
    }

    @Autowired
    public IntegrationSystemReader(
            @Qualifier("defaultYamlMapper") YAMLMapper yamlMapper,
            FileMigrationService fileMigrationService,
            VersionsGetterService versionsGetterService,
            Collection<ServiceImportFileMigration> serviceImportFileMigrations,
            GraphqlSpecificationParser graphqlParser
    ) {
        this.yamlMapper = yamlMapper;
        this.fileMigrationService = fileMigrationService;
        this.versionsGetterService = versionsGetterService;
        this.serviceImportFileMigrations = serviceImportFileMigrations;
        this.graphqlParser = graphqlParser;
    }

    /**
     * Reads the integration system rooted at {@code systemFile}.
     *
     * <p>The archive directory is the file's parent. For a modern export the reader collects the
     * specification groups and system models from the sibling files there and loads each
     * specification source's text; for a legacy export it maps the groups embedded in the system
     * YAML.
     *
     * @param systemFile the exported integration-system YAML file
     * @throws IllegalArgumentException if the file cannot be read or migrated
     */
    public ImportSystem read(File systemFile) {
        return read(systemFile, ServiceDocument::serviceType);
    }

    public ImportSystem read(File systemFile, Function<String, IntegrationSystemType> serviceTypeResolver) {
        try {
            File archiveDirectory = systemFile.getParentFile();
            JsonNode originalSystemNode = yamlMapper.readTree(systemFile);
            String migratedYaml = migrateToCurrentFileVersion(Files.readString(systemFile.toPath()));
            IntegrationSystemType serviceType = serviceTypeResolver.apply(originalSystemNode.path(ServiceDocument.SCHEMA).textValue());
            IntegrationSystemDto dto = readSystemDto(migratedYaml, serviceType);

            ImportSystemImpl model = (ImportSystemImpl) toModel(dto);

            if (hasEmbeddedGroups(dto)) {
                ObjectNode migratedSystemNode = (ObjectNode) yamlMapper.readTree(migratedYaml);
                model.setSpecificationGroups(readLegacyGroups(
                        model, dto, migratedSystemNode, migrationsOf(originalSystemNode), archiveDirectory));
            } else {
                model.setSpecificationGroups(
                        readSeparateGroupsAndModels(systemFile, model.getId(), originalSystemNode));
            }
            return model;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException(
                    "Unable to read integration system from file " + systemFile.getName() + ": " + e.getMessage(), e);
        }
    }

    private IntegrationSystemDto readSystemDto(String yaml, IntegrationSystemType type) throws IOException {
        if (type == null) {
            return yamlMapper.readValue(yaml, IntegrationSystemDto.class);
        }
        JsonNode document = yamlMapper.readTree(yaml);
        if (!(document.path(CONTENT) instanceof ObjectNode content)) {
            throw new IllegalArgumentException("Missing content in service " + document.path(ID).asText());
        }
        content.put("integrationSystemType", type.name());
        return yamlMapper.treeToValue(document, IntegrationSystemDto.class);
    }

    /**
     * Maps an already deserialized integration-system export to the library model. Package-visible
     * so tests can exercise the mapping without a file on disk. The mapped model carries only the
     * system-level fields and, for a legacy export, the embedded specification groups; the reader
     * fills in the separate-file groups and the specification-source text.
     */
    ImportSystem toModel(IntegrationSystemDto dto) {
        return SystemImportModelMapper.toModel(dto);
    }

    private static boolean hasEmbeddedGroups(IntegrationSystemDto dto) {
        IntegrationSystemContentDto content = dto.getContent();
        return content != null && content.getSpecificationGroups() != null
                && !content.getSpecificationGroups().isEmpty();
    }

    /**
     * Reads the specification groups a legacy export embeds in the system YAML.
     *
     * <p>Each group is stamped with the owning system id and kept only when it points at that
     * system, matching the separate-file path. The raw YAML node of the group carries the inline
     * system models, which the mapped DTO drops, so the models are read from that node.
     */
    private List<ImportSpecificationGroup> readLegacyGroups(
            ImportSystem model,
            IntegrationSystemDto dto,
            ObjectNode migratedSystemNode,
            String migrations,
            File archiveDirectory
    ) {
        List<ImportSpecificationGroup> groups = new ArrayList<>();
        List<SpecificationGroupDto> groupDtos = dto.getContent().getSpecificationGroups();
        JsonNode groupsArray = migratedSystemNode.path(CONTENT).path(SPECIFICATION_GROUPS_FIELD);
        for (SpecificationGroupDto groupDto : groupDtos) {
            JsonNode groupNode = findSpecificationGroup(groupsArray, groupDto.getId());
            if (groupNode.isMissingNode() || groupNode.isNull()) {
                continue;
            }
            setGroupParentId(groupDto, model.getId());
            applySynchronization(groupDto, groupNode);

            ImportSpecificationGroup group = buildGroup((ObjectNode) yamlMapper.valueToTree(groupDto), migrations);
            if (!Objects.equals(group.getParentId(), model.getId())) {
                continue;
            }
            groups.add(group);

            JsonNode systemModelsArray = groupNode.path(SYSTEM_MODELS_FIELD);
            if (systemModelsArray.isMissingNode() || systemModelsArray.isNull()) {
                continue;
            }
            readLegacySystemModels(systemModelsArray, groupDto.getId(), migrations, archiveDirectory, groups);
        }
        return groups;
    }

    /**
     * Finds the raw node of one embedded group by id. A single embedded group may be written as a
     * lone object rather than a one-element array, which is returned as-is.
     */
    private static JsonNode findSpecificationGroup(JsonNode groupsArray, String groupId) {
        if (!groupsArray.isArray()) {
            return groupsArray;
        }
        for (JsonNode node : groupsArray) {
            if (Objects.equals(groupId, node.path("id").textValue())) {
                return node;
            }
        }
        return MissingNode.getInstance();
    }

    private static void setGroupParentId(SpecificationGroupDto group, String systemId) {
        if (group.getContent() == null) {
            group.setContent(SpecificationGroupContentDto.builder().build());
        }
        if (systemId != null) {
            group.getContent().setParentId(systemId);
        }
    }

    /**
     * Carries the synchronization flag over from the raw node, which holds it either under
     * {@code content} or, in the oldest layout, directly on the group.
     */
    private static void applySynchronization(SpecificationGroupDto group, JsonNode groupNode) {
        JsonNode synchronization = groupNode.path(CONTENT).path(SYNCHRONIZATION_FIELD);
        if (synchronization.isMissingNode() || synchronization.isNull()) {
            synchronization = groupNode.path(SYNCHRONIZATION_FIELD);
        }
        if (!synchronization.isMissingNode() && !synchronization.isNull()) {
            group.getContent().setSynchronization(synchronization.asBoolean());
        }
    }

    private void readLegacySystemModels(
            JsonNode systemModelsArray,
            String groupId,
            String migrations,
            File archiveDirectory,
            List<ImportSpecificationGroup> groups
    ) {
        if (!systemModelsArray.isArray()) {
            readLegacySystemModel(systemModelsArray, groupId, migrations, archiveDirectory, groups);
            return;
        }
        for (JsonNode systemModelNode : systemModelsArray) {
            readLegacySystemModel(systemModelNode, groupId, migrations, archiveDirectory, groups);
        }
    }

    private void readLegacySystemModel(
            JsonNode systemModelNode,
            String groupId,
            String migrations,
            File archiveDirectory,
            List<ImportSpecificationGroup> groups
    ) {
        if (systemModelNode.isMissingNode() || systemModelNode.isNull() || !systemModelNode.isObject()) {
            return;
        }
        ImportSystemModel systemModel =
                buildModel(prepareSystemModelNode(systemModelNode, groupId), migrations, archiveDirectory);
        groups.stream()
                .filter(group -> Objects.equals(group.getId(), systemModel.getParentId()))
                .findFirst()
                .ifPresent(group -> group.getSystemModels().add(systemModel));
    }

    /**
     * Normalizes one inline system model to the shape {@link #buildModel} expects: fields under
     * {@code content}, a parent id pointing at the owning group, and the operations and
     * specification sources the oldest layout keeps beside {@code content} rather than inside it.
     */
    private ObjectNode prepareSystemModelNode(JsonNode systemModelNode, String groupId) {
        ObjectNode result = systemModelNode.has(CONTENT)
                ? (ObjectNode) systemModelNode.deepCopy()
                : MigrationUtil.moveFieldsToContentField((ObjectNode) systemModelNode);
        ensureModelContentParentId(result, groupId);
        mergeLegacyFieldsIntoContent(result, systemModelNode, OPERATIONS_FIELD);
        mergeLegacyFieldsIntoContent(result, systemModelNode, SPECIFICATION_SOURCES_FIELD);
        return result;
    }

    private static void mergeLegacyFieldsIntoContent(ObjectNode model, JsonNode source, String fieldName) {
        JsonNode legacyField = source.path(fieldName);
        if (!legacyField.isArray() || legacyField.isEmpty()) {
            return;
        }
        if (model.path(CONTENT) instanceof ObjectNode contentObject
                && (!contentObject.has(fieldName) || contentObject.get(fieldName).isEmpty())) {
            contentObject.set(fieldName, legacyField);
        }
    }

    private void ensureModelContentParentId(ObjectNode model, String groupId) {
        JsonNode contentModel = model.path(CONTENT);
        if (contentModel.isMissingNode() || contentModel.isNull() || !contentModel.isObject()) {
            ObjectNode contentNode = yamlMapper.createObjectNode();
            contentNode.put(PARENT_ID, groupId);
            model.set(CONTENT, contentNode);
        } else if (contentModel.path(PARENT_ID).isMissingNode() || contentModel.path(PARENT_ID).isNull()) {
            ((ObjectNode) contentModel).put(PARENT_ID, groupId);
        }
    }

    private List<ImportSpecificationGroup> readSeparateGroupsAndModels(
            File systemFile,
            String systemId,
            JsonNode originalSystemNode
    ) throws IOException {
        List<SiblingDocument> files = readSiblingDocuments(systemFile);
        String migrations = migrationsOf(originalSystemNode);

        GroupDocuments groupDocuments = readGroupDocuments(files, migrations);
        files.stream().filter(file -> file.kind() == DocumentKind.MODEL || file.kind() == DocumentKind.API)
                .forEach(file -> readModel(file, migrations, systemFile.getParentFile(), systemId, groupDocuments));

        List<ImportSpecificationGroup> groups = new ArrayList<>(groupDocuments.groups().values());
        groups.removeIf(group -> !Objects.equals(group.getParentId(), systemId));
        return groups;
    }

    public Map<String, String> readApiOwners(File systemFile, String systemId) {
        try {
            List<SiblingDocument> files = readSiblingDocuments(systemFile);
            if (files.isEmpty()) {
                return Map.of();
            }

            String migrations = migrationsOf(yamlMapper.readTree(systemFile));
            GroupDocuments groupDocuments = readGroupDocuments(files, migrations);
            Map<String, String> result = new LinkedHashMap<>();
            groupDocuments.apiOwners().forEach((id, owners) -> {
                ImportSpecificationGroup owner = owners.getFirst();
                if (Objects.equals(owner.getParentId(), systemId)) {
                    result.put(id, owner.getId());
                }
            });

            Set<String> apiIds = new HashSet<>();
            for (SiblingDocument apiFile : files.stream().filter(file -> file.kind() == DocumentKind.API).toList()) {
                String apiId = apiFile.document().path(ID).asText();
                String owner = apiOwner(apiId, systemId, groupDocuments).getId();
                if (!apiIds.add(apiId)) {
                    throw new ApiOwnershipException("API " + apiId + " has multiple files in group " + owner);
                }
            }
            return result;
        } catch (IOException e) {
            throw new ApiOwnershipException("Cannot read API ownership in service " + systemId, e);
        }
    }

    private GroupDocuments readGroupDocuments(List<SiblingDocument> files, String migrations) {
        Map<String, ImportSpecificationGroup> groups = new LinkedHashMap<>();
        Map<String, List<ImportSpecificationGroup>> apiOwners = new HashMap<>();
        files.stream().filter(file -> file.kind() == DocumentKind.GROUP || file.kind() == DocumentKind.API_GROUP)
                .forEach(file -> readGroup(file, migrations, groups, apiOwners));
        apiOwners.forEach((id, owners) -> {
            if (owners.size() != 1) {
                throw new ApiOwnershipException("API " + id + " belongs to multiple groups "
                        + owners.stream().map(ImportSpecificationGroup::getId).toList());
            }
        });
        return new GroupDocuments(groups, apiOwners);
    }

    private record GroupDocuments(
            Map<String, ImportSpecificationGroup> groups,
            Map<String, List<ImportSpecificationGroup>> apiOwners
    ) { }

    private static ImportSpecificationGroup apiOwner(String id, String systemId, GroupDocuments documents) {
        List<ImportSpecificationGroup> owners = documents.apiOwners().getOrDefault(id, List.of());
        if (owners.isEmpty()) {
            throw new ApiOwnershipException("API " + id + " has no group in service " + systemId);
        }
        ImportSpecificationGroup owner = owners.getFirst();
        if (!Objects.equals(owner.getParentId(), systemId)) {
            throw new ApiOwnershipException("API " + id + " belongs to group " + owner.getId()
                    + " in service " + owner.getParentId() + ", outside service " + systemId);
        }
        return owner;
    }

    private void readGroup(
            SiblingDocument file,
            String migrations,
            Map<String, ImportSpecificationGroup> groups,
            Map<String, List<ImportSpecificationGroup>> apiOwners
    ) {
        try {
            SpecificationGroupDto dto = readGroupDto(file.document(), file.file(), migrations);
            ImportSpecificationGroup group = SystemImportModelMapper.toModel(dto);
            groups.putIfAbsent(group.getId(), group);
            if (dto.getContent() != null && dto.getContent().getApis() != null) {
                dto.getContent().getApis().stream().distinct()
                        .forEach(id -> apiOwners.computeIfAbsent(id, key -> new ArrayList<>()).add(group));
            }
        } catch (IOException | MigrationException exception) {
            throw new ApiOwnershipException("Cannot read API group file " + file.file().getName(), exception);
        }
    }

    private void readModel(
            SiblingDocument file,
            String migrations,
            File archiveDirectory,
            String systemId,
            GroupDocuments groupDocuments
    ) {
        try {
            ObjectNode document = file.document();
            if (file.kind() == DocumentKind.API) {
                String id = document.path(ID).asText();
                ImportSpecificationGroup owner = apiOwner(id, systemId, groupDocuments);
                owner.getSystemModels().add(buildApi(document, file.file(), archiveDirectory, owner.getId()));
            } else {
                ImportSystemModel model = buildModel(document, file.file(), migrations, archiveDirectory);
                ImportSpecificationGroup owner = groupDocuments.groups().get(model.getParentId());
                if (owner != null && Objects.equals(owner.getParentId(), systemId)) {
                    owner.getSystemModels().add(model);
                }
            }
        } catch (IOException exception) {
            throw new IllegalArgumentException("Cannot read API file " + file.file().getName(), exception);
        }
    }

    private ImportSystemModel buildApi(ObjectNode document, File file, File archiveDirectory, String ownerId) throws IOException {
        SystemModelDto dto = yamlMapper.readValue(file, SystemModelDto.class);
        if (!(document.path(CONTENT) instanceof ObjectNode content) || dto.getContent() == null) {
            throw new IllegalArgumentException("Missing content in API " + dto.getId());
        }

        content.put(PARENT_ID, ownerId);
        List<SpecificationSourceDto> sources = new ArrayList<>();
        int sourceIndex = 0;
        for (JsonNode resource : content.path(SPECIFICATIONS)) {
            String filePath = resource.path("filePath").textValue();
            if (StringUtils.isBlank(filePath)) {
                throw new IllegalArgumentException("Missing filePath in API " + dto.getId());
            }
            sources.add(SpecificationSourceDto.builder()
                    .id(resource.path(ID).asText(dto.getId() + "-source-" + sourceIndex))
                    .name(filePath.startsWith(RESOURCES_FOLDER_PREFIX)
                            ? filePath.substring(RESOURCES_FOLDER_PREFIX.length()) : filePath)
                    .sourceHash(resource.path("sourceHash").textValue())
                    .fileName(filePath)
                    .mainSource(resource.path("isRoot").asBoolean(false))
                    .build());
            sourceIndex++;
        }
        stripCommonSourceDirectory(sources);
        List<ImportSpecificationSource> apiSources = sources.stream().map(SystemImportModelMapper::toModel).toList();
        readSpecificationSources(apiSources, archiveDirectory);

        String specificationType = content.path(SPECIFICATION_TYPE).textValue();
        ServicePackages protobufPackages = ServicePackages.EMPTY;
        if ("protobuf".equals(specificationType) && !content.path(OPERATIONS_FIELD).isEmpty()) {
            List<SpecificationSource> parserSources = apiSources.stream()
                    .map(source -> new SpecificationSource(source.getName(), source.getSource())).toList();
            protobufPackages = ProtobufSpecificationParser.readServicePackages(parserSources);
        }
        for (JsonNode operation : content.path(OPERATIONS_FIELD)) {
            if (operation instanceof ObjectNode operationObject) {
                ServiceDocument.readApiOperation(operationObject, specificationType, protobufPackages);
            }
        }
        if ("graphql".equals(specificationType)) {
            deriveGraphqlPaths(content.path(OPERATIONS_FIELD), apiSources);
        }

        SystemModelDto converted = yamlMapper.treeToValue(document, SystemModelDto.class);
        converted.setName(StringUtils.defaultIfBlank(dto.getName(), dto.getContent().getVersion()));
        converted.getContent().setVersion(StringUtils.defaultIfBlank(dto.getContent().getVersion(), dto.getName()));
        ImportSystemModelImpl model = (ImportSystemModelImpl) SystemImportModelMapper.toModel(converted);
        model.setApi(true);
        model.setSpecificationSources(apiSources);
        return model;
    }

    private void deriveGraphqlPaths(JsonNode operations, List<ImportSpecificationSource> sources) {
        List<ObjectNode> missingPaths = new ArrayList<>();
        for (JsonNode operation : operations) {
            if (operation instanceof ObjectNode object && StringUtils.isBlank(operation.path("path").textValue())) {
                missingPaths.add(object);
            }
        }
        if (missingPaths.isEmpty()) {
            return;
        }
        List<SpecificationSource> parserSources = sources.stream()
                .map(source -> new SpecificationSource(source.getName(), source.getSource(), source.isMainSource()))
                .toList();
        Map<GraphqlOperationKey, String> paths = new HashMap<>();
        try {
            graphqlParser.parseSpecification(null, parserSources, ignored -> { }).getOperations().forEach(operation ->
                    paths.put(new GraphqlOperationKey(operation.getMethod(), operation.getName()), operation.getPath()));
        } catch (SpecificationParserException e) {
            // Report source failures when the operation is read.
            return;
        }
        for (ObjectNode operation : missingPaths) {
            String path = paths.get(new GraphqlOperationKey(operation.path("method").textValue(), operation.path("name").textValue()));
            if (path != null) {
                operation.put("path", path);
            }
        }
    }

    private record GraphqlOperationKey(String method, String name) { }

    private static void stripCommonSourceDirectory(List<SpecificationSourceDto> sources) {
        if (sources.isEmpty()) {
            return;
        }
        String first = sources.getFirst().getName();
        int separator = first.indexOf('/');
        if (separator >= 0 && first.startsWith(SOURCE_PREFIX)) {
            String directory = first.substring(0, separator + 1);
            if (sources.stream().allMatch(source -> source.getName().startsWith(directory))) {
                sources.forEach(source -> source.setName(source.getName().substring(directory.length())));
            }
        }
    }

    private ImportSpecificationGroup buildGroup(ObjectNode node, String migrations) {
        return buildGroup(node, null, migrations);
    }

    /**
     * {@code file} is the group's own file, or {@code null} for a group inlined in the system file.
     * Binding a current-format file from text keeps unquoted number-like strings; a tree would turn
     * {@code 1.10} into {@code 1.1}.
     */
    private ImportSpecificationGroup buildGroup(ObjectNode node, File file, String migrations) {
        try {
            return SystemImportModelMapper.toModel(readGroupDto(node, file, migrations));
        } catch (MigrationException exception) {
            throw new RuntimeException("Failed to migrate specification group data", exception);
        } catch (Exception exception) {
            throw new RuntimeException("Failed to construct specification group from YAML", exception);
        }
    }

    private SpecificationGroupDto readGroupDto(ObjectNode node, File file, String migrations)
            throws IOException, MigrationException {
        return file != null && node.has(CONTENT)
                ? yamlMapper.readValue(file, SpecificationGroupDto.class)
                : yamlMapper.treeToValue(node.has(CONTENT) ? node : migrate(node, migrations), SpecificationGroupDto.class);
    }

    private ImportSystemModel buildModel(ObjectNode node, String migrations, File archiveDirectory) {
        return buildModel(node, null, migrations, archiveDirectory);
    }

    /** {@code file} is the model's own file, or {@code null} for a model inlined in the system file. */
    private ImportSystemModel buildModel(ObjectNode node, File file, String migrations, File archiveDirectory) {
        try {
            SystemModelDto dto = file != null && node.has(CONTENT)
                    ? yamlMapper.readValue(file, SystemModelDto.class)
                    : yamlMapper.treeToValue(node.has(CONTENT) ? node : migrate(node, migrations), SystemModelDto.class);
            ImportSystemModel systemModel = SystemImportModelMapper.toModel(dto);
            readSpecificationSources(systemModel.getSpecificationSources(), archiveDirectory);
            return systemModel;
        } catch (MigrationException exception) {
            throw new RuntimeException("Failed to migrate specification data", exception);
        } catch (Exception exception) {
            throw new RuntimeException("Failed to construct specification from YAML", exception);
        }
    }

    private void readSpecificationSources(List<ImportSpecificationSource> sources, File archiveDirectory) {
        for (ImportSpecificationSource source : sources) {
            ((ImportSpecificationSourceImpl) source).setSource(readSpecificationSource(source, archiveDirectory));
        }
    }

    private ObjectNode migrate(ObjectNode node, String migrations) throws MigrationException {
        if (migrations != null) {
            node.set("migrations", TextNode.valueOf(migrations));
        }
        return fileMigrationService.migrate(
                node,
                serviceImportFileMigrations.stream().map(ImportFileMigration.class::cast).toList());
    }

    /**
     * Reads a specification source from the archive directory, or returns {@code null} when
     * the file is missing. Falls back to the resources subfolder when the recorded file name does
     * not resolve directly, matching how the sources are laid out on export.
     *
     * <p>Older archives omit the file name, so the lookup falls back to the source's name and then
     * its id.
     */
    private String readSpecificationSource(ImportSpecificationSource source, File archiveDirectory) {
        String fileName = extractSpecSourceFileName(source);
        Path directory = archiveDirectory.toPath().toAbsolutePath().normalize();
        Path sourcePath = directory.resolve(fileName).normalize();
        if (!sourcePath.startsWith(directory)) {
            throw new IllegalArgumentException("Specification source is outside the service directory: " + fileName);
        }
        if (!Files.exists(sourcePath) && !fileName.startsWith(RESOURCES_FOLDER_PREFIX)) {
            sourcePath = directory.resolve(RESOURCES_FOLDER_PREFIX + fileName).normalize();
        }
        if (!Files.exists(sourcePath)) {
            log.warn("Specification source file not found: {}", fileName);
            return null;
        }
        try {
            if (XmlSourceEncoding.isXmlFile(fileName) || XmlSourceEncoding.isXmlFile(source.getName())) {
                return XmlSourceEncoding.fromBytes(Files.readAllBytes(sourcePath));
            }
            return Files.readString(sourcePath);
        } catch (IOException e) {
            throw new RuntimeException("Failed to read specification source", e);
        }
    }

    private static String extractSpecSourceFileName(ImportSpecificationSource source) {
        return StringUtils.firstNonBlank(source.getFileName(), source.getName(), source.getId());
    }

    private static Collection<File> listFiles(File archiveDirectory) {
        try (Stream<Path> fs = Files.walk(archiveDirectory.toPath())) {
            return fs.filter(Files::isRegularFile)
                    .filter(path -> {
                        Path relative = archiveDirectory.toPath().relativize(path);
                        String folder = relative.getName(0).toString();
                        return relative.getNameCount() == 1 || !folder.equals("resources") && !folder.startsWith(SOURCE_PREFIX);
                    })
                    .map(Path::toFile).toList();
        } catch (IOException e) {
            throw new RuntimeException("Failed to list service directory", e);
        }
    }

    private enum DocumentKind {
        GROUP("specification-group", SPECIFICATION_GROUP_FILE_POSTFIX, SPECIFICATION_GROUP_FILE_PREFIX),
        API_GROUP(ServiceDocument.API_GROUP, API_GROUP_FILE_POSTFIX, null),
        MODEL("specification", SPECIFICATION_FILE_POSTFIX, SPECIFICATION_FILE_PREFIX),
        API(ServiceDocument.API, API_FILE_POSTFIX, null);

        private final String schema;
        private final String suffix;
        private final String legacyPrefix;

        DocumentKind(String schema, String suffix, String legacyPrefix) {
            this.schema = schema;
            this.suffix = suffix;
            this.legacyPrefix = legacyPrefix;
        }

        boolean matchesSuffix(String name) {
            return ServiceDocument.fileKindStart(name, suffix) >= 0;
        }

        boolean matchesLegacyPrefix(String name) {
            return legacyPrefix != null && name.startsWith(legacyPrefix);
        }
    }

    private record SiblingDocument(File file, ObjectNode document, DocumentKind kind) { }

    private List<SiblingDocument> readSiblingDocuments(File systemFile) throws IOException {
        List<SiblingDocument> documents = new ArrayList<>();
        for (File file : listFiles(systemFile.getParentFile())) {
            String name = file.getName();
            if (file.equals(systemFile) || !name.endsWith(".yaml") && !name.endsWith(".yml")) {
                continue;
            }

            DocumentKind legacy = Stream.of(DocumentKind.values()).filter(kind -> kind.matchesLegacyPrefix(name))
                    .findFirst().orElse(null);
            DocumentKind typed = Stream.of(DocumentKind.values()).filter(kind -> kind.matchesSuffix(name))
                    .findFirst().orElse(null);
            if (legacy == null && typed == null) {
                continue;
            }

            ObjectNode document = readObjectNode(file);
            DocumentKind effective = Stream.of(DocumentKind.values())
                    .filter(kind -> ServiceDocument.hasSchema(document, kind.schema))
                    .findFirst().orElse(null);
            if (effective == null) {
                String id = document.path(ID).textValue();
                boolean legacyName = legacy != null && (typed == null || !document.has(CONTENT)
                        || id != null && name.substring(0, name.lastIndexOf('.')).equals(legacy.legacyPrefix + id));
                effective = legacyName ? legacy : typed;
            }
            documents.add(new SiblingDocument(file, document, effective));
        }
        return documents;
    }

    private ObjectNode readObjectNode(File file) throws IOException {
        JsonNode node = yamlMapper.readTree(file);
        if (!node.isObject()) {
            throw new RuntimeException("Expected object node but got " + node.getNodeType().name());
        }
        return (ObjectNode) node;
    }

    private String migrateToCurrentFileVersion(String systemYaml) throws MigrationException {
        List<ImportFileMigration> migrations = serviceImportFileMigrations.stream()
                .map(ImportFileMigration.class::cast)
                .toList();
        return fileMigrationService.migrate(systemYaml, migrations);
    }

    /**
     * The migrations of the system YAML, stamped on every separate file that still needs migrating.
     * {@code null} when the system file has none, so the separate files are read as current.
     */
    private String migrationsOf(JsonNode systemNode) {
        return versionsGetterService.getVersions(systemNode)
                .map(versions -> versions.stream().sorted().toList().toString())
                .orElse(null);
    }
}
