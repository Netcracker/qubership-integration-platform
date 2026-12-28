package org.qubership.integration.platform.io.model.exportimport.system;

import org.qubership.integration.platform.parsers.impl.ProtobufSpecificationParser.ServicePackages;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Locale;

public final class ServiceDocument {
    public static final String API = "api";
    public static final String API_GROUP = "api-group";
    public static final String APIS = "apis";
    public static final String SCHEMA = "$schema";
    public static final String SPECIFICATIONS = "specifications";
    public static final String SPECIFICATION_TYPE = "specificationType";
    public static final String SPECIFICATION_VERSION = "specificationVersion";

    private static final String SCHEMA_BASE =
            "http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/";
    private static final String SPECIFICATION = "specification";
    private static final String PATH = "path";
    private static final String METHOD = "method";

    private ServiceDocument() {
    }

    public static ObjectNode content(ObjectNode document) {
        JsonNode content = document.path("content");
        if (!(content instanceof ObjectNode object)) {
            throw new IllegalArgumentException(
                    "Document " + document.path("id").asText() + " must define a content object.");
        }
        return object;
    }

    public static String schema(String kind) {
        return SCHEMA_BASE + kind;
    }

    public static boolean hasSchema(JsonNode document, String kind) {
        return hasSchema(document.path(SCHEMA).stringValue(null), kind);
    }

    public static boolean hasSchema(String uri, String kind) {
        if (uri == null) {
            return false;
        }
        String path = uri.split("[#?]", 2)[0];
        String name = path.substring(path.lastIndexOf('/') + 1);
        return name.equals(kind) || name.equals(kind + ".schema.yaml");
    }

    public static int fileKindStart(String name, String kind) {
        if (!name.endsWith(".yaml") && !name.endsWith(".yml")) {
            return -1;
        }
        int extension = name.lastIndexOf('.');
        int app = name.lastIndexOf('.', extension - 1);
        int start = app + 1 - kind.length();
        return start >= 0 && name.startsWith(kind, start) ? start : -1;
    }

    public static String serviceKind(IntegrationSystemType type) {
        return type.name().toLowerCase(Locale.ROOT) + "-service";
    }

    public static IntegrationSystemType serviceType(String schema) {
        for (IntegrationSystemType type : IntegrationSystemType.values()) {
            if (hasSchema(schema, serviceKind(type))) {
                return type;
            }
        }
        return null;
    }

    public static String specificationType(OperationProtocol protocol) {
        return protocol == null ? null : switch (protocol) {
            case HTTP -> "openapi";
            case AMQP, KAFKA -> "asyncapi";
            case GRAPHQL -> "graphql";
            case GRPC -> "protobuf";
            case SOAP -> "wsdl";
            case METAMODEL -> null;
        };
    }

    public static void writeApiOperation(ObjectNode operation, String type, ServicePackages protobufPackages) {
        operation.put("type", type);
        operation.remove(List.of("requestSchema", "responseSchemas"));
        JsonNode specification = operation.path(SPECIFICATION);
        switch (type) {
            case "openapi" -> {
                String method = text(operation, METHOD);
                if (method != null) {
                    operation.put(METHOD, method.toLowerCase(Locale.ROOT));
                }
                copy(operation, "summary", specification, "summary");
                copy(operation, "isDeprecated", specification, "deprecated");
            }
            case "asyncapi" -> {
                move(operation, PATH, "channel");
                copy(operation, "summary", specification, "summary");
            }
            case "graphql" -> {
                move(operation, METHOD, "operationType");
                move(operation, PATH, "sdl");
            }
            case "protobuf" -> {
                String path = operation.path(PATH).asText();
                int separator = path.lastIndexOf('.');
                String javaPackage = separator < 0 ? "" : path.substring(0, separator);
                String service = path.substring(separator + 1);
                String rpcMethod = operation.path(METHOD).asText();
                String protobufPackage = protobufPackage(specification, service, rpcMethod);
                if (protobufPackage == null) {
                    protobufPackage = protobufPackages.protobufPackage(path);
                }
                operation.put("package", protobufPackage == null ? javaPackage : protobufPackage);
                operation.put("service", service);
                operation.put("javaPackage", javaPackage);
                move(operation, METHOD, "rpcMethod");
                operation.remove(PATH);
            }
            case "wsdl" -> {
                copy(operation, "protocol", specification, "protocol");
                copy(operation, "binding", specification, "binding");
                copy(operation, "bindingNamespace", specification, "bindingNamespace");
                if (!operation.hasNonNull("protocol")) {
                    operation.put("protocol", "SOAP");
                }
            }
            default -> throw new IllegalArgumentException("Unknown API specification type " + type);
        }
    }

