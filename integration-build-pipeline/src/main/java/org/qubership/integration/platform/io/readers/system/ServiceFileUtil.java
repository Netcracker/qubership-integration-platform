package org.qubership.integration.platform.io.readers.system;

import org.qubership.integration.platform.io.model.exportimport.system.ServiceDocument;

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

    private ServiceFileUtil() {}

    public static boolean isIntegrationSystemFile(String fileName) {
        if (!fileName.endsWith(".yaml") && !fileName.endsWith(".yml")) {
            return false;
        }
        for (String prefix : NON_SERVICE_DOCUMENT_PREFIXES) {
            if (fileName.startsWith(prefix)) {
                return false;
            }
        }
        for (String kind : NON_SERVICE_DOCUMENT_KINDS) {
            if (hasDocumentKind(fileName, kind)) {
                return false;
            }
        }
        return hasDocumentKind(fileName, SERVICE_YAML_NAME_POSTFIX)
                || fileName.startsWith(SERVICE_YAML_NAME_PREFIX);
    }

    private static boolean hasDocumentKind(String fileName, String kind) {
        return ServiceDocument.fileKindStart(fileName, kind) >= 0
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
