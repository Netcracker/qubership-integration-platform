package org.qubership.integration.platform.io.readers.migrations.system;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import org.apache.commons.lang3.StringUtils;
import org.qubership.integration.platform.io.model.exportimport.system.IntegrationSystemType;
import org.qubership.integration.platform.io.model.exportimport.system.ServiceDocument;
import org.qubership.integration.platform.io.readers.system.ApiOwnershipException;
import org.qubership.integration.platform.io.readers.system.ServiceDocumentValidator;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.SpecificationSource;
import org.qubership.integration.platform.parsers.impl.GraphqlSources;
import org.qubership.integration.platform.parsers.impl.ProtobufSpecificationParser;
import org.qubership.integration.platform.parsers.impl.ProtobufSpecificationParser.SourceMetadata;
import org.qubership.integration.platform.parsers.impl.SwaggerSpecificationParser;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.CONTENT;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.ID;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.PARENT_ID;
import static org.qubership.integration.platform.io.model.exportimport.system.ServiceDocument.*;

public final class V103ServiceFileMigration {
    public static final int VERSION = 103;
    static final String MIGRATIONS = "migrations";
    static final String SERVICE_TYPE = "integrationSystemType";
    static final String SOURCES = "specificationSources";
    private static final String OPERATIONS = "operations";
    public static final String RETRY_IN_LEGACY_FORMAT =
            "Set CIP_EXPORT_LEGACY_FORMAT=true on Runtime Catalog, restart it, and retry the export.";

    private final YAMLMapper yamlMapper;

    public V103ServiceFileMigration(YAMLMapper yamlMapper) {
        this.yamlMapper = yamlMapper;
    }

    public void migrate(ServiceDocuments documents) {
        ObjectNode service = documents.service();
        ObjectNode serviceContent = content(service);
        String protocol = serviceContent.path("protocol").textValue();
        String type = ServiceDocumentValidator.serviceSpecificationType(service);
        Map<String, ObjectNode> groups = new LinkedHashMap<>();
        for (ObjectNode group : documents.groups()) {
            group.put(SCHEMA, schema(API_GROUP));
            content(group).putArray(APIS);
            groups.put(group.path(ID).asText(), group);
        }
        Set<String> versionIds = new HashSet<>();
        for (ObjectNode version : documents.versions()) {
            String id = version.path(ID).asText();
            ObjectNode group = groups.get(content(version).path(PARENT_ID).asText());
            if (group == null || !versionIds.add(id)) {
                throw new ApiOwnershipException("API " + id + " must have exactly one group in service " + service.path(ID).asText());
            }
            if (type == null) {
                throw formatException(documents, group, id, "Unsupported service protocol " + protocol);
            }
            toApiDocument(documents, group, version, type);
            ((ArrayNode) content(group).get(APIS)).add(id);
        }

        String serviceType = serviceContent.path(SERVICE_TYPE).asText(IntegrationSystemType.EXTERNAL.name());
        service.put(SCHEMA, schema(serviceKind(IntegrationSystemType.valueOf(serviceType))));
        serviceContent.remove(SERVICE_TYPE);
        String previousMigrations = serviceContent.path(MIGRATIONS).asText("[]");
        String prefix = previousMigrations.substring(0, previousMigrations.length() - 1);
        serviceContent.put(MIGRATIONS, prefix + ("[".equals(prefix) ? "" : ", ") + VERSION + "]");
    }

