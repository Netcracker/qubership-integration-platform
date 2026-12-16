package org.qubership.integration.platform.io.readers.system;

import com.fasterxml.jackson.core.JsonLocation;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.qubership.integration.platform.chain.model.ImportSpecificationSource;
import org.qubership.integration.platform.io.model.exportimport.system.ServiceDocument;
import org.qubership.integration.platform.io.model.exportimport.system.SpecificationGroupDto;
import org.qubership.integration.platform.io.model.exportimport.system.SystemModelDto;
import org.qubership.integration.platform.io.readers.system.IntegrationSystemReader.UnreadableServiceDocumentException;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.util.XmlSourceEncoding;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.API_FILE_POSTFIX;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.API_GROUP_FILE_POSTFIX;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.ARCHIVE_RESOURCES_PREFIX;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.CONTENT;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.ID;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.RESOURCES_FOLDER_PREFIX;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.SPECIFICATION_FILE_POSTFIX;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.SPECIFICATION_FILE_PREFIX;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.SPECIFICATION_GROUP_FILE_POSTFIX;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.SPECIFICATION_GROUP_FILE_PREFIX;

@Slf4j
final class ServiceArchiveReader {
    private static final String SOURCE_PREFIX = "source-";
    private static final String EXPECTED_OBJECT = "%s document %s must contain a YAML object. Correct the file and retry.";
    private static final String INVALID_API_YAML = "API document %s contains invalid YAML%s. Correct the file and retry.";
    private static final String UNREADABLE_API = "Cannot read API document %s. Restore the file and retry.";
    private static final String OUTSIDE_DIRECTORY = "Specification source is outside the %s directory: %s";
    private static final String INVALID_XML_ENCODING =
            "Cannot decode XML source '%s'. Save it in its declared encoding, then import the project again.";

    private final YAMLMapper yamlMapper;

    ServiceArchiveReader(YAMLMapper yamlMapper) {
        this.yamlMapper = yamlMapper;
    }

    /**
     * Reads a specification source from the archive directory, or returns {@code null} when
     * the file is missing. Falls back to the resources subfolder when the recorded file name does
     * not resolve directly, matching how the sources are laid out on export.
     *
     * <p>Older archives omit the file name, so the lookup falls back to the source's name and then
     * its id.
     */
    String readSpecificationSource(ImportSpecificationSource source, File archiveDirectory) {
        return readSpecificationSource(extractSpecSourceFileName(source), source.getName(), archiveDirectory);
    }

    private String readSpecificationSource(String fileName, String sourceName, File archiveDirectory) {
        Path directory = archiveDirectory.toPath().toAbsolutePath().normalize();
        Path sourcePath = directory.resolve(fileName).normalize();
        if (!sourcePath.startsWith(directory)) {
            throw new IllegalArgumentException(OUTSIDE_DIRECTORY.formatted("service", fileName));
        }
        if (!Files.exists(sourcePath) && !fileName.startsWith(RESOURCES_FOLDER_PREFIX)) {
            sourcePath = directory.resolve(RESOURCES_FOLDER_PREFIX + fileName).normalize();
        }
        return readSourceFile(sourcePath, fileName, sourceName);
    }

    String readApiResourceSource(String fileName, File archiveDirectory) {
        String normalized = fileName.replace('\\', '/');
        String resourceRelative = normalized.startsWith(ARCHIVE_RESOURCES_PREFIX)
                ? normalized.substring(ARCHIVE_RESOURCES_PREFIX.length())
                : normalized;
        Path resourcesDir = archiveDirectory.toPath().toAbsolutePath().normalize().resolve("resources").normalize();
        Path sourcePath = resourcesDir.resolve(resourceRelative).normalize();
        if (!sourcePath.startsWith(resourcesDir)) {
            throw new IllegalArgumentException(OUTSIDE_DIRECTORY.formatted("service resources", fileName));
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
                    throw new SpecificationParserException(INVALID_XML_ENCODING.formatted(fileName), e);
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

    enum DocumentKind {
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

    record SiblingDocument(ObjectNode document, DocumentKind kind, String name) { }

    List<SiblingDocument> readSiblingDocuments(File systemFile, UnaryOperator<String> schemaNormalizer)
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
                    throw new UnreadableServiceDocumentException(EXPECTED_OBJECT.formatted("API", name), null);
                }
                document = parsed;
            } catch (JsonProcessingException e) {
                JsonLocation location = e.getLocation();
                String line = location != null && location.getLineNr() > 0 ? " at line " + location.getLineNr() : "";
                throw new UnreadableServiceDocumentException(INVALID_API_YAML.formatted(name, line), e);
            } catch (IOException e) {
                throw new UnreadableServiceDocumentException(UNREADABLE_API.formatted(name), e);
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

    ObjectNode readObjectNode(File file) throws IOException {
        JsonNode node = yamlMapper.readTree(file);
        if (!(node instanceof ObjectNode)) {
            throw new UnreadableServiceDocumentException(EXPECTED_OBJECT.formatted("Service", file.getName()), null);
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
}
