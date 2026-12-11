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

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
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
import org.qubership.integration.platform.io.model.exportimport.system.SystemModelDto;
import org.qubership.integration.platform.io.readers.migrations.FileMigrationService;
import org.qubership.integration.platform.io.readers.migrations.ImportFileMigration;
import org.qubership.integration.platform.io.readers.migrations.MigrationException;
import org.qubership.integration.platform.io.readers.migrations.common.MigrationUtil;
import org.qubership.integration.platform.io.readers.migrations.system.ServiceDocuments;
import org.qubership.integration.platform.io.readers.migrations.system.ServiceImportFileMigration;
import org.qubership.integration.platform.io.readers.migrations.system.V103ServiceFileMigration;
import org.qubership.integration.platform.io.readers.migrations.versions.VersionsGetterService;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.SpecificationSource;
import org.qubership.integration.platform.parsers.impl.GraphqlSpecificationParser;
import org.qubership.integration.platform.util.XmlSourceEncoding;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.API_FILE_POSTFIX;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.API_GROUP_FILE_POSTFIX;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.ARCHIVE_RESOURCES_PREFIX;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.CONTENT;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.ID;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.PARENT_ID;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.RESOURCES_FOLDER_PREFIX;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.SPECIFICATION_FILE_POSTFIX;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.SPECIFICATION_FILE_PREFIX;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.SPECIFICATION_GROUP_FILE_POSTFIX;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.SPECIFICATION_GROUP_FILE_PREFIX;
import static org.qubership.integration.platform.io.model.exportimport.system.ServiceDocument.SPECIFICATION_TYPE;