    private void toApiDocument(ServiceDocuments documents, ObjectNode group, ObjectNode version, String type) {
        ObjectNode content = content(version);
        String id = version.path(ID).asText();
        List<SpecificationSource> sources = new ArrayList<>();
        ArrayNode specifications = content.putArray(SPECIFICATIONS);
        JsonNode sourceDocuments = content.path(SOURCES);
        boolean rootMayDefault = sourceDocuments.size() == 1 || List.of("openapi", "graphql").contains(type);
        long explicitRoots = sourceDocuments.valueStream().filter(source -> source.path("mainSource").asBoolean()).count();
        if (List.of("wsdl", "asyncapi").contains(type) && explicitRoots > 1) {
            throw formatException(documents, group, id, "Cannot identify one " + ServiceDocumentValidator.rootFormat(type) + " root among multiple main sources");
        }
        boolean useFirstSource = rootMayDefault && explicitRoots == 0;
        boolean hasRoot = false;
        for (JsonNode source : sourceDocuments) {
            String path = source.path("fileName").textValue();
            String text = documents.resources().get(path);
            if (text == null) {
                throw formatException(documents, group, id, "Missing source file " + path);
            }
            boolean root = source.path("mainSource").asBoolean() || useFirstSource && specifications.isEmpty();
            sources.add(new SpecificationSource(source.path("name").asText(), text, root));
            ObjectNode resource = specifications.addObject();
            resource.set(ID, source.get(ID));
            resource.set("name", source.get("name"));
            resource.put("filePath", path);
            resource.put("isRoot", root);
            hasRoot |= root;
            if (source.hasNonNull("sourceHash")) {
                resource.set("sourceHash", source.get("sourceHash"));
            }
        }
        Map<String, JsonNode> parsedSources = new HashMap<>();
        if (explicitRoots > 1 && List.of("openapi", "graphql").contains(type)) {
            String root;
            try {
                root = "graphql".equals(type) ? GraphqlSources.selectUploadRoot(sources)
                        : SwaggerSpecificationParser.selectUploadRoot(sources.stream()
                                .map(source -> new SpecificationSource(source.getName(), source.getSource(),
                                        source.isMainSource() && isOpenApiDefinition(parsedSources.computeIfAbsent(
                                                source.getName(), name -> parseSource(source.getSource())))))
                                .toList());
                if ("openapi".equals(type) && !isOpenApiDefinition(parsedSources.get(root))) {
                    throw new SpecificationParserException("No OpenAPI definition found");
                }
            } catch (SpecificationParserException | IllegalArgumentException e) {
                throw formatException(documents, group, id,
                        "Cannot identify one " + ServiceDocumentValidator.rootFormat(type) + " root among multiple main sources");
            }
            for (int index = 0; index < sources.size(); index++) {
                SpecificationSource source = sources.get(index);
                boolean selected = root.equals(source.getName());
                sources.set(index, new SpecificationSource(source.getName(), source.getSource(), selected));
                ((ObjectNode) specifications.get(index)).put("isRoot", selected);
            }
        }
        JsonNode operations = content.path(OPERATIONS);
        SourceMetadata metadata = "protobuf".equals(type) && (!hasRoot || !operations.isEmpty())
                ? ProtobufSpecificationParser.readSourceMetadata(sources) : SourceMetadata.EMPTY;
        if (!hasRoot && "protobuf".equals(type)) {
            String root = metadata.root();
            for (int index = 0; index < sources.size(); index++) {
                if (sources.get(index).getName().equals(root)) {
                    ((ObjectNode) specifications.get(index)).put("isRoot", true);
                    hasRoot = true;
                    break;
                }
            }
        }
        if (!hasRoot) {
            throw formatException(documents, group, id, "Missing root specification source");
        }
        content.remove(List.of(PARENT_ID, SOURCES));
        version.put(SCHEMA, schema(API));
        content.put(SPECIFICATION_TYPE, type);
        String sourceVersion = specificationVersion(type, sources, parsedSources);
        if (sourceVersion != null) {
            content.put(SPECIFICATION_VERSION, sourceVersion);
        }

        for (JsonNode operation : operations) {
            ServiceDocument.writeApiOperation((ObjectNode) operation, type, metadata.packages());
            if ("wsdl".equals(type) && StringUtils.isBlank(operation.path("binding").textValue())) {
                throw formatException(documents, group, id,
                        "Cannot determine a unique WSDL binding for operation " + operation.path(ID).asText());
            }
        }
        if ("asyncapi".equals(type)) {
            String serviceProtocol = documents.service().path(CONTENT).path("protocol")
                    .asText(documents.service().path("protocol").textValue());
            try {
                String asyncVersion = ServiceDocumentValidator.validateAsyncApi(id, serviceProtocol, operations, sources);
                if (asyncVersion != null) {
                    content.put(SPECIFICATION_VERSION, asyncVersion);
                }
            } catch (ApiOwnershipException | SpecificationParserException e) {
                String message = e.getMessage();
                if (message != null && message.endsWith(".")) {
                    message = message.substring(0, message.length() - 1);
                }
                throw formatException(documents, group, id, message);
            }
        }
    }

    private static ServiceFormatException formatException(ServiceDocuments documents, ObjectNode group, String versionId, String reason) {
        return new ServiceFormatException(documents.service().path(ID).asText(), group.path(ID).asText(), versionId, reason,
                RETRY_IN_LEGACY_FORMAT);
    }

    private static boolean isOpenApiDefinition(JsonNode document) {
        return document != null && (document.hasNonNull("openapi") || document.hasNonNull("swagger"));
    }

    private JsonNode parseSource(String source) {
        try {
            return yamlMapper.readTree(source);
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    private String specificationVersion(String type, List<SpecificationSource> sources, Map<String, JsonNode> parsedSources) {
        if (!"openapi".equals(type)) {
            return null;
        }
        SpecificationSource root = sources.stream().filter(SpecificationSource::isMainSource).findFirst().orElseThrow();
        JsonNode source = parsedSources.computeIfAbsent(root.getName(), name -> parseSource(root.getSource()));
        return source == null ? null : source.path(type).asText(source.path("swagger").asText(null));
    }
}
