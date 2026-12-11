package org.qubership.integration.platform.io.readers.migrations.system;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import io.swagger.v3.parser.util.DeserializationUtils;
import org.apache.commons.lang3.StringUtils;
import org.qubership.integration.platform.chain.impl.ImportSpecificationSourceImpl;
import org.qubership.integration.platform.chain.model.ImportSpecificationSource;
import org.qubership.integration.platform.io.model.exportimport.system.IntegrationSystemType;
import org.qubership.integration.platform.io.model.exportimport.system.OperationProtocol;
import org.qubership.integration.platform.io.model.exportimport.system.ServiceDocument;
import org.qubership.integration.platform.io.model.exportimport.system.SpecificationSourceDto;
import org.qubership.integration.platform.io.readers.system.ApiOwnershipException;
import org.qubership.integration.platform.io.readers.system.SystemImportModelMapper;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.SpecificationSource;
import org.qubership.integration.platform.parsers.configuration.SaxParserFactoryConfiguration;
import org.qubership.integration.platform.parsers.impl.AsyncapiSpecificationParser;
import org.qubership.integration.platform.parsers.impl.GraphqlSpecificationParser;
import org.qubership.integration.platform.parsers.impl.ProtobufSpecificationParser;
import org.qubership.integration.platform.parsers.impl.ProtobufSpecificationParser.ServicePackages;
import org.qubership.integration.platform.parsers.impl.SwaggerSpecificationParser;
import org.qubership.integration.platform.parsers.impl.WsdlSpecificationParser;
import org.qubership.integration.platform.parsers.impl.WsdlSpecificationParser.MissingWsdlDependencyException;
import org.qubership.integration.platform.parsers.model.ParsedOperation;
import org.qubership.integration.platform.parsers.resolvers.wsdl.WsdlVersionParser;
import org.xml.sax.SAXException;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import javax.xml.parsers.ParserConfigurationException;

