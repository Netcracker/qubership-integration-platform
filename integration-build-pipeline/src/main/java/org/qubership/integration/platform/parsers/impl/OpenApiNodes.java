package org.qubership.integration.platform.parsers.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.parser.util.DeserializationUtils;
import io.swagger.v3.oas.models.PathItem;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import tools.jackson.core.JsonPointer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

final class OpenApiNodes {
    private OpenApiNodes() {
    }

    static final Set<String> HTTP_METHODS = Arrays.stream(PathItem.HttpMethod.values())
            .map(method -> method.name().toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
    private static final Set<String> PATH_MAPS = Set.of("paths", "pathItems", "webhooks");
    static final String COMPONENT_SCHEMA_PREFIX = "#/components/schemas/";
    static final String WEBHOOKS = "webhooks";
    private static final String EXAMPLES = "examples";
    private static final Set<String> VALUE_FIELDS = Set.of("example", "value", "default", "const", "enum");
    static final Set<String> SCHEMA_URI_KEYWORDS = Set.of(
            "$ref", "$dynamicRef", "$recursiveRef", "$anchor", "$dynamicAnchor", "$recursiveAnchor", "$schema");
    private static final Set<String> NAMED_OBJECTS = Set.of(
            "callbacks", "content", "definitions", "$defs", "dependentSchemas", "encoding", EXAMPLES,
            "headers", "parameters", "patternProperties", "properties",
            "requestBodies", "responses", "schemas", "securityDefinitions", "securitySchemes", "variables");
    private static final Set<String> SCHEMA_MAPS = Set.of(
            "schemas", "definitions", "$defs", "dependentSchemas", "patternProperties", "properties");
    private static final Set<String> SUBSCHEMAS = Set.of(
            "additionalItems", "additionalProperties", "allOf", "anyOf", "contains", "contentSchema", "else", "if", "items",
            "not", "oneOf", "prefixItems", "propertyNames", "then", "unevaluatedItems", "unevaluatedProperties");

    static JsonNode readSource(String text, String name) {
        return JsonMapper.shared().readTree(DeserializationUtils.deserializeIntoTree(text, name).toString());
    }

    // Swagger uses Jackson 2 serializers for version-specific fields. The pipeline reads Jackson 3 trees.
    static JsonNode swaggerTree(ObjectMapper mapper, Object value) {
        try {
            return JsonMapper.shared().readTree(mapper.writeValueAsBytes(value));
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException(e);
        }
    }

    static List<Reference> documentReferences(JsonNode document, boolean swagger) {
        return documentReferences(document, swagger, null);
    }

    static List<Reference> documentReferences(JsonNode document, boolean swagger, Map<URI, JsonPointer> locations) {
        List<Reference> refs = new ArrayList<>();
        findReferences(document, swagger, NodeKind.OBJECT, null, null, refs, locations, JsonPointer.empty(), false);
        return refs.stream().filter(ref -> !ref.isScopedFragment()).toList();
    }

    static List<Reference> operationReferences(
            JsonNode document, boolean swagger, Map<String, Set<String>> selectedOperations,
            Path source) {
        JsonNode paths = document.path("paths");
        if (selectedOperations == null) {
            return references(paths, swagger, NodeKind.PATH_MAP, null, null, null,
                    JsonPointer.empty().appendProperty("paths"), source);
        }
        List<Reference> refs = new ArrayList<>();
        selectedOperations.forEach((path, methods) ->
                refs.addAll(references(paths.path(path), swagger, NodeKind.PATH_ITEM, methods, null, null,
                        JsonPointer.empty().appendProperty("paths").appendProperty(path), source)));
        return refs;
    }

    static JsonNode retainWebhooks(JsonNode document, Set<String> names) {
        if (!(document instanceof ObjectNode root) || !root.hasNonNull("openapi")
                || !(root.get(WEBHOOKS) instanceof ObjectNode webhooks)) {
            return document;
        }
        ObjectNode view = root.objectNode().setAll(root);
        if (names.isEmpty()) {
            view.remove(WEBHOOKS);
        } else {
            ObjectNode retained = view.putObject(WEBHOOKS);
            webhooks.properties().stream().filter(entry -> names.contains(entry.getKey()))
                    .forEach(entry -> retained.set(entry.getKey(), entry.getValue()));
        }
        return view;
    }

    static List<Reference> references(
            JsonNode node, boolean swagger, NodeKind kind, Set<String> methods, URI resourceBase,
            Map<URI, JsonPointer> resourceLocations, JsonPointer location, Path source) {
        List<Reference> refs = new ArrayList<>();
        try {
            findReferences(node, swagger, kind, methods, resourceBase, refs, resourceLocations, location, true);
        } catch (InvalidSchemaId e) {
            throw new SpecificationParserException("Invalid OpenAPI schema ID at '" + e.location
                    + "' in '" + source + "'. Correct the URI and retry.");
        }
        return refs;
    }

    static void findReferences(
            JsonNode node, boolean swagger, NodeKind kind, Set<String> methods, URI resourceBase,
            List<Reference> refs, Map<URI, JsonPointer> resourceLocations, JsonPointer location,
            boolean strictSchemaIds) {
        URI resource = resourceBase;
        boolean validSchemaId = false;
        if (!swagger && kind == NodeKind.SCHEMA && node.path("$id").isTextual()) {
            if (!strictSchemaIds) {
                URI resolved = tryResolveSchemaBase(resourceBase, node);
                if (resolved != null) {
                    resource = resolved;
                    validSchemaId = true;
                }
            } else {
                try {
                    resource = resolveSchemaBase(resourceBase, node);
                    validSchemaId = true;
                } catch (IllegalArgumentException e) {
                    throw new InvalidSchemaId(location == null ? "/$id" : location.appendProperty("$id").toString());
                }
            }
        }
        if (resourceLocations != null && location != null && validSchemaId) {
            resourceLocations.putIfAbsent(resource, location);
        }
        if (node.isArray()) {
            NodeKind itemKind = kind == NodeKind.NAMED_MAP ? NodeKind.OBJECT : kind;
            for (int i = 0; i < node.size(); i++) {
                JsonPointer itemLocation = location == null ? null : location.appendIndex(i);
                findReferences(node.get(i), swagger, itemKind, methods, resource, refs, resourceLocations,
                        itemLocation, strictSchemaIds);
            }
            return;
        }
        for (Map.Entry<String, JsonNode> field : node.properties()) {
            String name = field.getKey();
            JsonNode value = field.getValue();
            if (kind == NodeKind.PATH_ITEM && methods != null && HTTP_METHODS.contains(name) && !methods.contains(name)) {
                continue;
            }
            if (isLiteralField(kind, name, value, swagger)) {
                continue;
            }
            if (refs != null && !kind.isMap() && "$ref".equals(name) && value.isTextual()) {
                String ref = value.asText();
                if (!ref.isEmpty()) {
                    refs.add(new Reference((ObjectNode) node, ref, kind,
                            kind == NodeKind.SCHEMA ? resource : null,
                            kind == NodeKind.PATH_ITEM ? methods : null, location));
                }
            } else if (value.isContainer()) {
                NodeKind child = kind.child(name);
                URI childBase = child == NodeKind.SCHEMA || child == NodeKind.SCHEMA_MAP ? resource : null;
                JsonPointer childLocation = location == null ? null : location.appendProperty(name);
                findReferences(value, swagger, child, methods, childBase, refs, resourceLocations,
                        childLocation, strictSchemaIds);
            }
        }
    }

    static boolean isLiteralField(NodeKind kind, String name, JsonNode value, boolean swagger) {
        return !kind.isMap() && (name.startsWith("x-") || VALUE_FIELDS.contains(name)
                || kind == NodeKind.LINK && ("parameters".equals(name) || "requestBody".equals(name))
                || EXAMPLES.equals(name) && (swagger || value.isArray()));
    }

    enum NodeKind {
        OBJECT, NAMED_MAP, SCHEMA, SCHEMA_MAP, EXAMPLE, EXAMPLE_MAP, PATH_ITEM, PATH_MAP, LINK, LINK_MAP, REQUEST_BODY, RESPONSE, RESPONSE_MAP;

        boolean isMap() {
            return this == NAMED_MAP || this == SCHEMA_MAP || this == EXAMPLE_MAP
                    || this == PATH_MAP || this == LINK_MAP || this == RESPONSE_MAP;
        }

        NodeKind child(String name) {
            return switch (this) {
                case NAMED_MAP -> OBJECT;
                case SCHEMA_MAP -> SCHEMA;
                case EXAMPLE_MAP, EXAMPLE -> EXAMPLE;
                case PATH_MAP -> PATH_ITEM;
                case LINK_MAP -> LINK;
                case RESPONSE_MAP -> RESPONSE;
                default -> {
                    if ("schema".equals(name) || this == SCHEMA && SUBSCHEMAS.contains(name)) {
                        yield SCHEMA;
                    }
                    if ("schemas".equals(name) || "definitions".equals(name) || this == SCHEMA && SCHEMA_MAPS.contains(name)) {
                        yield SCHEMA_MAP;
                    }
                    if (EXAMPLES.equals(name)) {
                        yield EXAMPLE_MAP;
                    }
                    if (PATH_MAPS.contains(name)) {
                        yield PATH_MAP;
                    }
                    if ("links".equals(name)) {
                        yield LINK_MAP;
                    }
                    if (this == OBJECT && "requestBody".equals(name)) {
                        yield REQUEST_BODY;
                    }
                    if (this == OBJECT && "responses".equals(name)) {
                        yield RESPONSE_MAP;
                    }
                    yield NAMED_OBJECTS.contains(name) ? NAMED_MAP : OBJECT;
                }
            };
        }
    }

    record Reference(ObjectNode node, String value, NodeKind kind, URI resourceBase, Set<String> methods,
                             JsonPointer location) {
        boolean isLocalSchemaPointer() {
            return kind == NodeKind.SCHEMA && resourceBase == null && value.startsWith("#/") && !value.startsWith(COMPONENT_SCHEMA_PREFIX);
        }

        boolean isScopedFragment() {
            return resourceBase != null && value.startsWith("#");
        }
    }

    static Map<String, Set<String>> groupMethodsByPath(
            Set<SwaggerSpecificationParser.OperationLocation> selectedOperations) {
        Map<String, Set<String>> byPath = new LinkedHashMap<>();
        for (SwaggerSpecificationParser.OperationLocation location : selectedOperations) {
            byPath.computeIfAbsent(location.path(), ignored -> new HashSet<>()).add(location.method());
        }
        return byPath;
    }

    static URI resolveSchemaBase(URI parent, JsonNode schema) {
        if (!schema.path("$id").isTextual()) {
            return parent;
        }
        URI id;
        try {
            id = URI.create(schema.path("$id").asText());
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Invalid OpenAPI schema ID");
        }
        return withoutFragment((parent == null ? id : parent.resolve(id)).normalize());
    }

    static URI tryResolveSchemaBase(URI parent, JsonNode schema) {
        try {
            return resolveSchemaBase(parent, schema);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    static URI withoutFragment(URI uri) {
        String value = uri.toString();
        int fragment = value.indexOf('#');
        return fragment < 0 ? uri : URI.create(value.substring(0, fragment));
    }

    private static final class InvalidSchemaId extends RuntimeException {
        private final String location;

        private InvalidSchemaId(String location) {
            this.location = location;
        }
    }
}
