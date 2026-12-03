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

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.qubership.integration.platform.chain.impl.ImportSpecificationSourceImpl;
import org.qubership.integration.platform.chain.impl.ImportSystemImpl;
import org.qubership.integration.platform.chain.model.ImportSpecificationGroup;
import org.qubership.integration.platform.chain.model.ImportSpecificationSource;
import org.qubership.integration.platform.chain.model.ImportSystem;
import org.qubership.integration.platform.chain.model.ImportSystemModel;
import org.qubership.integration.platform.io.model.exportimport.system.IntegrationSystemContentDto;
import org.qubership.integration.platform.io.model.exportimport.system.IntegrationSystemDto;
import org.qubership.integration.platform.io.model.exportimport.system.SpecificationGroupContentDto;
import org.qubership.integration.platform.io.model.exportimport.system.SpecificationGroupDto;
import org.qubership.integration.platform.io.model.exportimport.system.SystemModelDto;
import org.qubership.integration.platform.io.readers.migrations.FileMigrationService;
import org.qubership.integration.platform.io.readers.migrations.ImportFileMigration;
import org.qubership.integration.platform.io.readers.migrations.MigrationException;
import org.qubership.integration.platform.io.readers.migrations.common.MigrationUtil;
import org.qubership.integration.platform.io.readers.migrations.system.ServiceImportFileMigration;
import org.qubership.integration.platform.io.readers.migrations.versions.VersionsGetterService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.MissingNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.node.StringNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.CONTENT;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.PARENT_ID;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.RESOURCES_FOLDER_PREFIX;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.SPECIFICATION_FILE_POSTFIX;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.SPECIFICATION_FILE_PREFIX;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.SPECIFICATION_GROUP_FILE_POSTFIX;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.SPECIFICATION_GROUP_FILE_PREFIX;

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

    private static final String SPECIFICATION_GROUPS_FIELD = "specificationGroups";
    private static final String SYSTEM_MODELS_FIELD = "systemModels";
    private static final String SYNCHRONIZATION_FIELD = "synchronization";
    private static final String OPERATIONS_FIELD = "operations";
    private static final String SPECIFICATION_SOURCES_FIELD = "specificationSources";

    private final YAMLMapper yamlMapper;
    private final FileMigrationService fileMigrationService;
    private final VersionsGetterService versionsGetterService;
    private final Collection<ServiceImportFileMigration> serviceImportFileMigrations;

    public IntegrationSystemReader(
            @Qualifier("defaultYamlMapper") YAMLMapper yamlMapper,
            FileMigrationService fileMigrationService,
            VersionsGetterService versionsGetterService,
            Collection<ServiceImportFileMigration> serviceImportFileMigrations
    ) {
        this.yamlMapper = yamlMapper;
        this.fileMigrationService = fileMigrationService;
        this.versionsGetterService = versionsGetterService;
        this.serviceImportFileMigrations = serviceImportFileMigrations;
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
        try {
            File archiveDirectory = systemFile.getParentFile();
            JsonNode originalSystemNode = yamlMapper.readTree(systemFile);
            String migratedYaml = migrateToCurrentFileVersion(Files.readString(systemFile.toPath()));
            IntegrationSystemDto dto = yamlMapper.readValue(migratedYaml, IntegrationSystemDto.class);

            ImportSystemImpl model = (ImportSystemImpl) toModel(dto);

            if (hasEmbeddedGroups(dto)) {
                ObjectNode migratedSystemNode = (ObjectNode) yamlMapper.readTree(migratedYaml);
                model.setSpecificationGroups(readLegacyGroups(
                        model, dto, migratedSystemNode, migrationsOf(originalSystemNode), archiveDirectory));
            } else {
                model.setSpecificationGroups(
                        readSeparateGroupsAndModels(archiveDirectory, model.getId(), originalSystemNode));
            }
            return model;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException(
                    "Unable to read integration system from file " + systemFile.getName() + ": " + e.getMessage(), e);
        }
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
            if (Objects.equals(groupId, node.path("id").stringValue())) {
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
            File archiveDirectory,
            String systemId,
            JsonNode originalSystemNode
    ) {
        Collection<File> files = listFiles(archiveDirectory);
        String migrations = migrationsOf(originalSystemNode);

        List<ImportSpecificationGroup> groups = new ArrayList<>();
        Stream.concat(
                        getFilesDataDeprecated(files, SPECIFICATION_GROUP_FILE_PREFIX),
                        getFilesData(files, SPECIFICATION_GROUP_FILE_POSTFIX))
                .forEach(file -> {
                    ImportSpecificationGroup group = buildGroup(file, migrations);
                    if (Objects.equals(group.getParentId(), systemId)) {
                        groups.add(group);
                    }
                });

        Stream.concat(
                        getFilesDataDeprecated(files, SPECIFICATION_FILE_PREFIX),
                        getFilesData(files, SPECIFICATION_FILE_POSTFIX))
                .forEach(file -> {
                    ImportSystemModel systemModel = buildModel(file, migrations, archiveDirectory);
                    groups.stream()
                            .filter(group -> Objects.equals(group.getId(), systemModel.getParentId()))
                            .findFirst()
                            .ifPresent(group -> group.getSystemModels().add(systemModel));
                });
        return groups;
    }

    private ImportSpecificationGroup buildGroup(File file, String migrations) {
        try {
            return buildGroup(readObjectNode(file), file, migrations);
        } catch (IOException | JacksonException exception) {
            throw new RuntimeException("Failed to construct specification group from YAML", exception);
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
            SpecificationGroupDto dto = file != null && node.has(CONTENT)
                    ? yamlMapper.readValue(file, SpecificationGroupDto.class)
                    : yamlMapper.treeToValue(node.has(CONTENT) ? node : migrate(node, migrations), SpecificationGroupDto.class);
            return SystemImportModelMapper.toModel(dto);
        } catch (MigrationException exception) {
            throw new RuntimeException("Failed to migrate specification group data", exception);
        } catch (Exception exception) {
            throw new RuntimeException("Failed to construct specification group from YAML", exception);
        }
    }

    private ImportSystemModel buildModel(File file, String migrations, File archiveDirectory) {
        try {
            return buildModel(readObjectNode(file), file, migrations, archiveDirectory);
        } catch (IOException | JacksonException exception) {
            throw new RuntimeException("Failed to construct specification from YAML", exception);
        }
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
            for (ImportSpecificationSource source : systemModel.getSpecificationSources()) {
                ((ImportSpecificationSourceImpl) source)
                        .setSource(readSpecificationSource(source, archiveDirectory));
            }
            return systemModel;
        } catch (MigrationException exception) {
            throw new RuntimeException("Failed to migrate specification data", exception);
        } catch (Exception exception) {
            throw new RuntimeException("Failed to construct specification from YAML", exception);
        }
    }

    private ObjectNode migrate(ObjectNode node, String migrations) throws MigrationException {
        if (migrations != null) {
            node.set("migrations", StringNode.valueOf(migrations));
        }
        return fileMigrationService.migrate(
                node,
                serviceImportFileMigrations.stream().map(ImportFileMigration.class::cast).toList());
    }

    /**
     * Reads a specification source's text from the archive directory, or returns {@code null} when
     * the file is missing. Falls back to the resources subfolder when the recorded file name does
     * not resolve directly, matching how the sources are laid out on export.
     *
     * <p>Older archives omit the file name, so the lookup falls back to the source's name and then
     * its id.
     */
    private String readSpecificationSource(ImportSpecificationSource source, File archiveDirectory) {
        String fileName = extractSpecSourceFileName(source);
        Path sourcePath = archiveDirectory.toPath().resolve(fileName);
        if (!Files.exists(sourcePath) && !fileName.contains(RESOURCES_FOLDER_PREFIX)) {
            sourcePath = archiveDirectory.toPath().resolve(RESOURCES_FOLDER_PREFIX + fileName);
        }
        if (!Files.exists(sourcePath)) {
            log.warn("Specification source file not found: {}", fileName);
            return null;
        }
        try {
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
                    .map(Path::toFile).toList();
        } catch (IOException e) {
            throw new RuntimeException("Failed to list service directory", e);
        }
    }

    @Deprecated
    private Stream<File> getFilesDataDeprecated(Collection<File> files, String namePrefix) {
        return files.stream().filter(file -> file.getName().startsWith(namePrefix));
    }

    private Stream<File> getFilesData(Collection<File> files, String nameInfix) {
        return files.stream()
                .filter(file -> file.getName().contains(nameInfix)
                        && (file.getName().endsWith(".yaml") || file.getName().endsWith(".yml")));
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
