package org.qubership.integration.platform.io.readers.system;

import io.swagger.v3.parser.util.DeserializationUtils;
import org.qubership.integration.platform.io.model.exportimport.system.OperationProtocol;
import org.qubership.integration.platform.io.readers.migrations.system.ServiceDocuments;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.SpecificationSource;
import org.qubership.integration.platform.parsers.impl.AsyncapiSpecificationParser;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.CONTENT;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.ID;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.PARENT_ID;
import static org.qubership.integration.platform.io.model.exportimport.system.ServiceDocument.*;

public final class ServiceDocumentValidator {
    private static final String OPERATIONS = "operations";
    private static final Set<String> API_CONTENT_FIELDS = Set.of(
            "description", "createdWhen", "modifiedWhen", "createdBy", "modifiedBy", "deprecated", "version", "source",
            "labels", PARENT_ID, "migrations", SPECIFICATION_TYPE, SPECIFICATION_VERSION, SPECIFICATIONS, OPERATIONS);

    private ServiceDocumentValidator() {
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
            String parent = groupContent.path(PARENT_ID).stringValue(null);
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
            String parent = versionContent.path(PARENT_ID).stringValue(null);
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
                String actual = content(version).path(SPECIFICATION_TYPE).stringValue(null);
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

    public static String rootFormat(String type) {
        return switch (type) {
            case "wsdl" -> "WSDL";
            case "graphql" -> "GraphQL";
            case "asyncapi" -> "AsyncAPI";
            default -> "OpenAPI";
        };
    }

    public static String serviceSpecificationType(ObjectNode service) {
        String protocol = service.path(CONTENT).path("protocol").asText(service.path("protocol").stringValue(null));
        return specificationType(protocol == null ? null : OperationProtocol.valueOf(protocol));
    }

    public static void validateApiContentFields(JsonNode content, String documentName) {
        content.propertyNames().iterator().forEachRemaining(field -> {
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

    public static String validateAsyncApi(
            String id, String serviceProtocol, JsonNode operations, List<SpecificationSource> sources) {
        SpecificationSource root = AsyncapiSpecificationParser.selectRoot(sources);
        if (root == null || root.getSource() == null) {
            return null;
        }
        JsonNode document = JsonMapper.shared().readTree(DeserializationUtils.deserializeIntoTree(root.getSource(), root.getName()).toString());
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
        return document == null ? null : document.path("asyncapi").asText(null);
    }
}
