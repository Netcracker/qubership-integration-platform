package org.qubership.integration.platform.io.readers.system;

import org.apache.commons.io.FilenameUtils;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.io.File;
import java.util.List;

import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.*;

public final class ServiceFileUtil {
    private static final List<String> NON_SERVICE_DOCUMENT_PREFIXES = List.of(
            SPECIFICATION_GROUP_FILE_PREFIX,
            SPECIFICATION_FILE_PREFIX,
            CONTEXT_SERVICE_YAML_NAME_PREFIX,
            MCP_SERVICE_YAML_NAME_PREFIX,
            CHAIN_YAML_NAME_PREFIX
    );
    private static final List<String> NON_SERVICE_DOCUMENT_KINDS = List.of(
            API_GROUP_FILE_POSTFIX,
            API_FILE_POSTFIX,
            SPECIFICATION_GROUP_FILE_POSTFIX,
            SPECIFICATION_FILE_POSTFIX,
            CONTEXT_SERVICE_YAML_NAME_POSTFIX,
            MCP_SERVICE_YAML_NAME_POSTFIX,
            CHAIN_YAML_NAME_POSTFIX
    );

    private static final YAMLMapper SERVICE_FILE_MAPPER = new YAMLMapper();

    private ServiceFileUtil() {}

    public static boolean isIntegrationSystemFile(File file) {
        return isIntegrationSystemFile(file.getName()) || isLegacyIntegrationSystemFile(file);
    }

    public static boolean isIntegrationSystemFile(String fileName) {
        String normalized = fileName.replace('\\', '/');
        int lastSlash = normalized.lastIndexOf('/');
        if (lastSlash >= 0) {
            String dirPath = "/" + normalized.substring(0, lastSlash) + "/";
            if (dirPath.contains("/resources/")) {
                return false;
            }
            normalized = normalized.substring(lastSlash + 1);
        }
        if (!normalized.endsWith(".yaml") && !normalized.endsWith(".yml")) {
            return false;
        }
        if (hasDocumentKind(normalized, SERVICE_YAML_NAME_POSTFIX)) {
            return true;
        }
        for (String kind : NON_SERVICE_DOCUMENT_KINDS) {
            if (hasDocumentKind(normalized, kind)) {
                return false;
            }
        }
        for (String prefix : NON_SERVICE_DOCUMENT_PREFIXES) {
            if (normalized.startsWith(prefix)) {
                return false;
            }
        }
        String stem = FilenameUtils.removeExtension(normalized);
        return normalized.startsWith(SERVICE_YAML_NAME_PREFIX)
                || stem.substring(0, stem.lastIndexOf('.') + 1).endsWith(SERVICE_YAML_NAME_POSTFIX);
    }

    public static boolean isLegacyIntegrationSystemFile(File file) {
        String name = file.getName();
        if (!(name.endsWith(".yaml") || name.endsWith(".yml")) || !name.startsWith(SERVICE_YAML_NAME_PREFIX)) {
            return false;
        }
        String id = FilenameUtils.removeExtension(name).substring(SERVICE_YAML_NAME_PREFIX.length());
        if (!hasDocumentKind(name, SERVICE_YAML_NAME_POSTFIX)
                && NON_SERVICE_DOCUMENT_KINDS.stream().noneMatch(kind -> hasDocumentKind(name, kind))) {
            return true;
        }
        String declaredId = readDeclaredServiceId(file);
        if (declaredId != null) {
            return id.equals(declaredId) || id.equals(archiveNameForId(declaredId));
        }
        return file.getParentFile() != null && id.equals(file.getParentFile().getName());
    }

    public static String readDeclaredServiceId(File file) {
        try {
            JsonNode document = SERVICE_FILE_MAPPER.readTree(file);
            String id = document == null ? null : document.path("id").stringValue(null);
            return id == null || id.isEmpty() ? null : id;
        } catch (JacksonException e) {
            return null;
        }
    }

    private static boolean hasDocumentKind(String fileName, String kind) {
        return fileName.endsWith(kind + EXPORT_FILE_APP_NAME + ".yaml")
                || fileName.endsWith(kind + EXPORT_FILE_APP_NAME + ".yml")
                || fileName.endsWith(kind + "qip.yaml")
                || fileName.endsWith(kind + "qip.yml")
                || fileName.endsWith(kind + "yaml")
                || fileName.endsWith(kind + "yml");
    }

    public static String generateMainSystemFileExportName(String id, boolean isLegacyExport) {
        return isLegacyExport
                ? SERVICE_YAML_NAME_PREFIX + id + "." + YAML_EXTENSION
                : cipFileName(archiveNameForId(id), SERVICE_YAML_NAME_POSTFIX);
    }

    public static String generateApiFileExportName(String id) {
        return cipFileName(archiveNameForId(id), API_FILE_POSTFIX);
    }

    public static String generateApiGroupFileExportName(String id) {
        return cipFileName(archiveNameForId(id), API_GROUP_FILE_POSTFIX);
    }

    public static String generateSpecificationFileExportName(String id, boolean isLegacyExport) {
        String name = archiveNameForId(id);
        return isLegacyExport
                ? SPECIFICATION_FILE_PREFIX + name + "." + YAML_EXTENSION
                : cipFileName(name, SPECIFICATION_FILE_POSTFIX);
    }

    public static String generateSpecificationGroupFileExportName(String id, boolean isLegacyExport) {
        String name = archiveNameForId(id);
        return isLegacyExport
                ? SPECIFICATION_GROUP_FILE_PREFIX + name + "." + YAML_EXTENSION
                : cipFileName(name, SPECIFICATION_GROUP_FILE_POSTFIX);
    }

    public static String archiveNameForId(String id) {
        if (id.isEmpty()) {
            throw new IllegalArgumentException("A service archive document must have a nonempty ID");
        }
        StringBuilder name = new StringBuilder(id.length());
        for (int i = 0; i < id.length(); i++) {
            char character = id.charAt(i);
            if ("%/\\:*?\"<>|".indexOf(character) >= 0 || character < 32
                    || i == id.length() - 1 && (character == '.' || character == ' ')) {
                name.append('%').append(String.format("%02X", (int) character));
            } else {
                name.append(character);
            }
        }
        return name.toString();
    }

    public static String sourceEntryName(String path, boolean legacy) {
        return legacy || path.startsWith(RESOURCES_FOLDER_PREFIX) ? path : RESOURCES_FOLDER_PREFIX + path;
    }

    private static String cipFileName(String id, String kind) {
        return id + kind + EXPORT_FILE_APP_NAME + "." + YAML_EXTENSION;
    }
}