/**
 * Reads an integration-system export into the library {@link ImportSystem} model.
 *
 * <p>The reader owns the whole export, mirroring the chain-side {@code ChainReader}: it migrates the
 * system YAML to the current file version, deserializes it, and assembles the complete graph of
 * specification groups, system models, operations, and specification sources. The catalog turns the
 * finished model into its JPA entities in a later step and no longer walks the archive itself.
 *
 * <p>Current and legacy exports store groups and versions beside the service file. The reader also
 * accepts historical service documents with embedded groups and versions.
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
     * <p>Current and legacy archives can store groups and versions beside the service file.
     * Historical archives can embed groups in the service document.
     *
     * @param systemFile the exported integration-system YAML file
     * @throws IllegalArgumentException if the file cannot be read or migrated
     */
    public ImportSystem read(File systemFile) {
        return read(systemFile, ServiceDocument::serviceType);
    }

    public ImportSystem read(File systemFile, Function<String, IntegrationSystemType> serviceTypeResolver) {
        return read(systemFile, serviceTypeResolver, UnaryOperator.identity());
    }

    public ImportSystem read(
            File systemFile,
            Function<String, IntegrationSystemType> serviceTypeResolver,
            UnaryOperator<String> schemaNormalizer
    ) {
        try {
            File archiveDirectory = systemFile.getParentFile();
            JsonNode originalSystemNode = yamlMapper.readTree(systemFile);
            String migratedYaml = migrateToCurrentFileVersion(Files.readString(systemFile.toPath()), systemFile.getName());
            IntegrationSystemType serviceType = serviceTypeResolver.apply(originalSystemNode.path(ServiceDocument.SCHEMA).textValue());
            IntegrationSystemDto dto = readSystemDto(migratedYaml, serviceType);

            ImportSystemImpl model = (ImportSystemImpl) toModel(dto);

            if (hasEmbeddedGroups(dto)) {
                ObjectNode migratedSystemNode = (ObjectNode) yamlMapper.readTree(migratedYaml);
                model.setSpecificationGroups(readLegacyGroups(
                        model, dto, migratedSystemNode, migrationsOf(originalSystemNode, systemFile.getName()), archiveDirectory));
            } else {
                model.setSpecificationGroups(readSeparateGroupsAndModels(
                        systemFile, (ObjectNode) originalSystemNode, migrationsOf(originalSystemNode, systemFile.getName()), schemaNormalizer));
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
     * system-level fields and any embedded groups. The reader supplies separate groups and source text.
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

            ImportSpecificationGroup group = SystemImportModelMapper.toModel(groupDto);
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
        ImportSystemModel systemModel;
        try {
            ObjectNode document = migrate(prepareSystemModelNode(systemModelNode, groupId), migrations);
            systemModel = buildVersion(document, null, archiveDirectory, new HashMap<>());
        } catch (IOException | MigrationException e) {
            throw new IllegalArgumentException("Cannot read version in group " + groupId, e);
        }
        groups.stream()
                .filter(group -> Objects.equals(group.getId(), systemModel.getParentId()))
                .findFirst()
                .ifPresent(group -> group.getSystemModels().add(systemModel));
    }

    /**
     * Normalizes an inline version with its owning group as the parent and its fields under
     * {@code content}, including operations and specification sources stored outside that field
     * in the oldest layout.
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
            File systemFile, ObjectNode systemNode, String migrations, UnaryOperator<String> schemaNormalizer)
            throws IOException, MigrationException {
        ServiceDocuments documents = readServiceDocuments(systemFile, systemNode, migrations, schemaNormalizer, true);
        V103ServiceFileMigration.readOwners(documents);
        V103ServiceFileMigration.validateApiTypes(documents);
        Map<String, ImportSpecificationGroup> groups = new LinkedHashMap<>();
        String systemId = systemNode.path(ID).textValue();
        for (ObjectNode group : documents.groups()) {
            SpecificationGroupDto dto = yamlMapper.treeToValue(group, SpecificationGroupDto.class);
            ImportSpecificationGroup model = SystemImportModelMapper.toModel(dto);
            if (Objects.equals(model.getParentId(), systemId)) {
                groups.put(model.getId(), model);
            }
        }

        String serviceProtocol = systemNode.path(CONTENT).path("protocol").asText(systemNode.path("protocol").textValue());
        for (ObjectNode version : documents.versions()) {
            ImportSpecificationGroup group = groups.get(version.path(CONTENT).path(PARENT_ID).textValue());
            if (group != null) {
                group.getSystemModels().add(buildVersion(version, serviceProtocol, systemFile.getParentFile(), documents.resources()));
            }
        }
        return new ArrayList<>(groups.values());
    }

    public Map<String, String> readApiOwners(File systemFile, String systemId) {
        return readApiOwners(systemFile, systemId, UnaryOperator.identity());
    }

    public Map<String, String> readApiOwners(File systemFile, String systemId, UnaryOperator<String> schemaNormalizer) {
        try {
            ObjectNode service = readObjectNode(systemFile);
            return V103ServiceFileMigration.readApiOwners(
                    readServiceDocuments(systemFile, service, migrationsOf(service, systemFile.getName()), schemaNormalizer, false));
        } catch (IOException | MigrationException e) {
            throw new UnreadableServiceDocumentException("Cannot read service " + systemId + " from "
                    + systemFile.getName() + ". " + (e instanceof MigrationException
                            ? e.getMessage() : "Correct the file and retry."), e);
        }
    }

    public static final class UnreadableServiceDocumentException extends ApiOwnershipException {
        public UnreadableServiceDocumentException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private ServiceDocuments readServiceDocuments(
            File systemFile, ObjectNode service, String migrations, UnaryOperator<String> schemaNormalizer, boolean validateContent)
            throws IOException, MigrationException {
        List<ObjectNode> groups = new ArrayList<>();
        List<ObjectNode> versions = new ArrayList<>();
        for (SiblingDocument file : readSiblingDocuments(systemFile, schemaNormalizer)) {
            ObjectNode document = file.document();
            if (file.kind() == DocumentKind.MODEL || file.kind() == DocumentKind.API) {
                if (file.kind() == DocumentKind.API) {
                    if (validateContent) {
                        V103ServiceFileMigration.validateApiContentFields(document.path(CONTENT), file.name());
                    }
                    document.put(ServiceDocument.SCHEMA, ServiceDocument.schema(ServiceDocument.API));
                }
                versions.add(migrate(document, migrations));
            } else {
                groups.add(migrate(document, migrations));
            }
        }
        return new ServiceDocuments(service, groups, versions, new HashMap<>());
    }

    private ImportSystemModel buildVersion(
            ObjectNode document, String serviceProtocol, File archiveDirectory, Map<String, String> resources)
            throws IOException {
        boolean api = ServiceDocument.hasSchema(document, ServiceDocument.API);
        List<ImportSpecificationSource> sources = api
                ? V103ServiceFileMigration.readApi(document, serviceProtocol,
                        path -> resources.computeIfAbsent(path, key -> readApiResourceSource(key, archiveDirectory)))
                : List.of();
        JsonNode content = document.path(CONTENT);
        if (api && "graphql".equals(content.path(SPECIFICATION_TYPE).textValue())) {
            deriveGraphqlPaths(content.path(OPERATIONS_FIELD), sources);
        }
        SystemModelDto dto = yamlMapper.treeToValue(document, SystemModelDto.class);
        if (api) {
            dto.setName(StringUtils.defaultIfBlank(dto.getName(), dto.getContent().getVersion()));
            dto.getContent().setVersion(StringUtils.defaultIfBlank(dto.getContent().getVersion(), dto.getName()));
        }
        ImportSystemModelImpl model = (ImportSystemModelImpl) SystemImportModelMapper.toModel(dto);
        model.setApi(api);
        if (api) {
            model.setSpecificationSources(sources);
        } else {
            readSpecificationSources(model.getSpecificationSources(), archiveDirectory);
        }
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
            graphqlParser.parseStoredSpecification(parserSources).getOperations().forEach(operation ->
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

    private void readSpecificationSources(List<ImportSpecificationSource> sources, File archiveDirectory) {
        for (ImportSpecificationSource source : sources) {
            ((ImportSpecificationSourceImpl) source).setSource(readSpecificationSource(source, archiveDirectory));
        }
    }

    private ObjectNode migrate(ObjectNode node, String migrations) throws MigrationException {
        List<ImportFileMigration> applicableMigrations = serviceImportFileMigrations.stream()
                .map(ImportFileMigration.class::cast).toList();
        if (node.path(CONTENT) instanceof ObjectNode content) {
            if (migrations != null) {
                content.put("migrations", migrations);
                var versions = versionsGetterService.getVersions(node);
                if (versions.isPresent() && !versions.get().contains(101)
                        && applicableMigrations.stream().anyMatch(migration -> migration.getVersion() == 101)) {
                    List<Integer> present = new ArrayList<>(versions.get());
                    present.add(101);
                    content.put("migrations", present.toString());
                }
            }
        } else {
            node.put("migrations", migrations == null ? "[]" : migrations);
        }
        return fileMigrationService.migrate(node, applicableMigrations);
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
        return readSpecificationSource(extractSpecSourceFileName(source), source.getName(), archiveDirectory);
    }

    private String readSpecificationSource(String fileName, String sourceName, File archiveDirectory) {
        Path directory = archiveDirectory.toPath().toAbsolutePath().normalize();
        Path sourcePath = directory.resolve(fileName).normalize();
        if (!sourcePath.startsWith(directory)) {
            throw new IllegalArgumentException("Specification source is outside the service directory: " + fileName);
        }
        if (!Files.exists(sourcePath) && !fileName.startsWith(RESOURCES_FOLDER_PREFIX)) {
            sourcePath = directory.resolve(RESOURCES_FOLDER_PREFIX + fileName).normalize();
        }
        return readSourceFile(sourcePath, fileName, sourceName);
    }

    private String readApiResourceSource(String fileName, File archiveDirectory) {
        String normalized = fileName.replace('\\', '/');
        String resourceRelative = normalized.startsWith(ARCHIVE_RESOURCES_PREFIX)
                ? normalized.substring(ARCHIVE_RESOURCES_PREFIX.length())
                : normalized;
        Path resourcesDir = archiveDirectory.toPath().toAbsolutePath().normalize().resolve("resources").normalize();
        Path sourcePath = resourcesDir.resolve(resourceRelative).normalize();
        if (!sourcePath.startsWith(resourcesDir)) {
            throw new IllegalArgumentException("Specification source is outside the service resources directory: " + fileName);
        }
        return readSourceFile(sourcePath, fileName, fileName);
    }

    private String readSourceFile(Path sourcePath, String fileName, String sourceName) {
        if (!Files.exists(sourcePath)) {
            log.warn("Specification source file not found: {}", fileName);
            return null;
        }
        try {
            if (XmlSourceEncoding.isXmlFile(fileName) || XmlSourceEncoding.isXmlFile(sourceName)) {
                byte[] bytes = Files.readAllBytes(sourcePath);
                try {
                    return XmlSourceEncoding.fromBytes(bytes);
                } catch (IOException e) {
                    throw new SpecificationParserException("Cannot decode XML source '" + fileName
                            + "'. Save it in its declared encoding, then import the project again.", e);
                }
            }
            return Files.readString(sourcePath);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read specification source '" + fileName + "'", e);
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

    private record SiblingDocument(ObjectNode document, DocumentKind kind, String name) { }

    private List<SiblingDocument> readSiblingDocuments(File systemFile, UnaryOperator<String> schemaNormalizer)
            throws IOException {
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

            String yaml;
            ObjectNode document;
            try {
                yaml = Files.readString(file.toPath());
                if (!(yamlMapper.readTree(yaml) instanceof ObjectNode parsed)) {
                    throw new UnreadableServiceDocumentException("API document " + name + " must contain a YAML object. Correct the file and retry.", null);
                }
                document = parsed;
            } catch (JsonProcessingException e) {
                var location = e.getLocation();
                String line = location != null && location.getLineNr() > 0 ? " at line " + location.getLineNr() : "";
                throw new UnreadableServiceDocumentException("API document " + name + " contains invalid YAML" + line + ". Correct the file and retry.", e);
            } catch (IOException e) {
                throw new UnreadableServiceDocumentException("Cannot read API document " + name + ". Restore the file and retry.", e);
            }
            String rawSchema = document.path(ServiceDocument.SCHEMA).textValue();
            if (rawSchema != null) {
                String canonical = schemaNormalizer.apply(rawSchema);
                if (canonical != null && !canonical.equals(rawSchema)) {
                    document.put(ServiceDocument.SCHEMA, canonical);
                }
            }
            DocumentKind effective = Stream.of(DocumentKind.values())
                    .filter(kind -> ServiceDocument.hasSchema(document, kind.schema))
                    .findFirst().orElse(null);
            if (effective == null) {
                String id = document.path(ID).textValue();
                boolean legacyName = legacy != null && (typed == null || !document.has(CONTENT)
                        || id != null && name.substring(0, name.lastIndexOf('.')).equals(legacy.legacyPrefix + id));
                effective = legacyName ? legacy : typed;
            }
            try {
                preserveVersionSpelling(yaml, document, effective);
            } catch (IOException e) {
                throw new UnreadableServiceDocumentException("Cannot read API fields in " + name + ": " + e.getMessage(), e);
            }
            documents.add(new SiblingDocument(document, effective, name));
        }
        return documents;
    }

    private ObjectNode readObjectNode(File file) throws IOException {
        JsonNode node = yamlMapper.readTree(file);
        if (!(node instanceof ObjectNode)) {
            throw new UnreadableServiceDocumentException("Service document " + file.getName()
                    + " must contain a YAML object. Correct the file and retry.", null);
        }
        return (ObjectNode) node;
    }

    private void preserveVersionSpelling(String yaml, ObjectNode document, DocumentKind kind) throws IOException {
        // After tree binding, an unquoted version such as 1.10 would be read as 1.1.
        if ((kind == DocumentKind.API || kind == DocumentKind.MODEL) && document.path(CONTENT) instanceof ObjectNode content) {
            SystemModelDto dto = yamlMapper.readValue(yaml, SystemModelDto.class);
            document.put("name", dto.getName());
            content.put("version", dto.getContent().getVersion());
        } else if (kind == DocumentKind.GROUP || kind == DocumentKind.API_GROUP) {
            document.put("name", yamlMapper.readValue(yaml, SpecificationGroupDto.class).getName());
        }
    }

    private String migrateToCurrentFileVersion(String systemYaml, String fileName) throws IOException, MigrationException {
        ObjectNode service = (ObjectNode) yamlMapper.readTree(systemYaml);
        String migrations = migrationsOf(service, fileName);
        return yamlMapper.writeValueAsString(migrate(service, migrations));
    }

    /**
     * Returns the service document's migration versions, excluding V103, or {@code null} when it declares none.
     */
    private String migrationsOf(JsonNode systemNode, String fileName) throws MigrationException {
        try {
            return versionsGetterService.getVersions(systemNode)
                    .map(versions -> versions.stream().filter(version -> version != V103ServiceFileMigration.VERSION)
                            .sorted().toList().toString())
                    .orElse(null);
        } catch (NumberFormatException e) {
            throw new MigrationException("Cannot read migration metadata in " + fileName
                    + ". Correct content.migrations and retry the import.", e);
        }
    }
}