    public static void readApiOperation(
            ObjectNode operation, String specificationType, ServicePackages protobufPackages) {
        operation.remove(List.of("requestSchema", "responseSchemas"));
        String type = operation.path("type").asText(specificationType);
        if (specificationType != null && !specificationType.equals(type)) {
            throw new IllegalArgumentException("Expected " + specificationType + " operation for API operation "
                    + operation.path("id").asText() + ", found " + type);
        }
        if (type == null) {
            return;
        }
        switch (type) {
            case "openapi" -> {
                String method = text(operation, METHOD);
                if (method != null) {
                    String normalized = method.toUpperCase(Locale.ROOT);
                    if ("QUERY".equals(normalized)) {
                        throw new IllegalArgumentException("OpenAPI operation " + operation.path("id").asText()
                                + " uses unsupported HTTP method QUERY.");
                    }
                    operation.put(METHOD, normalized);
                }
                readOperationMetadata(operation, "summary", "summary");
                readOperationMetadata(operation, "isDeprecated", "deprecated");
            }
            case "asyncapi" -> {
                copy(operation, PATH, operation, "channel");
                readOperationMetadata(operation, "summary", "summary");
            }
            case "graphql" -> {
                copy(operation, METHOD, operation, "operationType");
                copy(operation, PATH, operation, "sdl");
            }
            case "protobuf" -> {
                copy(operation, METHOD, operation, "rpcMethod");
                if (operation.hasNonNull("service")) {
                    String packageName = operation.path("package").asText();
                    String service = operation.path("service").asText();
                    String servicePath = protobufPackages.javaServiceName(
                            packageName, service, operation.path("javaPackage").asText(packageName));
                    operation.put(PATH, servicePath);
                    ObjectNode metadata = operation.get(SPECIFICATION) instanceof ObjectNode existing
                            ? existing : operation.putObject(SPECIFICATION);
                    String serviceName = packageName.isEmpty() ? service : packageName + "." + service;
                    metadata.withObjectProperty("x-grpc")
                            .put("servicePath", servicePath)
                            .put("wireOperation", serviceName + "." + operation.path(METHOD).asText());
                }
            }
            case "wsdl" -> {
                if (!operation.hasNonNull(METHOD)) {
                    operation.put(METHOD, "POST");
                }
                if (!operation.hasNonNull(PATH)) {
                    operation.put(PATH, "");
                }
                ObjectNode specification = operation.get(SPECIFICATION) instanceof ObjectNode metadata
                        ? metadata : operation.putObject(SPECIFICATION);
                copy(specification, "protocol", operation, "protocol");
                copy(specification, "binding", operation, "binding");
                copy(specification, "bindingNamespace", operation, "bindingNamespace");
            }
            default -> throw new IllegalArgumentException("Unknown API operation type " + type
                    + " on operation " + operation.path("id").asText());
        }
    }

    private static void readOperationMetadata(ObjectNode operation, String field, String metadataField) {
        if (operation.hasNonNull(field)) {
            ObjectNode specification = operation.get(SPECIFICATION) instanceof ObjectNode metadata
                    ? metadata : operation.putObject(SPECIFICATION);
            specification.set(metadataField, operation.get(field));
        }
    }

    public static String protobufOperationName(JsonNode specification) {
        if (specification == null) {
            return null;
        }
        String wireOperation = specification.path("x-grpc").path("wireOperation").stringValue(null);
        if (wireOperation != null) {
            return wireOperation;
        }
        String id = specification.at("/requestBody/content/application~1json/schema/$id").stringValue(null);
        return id == null ? null : id.substring(id.lastIndexOf('/') + 1);
    }

    private static String protobufPackage(JsonNode node, String service, String rpcMethod) {
        String operationName = service + "." + rpcMethod;
        String id = protobufOperationName(node);
        if (id != null) {
            String qualifiedName = id.substring(id.lastIndexOf('/') + 1);
            if (qualifiedName.equals(operationName)) {
                return "";
            }
            String suffix = "." + operationName;
            if (qualifiedName.endsWith(suffix)) {
                return qualifiedName.substring(0, qualifiedName.length() - suffix.length());
            }
        }
        return null;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    private static void copy(ObjectNode target, String targetField, JsonNode source, String sourceField) {
        if (source.hasNonNull(sourceField)) {
            target.set(targetField, source.get(sourceField));
        }
    }

    private static void move(ObjectNode node, String source, String target) {
        copy(node, target, node, source);
        node.remove(source);
    }
}