import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.ARCHIVE_RESOURCES_PREFIX;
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
    private static final Set<String> API_CONTENT_FIELDS = Set.of(
            "description", "createdWhen", "modifiedWhen", "createdBy", "modifiedBy", "deprecated", "version", "source",
            "labels", PARENT_ID, MIGRATIONS, SPECIFICATION_TYPE, SPECIFICATION_VERSION, SPECIFICATIONS, OPERATIONS);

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
        String type = serviceSpecificationType(service);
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

    public static Map<String, String> readApiOwners(ServiceDocuments documents) {
        return readOwners(documents, true);
    }

    public static Map<String, String> readOwners(ServiceDocuments documents) {
        return readOwners(documents, false);
    }

    private static Map<String, String> readOwners(ServiceDocuments documents, boolean skipMalformedContent) {
        String serviceId = documents.service().path(ID).asText();
        Map<String, String> groupServices = new HashMap<>();
        Map<String, String> owners = new LinkedHashMap<>();
        boolean hasMalformedGroup = false;
        for (ObjectNode group : documents.groups()) {
            String groupId = group.path(ID).asText();
            JsonNode groupContent = group.path(CONTENT);
            if (!groupContent.isObject()) {
                if (skipMalformedContent) {
                    hasMalformedGroup = true;
                    continue;
                }
                throw new IllegalArgumentException("API group " + groupId + " must define a content object.");
            }
            String parent = groupContent.path(PARENT_ID).textValue();
            if (groupServices.containsKey(groupId)) {
                throw new ApiOwnershipException("API group " + groupId + " has multiple files");
            }
            groupServices.put(groupId, parent);
            collectGroupApiOwners(owners, groupId, groupContent);
        }

        Set<String> versionIds = new HashSet<>();
        Set<String> skippedVersionIds = new HashSet<>();
        for (ObjectNode version : documents.versions()) {
            String id = version.path(ID).asText();
            if (!version.path(CONTENT).isObject()) {
                if (skipMalformedContent) {
                    skippedVersionIds.add(id);
                    continue;
                }
                throw new IllegalArgumentException("API document " + id + " must define a content object.");
            }
            String owner = owners.get(id);
            if (!versionIds.add(id)) {
                throw new ApiOwnershipException("API " + id + " has multiple files");
            }
            boolean api = hasSchema(version, API);
            ObjectNode versionContent = content(version);
            String parent = versionContent.path(PARENT_ID).textValue();
            if (!api && owner == null) {
                owner = parent;
            }
            if (owner == null || !groupServices.containsKey(owner)) {
                if (hasMalformedGroup) {
                    continue;
                }
                throw new ApiOwnershipException("API " + id + " has no group in service " + serviceId);
            }
            if (parent != null && !parent.equals(owner)) {
                throw new ApiOwnershipException("API " + id + " belongs to multiple groups " + List.of(owner, parent));
            }
            if (api && !Objects.equals(serviceId, groupServices.get(owner))) {
                throw new ApiOwnershipException("API " + id + " belongs to group " + owner
                        + " in service " + groupServices.get(owner) + ", outside service " + serviceId);
            }
            versionContent.put(PARENT_ID, owner);
        }
        owners.entrySet().removeIf(entry -> !Objects.equals(serviceId, groupServices.get(entry.getValue())));
        owners.forEach((id, groupId) -> {
            if (!versionIds.contains(id) && !skippedVersionIds.contains(id)) {
                throw new ApiOwnershipException("API group " + groupId + " references missing API " + id);
            }
        });
        return owners;
    }

    public static void collectGroupApiOwners(Map<String, String> owners, String groupId, JsonNode groupContent) {
        for (JsonNode api : groupContent.path(APIS)) {
            String id = api.asText();
            String previous = owners.putIfAbsent(id, groupId);
            if (previous != null && !previous.equals(groupId)) {
                throw new ApiOwnershipException("API " + id + " belongs to multiple groups " + List.of(previous, groupId));
            }
        }
    }

    public static void validateApiTypes(ServiceDocuments documents) {
        for (ObjectNode version : documents.versions()) {
            if (hasSchema(version, API)) {
                String expected = serviceSpecificationType(documents.service());
                String actual = content(version).path(SPECIFICATION_TYPE).textValue();
                if (expected == null || !expected.equals(actual)) {
                    String serviceId = documents.service().path(ID).asText();
                    throw new ApiOwnershipException("API " + version.path(ID).asText() + " uses " + actual
                            + " in service " + serviceId + " with protocol " + content(documents.service()).path("protocol").asText());
                }
                validateSingleRoot(version, actual);
            }
        }
    }

    private static void validateSingleRoot(ObjectNode version, String type) {
        JsonNode resources = content(version).path(SPECIFICATIONS);
        long rootCount = resources.valueStream().filter(resource -> resource.path("isRoot").asBoolean()).count();
        if (List.of("openapi", "wsdl", "graphql", "asyncapi").contains(type) && rootCount > 1) {
            throw new ApiOwnershipException("API " + version.path(ID).asText()
                    + " has multiple " + rootFormat(type) + " roots. Mark only one source as the root.");
        }
        if ("wsdl".equals(type) && rootCount == 0) {
            throw new ApiOwnershipException("API " + version.path(ID).asText()
                    + " has no WSDL root. Mark one source with isRoot: true.");
        }
        if ("asyncapi".equals(type) && rootCount == 0 && resources.size() > 1) {
            throw new ApiOwnershipException("API " + version.path(ID).asText()
                    + " has multiple AsyncAPI sources and no root. Mark one source with isRoot: true.");
        }
    }

    private static String rootFormat(String type) {
        return switch (type) {
            case "wsdl" -> "WSDL";
            case "graphql" -> "GraphQL";
            case "asyncapi" -> "AsyncAPI";
            default -> "OpenAPI";
        };
    }

    private static String serviceSpecificationType(ObjectNode service) {
        String protocol = service.path(CONTENT).path("protocol").asText(service.path("protocol").textValue());
        return specificationType(protocol == null ? null : OperationProtocol.valueOf(protocol));
    }

    public static List<ImportSpecificationSource> readApi(ObjectNode version, Function<String, String> readSource) {
        return readApi(version, null, readSource);
    }

    public static List<ImportSpecificationSource> readApi(
            ObjectNode version, String serviceProtocol, Function<String, String> readSource) {
        ObjectNode content = content(version);
        String id = version.path(ID).asText();
        validateApiContentFields(content, id);
        List<SpecificationSourceDto> sources = new ArrayList<>();
        int index = 0;
        for (JsonNode resource : content.path(SPECIFICATIONS)) {
            String path = resource.path("filePath").textValue();
            if (StringUtils.isBlank(path)) {
                throw new IllegalArgumentException("Missing filePath in API " + id);
            }
            String archivePath = path.replace('\\', '/');
            sources.add(SpecificationSourceDto.builder()
                    .id(resource.path(ID).asText(id + "-source-" + index))
                    .name(archivePath.startsWith(ARCHIVE_RESOURCES_PREFIX)
                            ? archivePath.substring(ARCHIVE_RESOURCES_PREFIX.length()) : archivePath)
                    .sourceHash(resource.path("sourceHash").textValue())
                    .fileName(path)
                    .mainSource(resource.path("isRoot").asBoolean(false))
                    .build());
            index++;
        }
        stripCommonSourceDirectory(sources);
        List<ImportSpecificationSource> apiSources = sources.stream().map(SystemImportModelMapper::toModel).toList();
        List<SpecificationSource> parserSources = new ArrayList<>();
        for (ImportSpecificationSource source : apiSources) {
            String text = readSource.apply(source.getFileName());
            ((ImportSpecificationSourceImpl) source).setSource(text);
            parserSources.add(new SpecificationSource(source.getName(), text, source.isMainSource()));
        }
        String type = content.path(SPECIFICATION_TYPE).textValue();
        JsonNode operations = content.path(OPERATIONS);
        if ("protobuf".equals(type) && apiSources.stream().noneMatch(ImportSpecificationSource::isMainSource)) {
            String root = ProtobufSpecificationParser.selectRootSourceName(parserSources);
            apiSources.stream().filter(source -> source.getName().equals(root))
                    .forEach(source -> ((ImportSpecificationSourceImpl) source).setMainSource(true));
        }
        if ("asyncapi".equals(type)) {
            validateAsyncApi(id, serviceProtocol, operations, parserSources);
        }
        if ("wsdl".equals(type) || "graphql".equals(type)) {
            validateOperationNames(id, type, operations);
        }
        ServicePackages packages = "protobuf".equals(type) && !operations.isEmpty()
                ? ProtobufSpecificationParser.readServicePackages(parserSources) : ServicePackages.EMPTY;
        for (JsonNode operation : operations) {
            ServiceDocument.readApiOperation((ObjectNode) operation, type, packages);
        }
        if ("wsdl".equals(type)) {
            validateWsdlLocators(id, operations, parserSources);
        }
        return apiSources;
    }

    public static void validateApiContentFields(JsonNode content, String documentName) {
        content.fieldNames().forEachRemaining(field -> {
            if (!API_CONTENT_FIELDS.contains(field) && !field.startsWith("x-")) {
                String recovery = switch (field) {
                    case "operation", "operationList" -> "Use \"content.operations\" for the operation list.";
                    case "specificationSources", "specificationList" -> "Use \"content.specifications\" for the source list.";
                    default -> "Remove the field or use a field defined by the API schema.";
                };
                throw new ApiOwnershipException("Unexpected field \"content." + field + "\" in \"" + documentName
                        + "\". " + recovery);
            }
        });
        if (content.has(OPERATIONS) && !content.path(OPERATIONS).isArray()) {
            throw new ApiOwnershipException("Field \"content.operations\" in \"" + documentName
                    + "\" must be a list of operations. Restore the list or use [] for a version without operations.");
        }
    }

    private static void validateOperationNames(String id, String type, JsonNode operations) {
        for (JsonNode operation : operations) {
            if (StringUtils.isBlank(operation.path("name").textValue())) {
                throw new ApiOwnershipException(
                        "API " + id + " " + rootFormat(type) + " operation " + operation.path(ID).asText()
                                + " must define a non-blank name.");
            }
        }
    }

    private static void validateWsdlLocators(String id, JsonNode operations, List<SpecificationSource> sources) {
        if (operations.isEmpty() || sources.stream().anyMatch(source -> source.getSource() == null)) {
            return;
        }
        Map<String, List<ParsedOperation>> locators;
        try {
            var factory = SaxParserFactoryConfiguration.createWsdlVersionSaxParserFactory();
            locators = new WsdlSpecificationParser(new WsdlVersionParser(factory)).readStoredOperationLocators(sources);
        } catch (SpecificationParserException e) {
            for (Throwable cause = e; cause != null; cause = cause.getCause()) {
                if (cause instanceof MissingWsdlDependencyException) {
                    return;
                }
            }
            throw new ApiOwnershipException("Cannot read WSDL sources for API \"" + id + "\". " + e.getMessage(), e);
        } catch (ParserConfigurationException | SAXException e) {
            throw new IllegalStateException("Cannot configure the WSDL version parser", e);
        }
        for (JsonNode operation : operations) {
            if (WsdlSpecificationParser.findUniqueBinding(
                    locators.getOrDefault(operation.path("name").asText(), List.of()), operation.path("specification")) == null) {
                throw new ApiOwnershipException("Operation " + operation.path(ID).asText()
                        + " in API \"" + id + "\" has no unique match in the WSDL sources. "
                        + "Check the operation name, binding, binding namespace, and protocol against the WSDL, then retry.");
            }
        }
    }

    private static void validateAsyncApi(
            String id, String serviceProtocol, JsonNode operations, List<SpecificationSource> sources) {
        SpecificationSource root = AsyncapiSpecificationParser.selectRoot(sources);
        if (root == null || root.getSource() == null) {
            return;
        }
        JsonNode document = DeserializationUtils.deserializeIntoTree(root.getSource(), root.getName());
        String declaredProtocol;
        try {
            declaredProtocol = AsyncapiSpecificationParser.resolveProtocol(document, serviceProtocol, root.getName());
        } catch (SpecificationParserException e) {
            throw new ApiOwnershipException("AsyncAPI API " + id + ": " + e.getMessage(), e);
        }
        String expectedTransport = AsyncapiSpecificationParser.canonicalTransport(serviceProtocol);
        String declaredTransport = AsyncapiSpecificationParser.canonicalTransport(declaredProtocol);
        if (expectedTransport != null && declaredProtocol != null
                && !expectedTransport.equalsIgnoreCase(declaredTransport != null ? declaredTransport : declaredProtocol)) {
            throw new ApiOwnershipException("AsyncAPI API " + id + " declares protocol '" + declaredProtocol
                    + "', which conflicts with service protocol " + serviceProtocol + ".");
        }
        String version = document == null ? "" : document.path("asyncapi").asText();
        List<String> allowedMethods = version.startsWith("3.") ? List.of("send", "receive")
                : version.startsWith("2.") ? List.of("publish", "subscribe") : null;
        if (allowedMethods != null) {
            String recovery = String.join(" or ", allowedMethods);
            for (JsonNode operation : operations) {
                if (!allowedMethods.contains(operation.path("method").asText())) {
                    throw new ApiOwnershipException("AsyncAPI " + version + " API " + id + " uses an invalid method in operation "
                            + operation.path(ID).asText() + ". Use " + recovery + ".");
                }
            }
        }
    }

    private static void stripCommonSourceDirectory(List<SpecificationSourceDto> sources) {
        if (sources.isEmpty()) {
            return;
        }
        String first = sources.getFirst().getName();
        int separator = first.indexOf('/');
        if (separator >= 0 && first.startsWith("source-")) {
            String directory = first.substring(0, separator + 1);
            if (sources.stream().allMatch(source -> source.getName().startsWith(directory))) {
                sources.forEach(source -> source.setName(source.getName().substring(directory.length())));
            }
        }
    }

    static ObjectNode content(ObjectNode document) {
        JsonNode content = document.path(CONTENT);
        if (!(content instanceof ObjectNode object)) {
            throw new IllegalArgumentException(
                    "Document " + document.path(ID).asText() + " must define a content object.");
        }
        return object;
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
            throw formatException(documents, group, id, "Cannot identify one " + rootFormat(type) + " root among multiple main sources");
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
                root = "graphql".equals(type) ? GraphqlSpecificationParser.selectUploadRoot(sources)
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
                        "Cannot identify one " + rootFormat(type) + " root among multiple main sources");
            }
            for (int index = 0; index < sources.size(); index++) {
                SpecificationSource source = sources.get(index);
                boolean selected = root.equals(source.getName());
                sources.set(index, new SpecificationSource(source.getName(), source.getSource(), selected));
                ((ObjectNode) specifications.get(index)).put("isRoot", selected);
            }
        }
        if (!hasRoot && "protobuf".equals(type)) {
            String root = ProtobufSpecificationParser.selectRootSourceName(sources);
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

        JsonNode operations = content.path(OPERATIONS);
        ServicePackages packages = "protobuf".equals(type) && !operations.isEmpty()
                ? ProtobufSpecificationParser.readServicePackages(sources) : ServicePackages.EMPTY;
        for (JsonNode operation : operations) {
            ServiceDocument.writeApiOperation((ObjectNode) operation, type, packages);
            if ("wsdl".equals(type) && StringUtils.isBlank(operation.path("binding").textValue())) {
                throw formatException(documents, group, id,
                        "Cannot determine a unique WSDL binding for operation " + operation.path(ID).asText());
            }
        }
        if ("asyncapi".equals(type)) {
            String serviceProtocol = documents.service().path(CONTENT).path("protocol")
                    .asText(documents.service().path("protocol").textValue());
            try {
                validateAsyncApi(id, serviceProtocol, operations, sources);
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
        if (!"openapi".equals(type) && !"asyncapi".equals(type)) {
            return null;
        }
        SpecificationSource root = sources.stream().filter(SpecificationSource::isMainSource).findFirst().orElseThrow();
        JsonNode source = parsedSources.computeIfAbsent(root.getName(), name -> parseSource(root.getSource()));
        return source == null ? null : source.path(type).asText(source.path("swagger").asText(null));
    }
}
