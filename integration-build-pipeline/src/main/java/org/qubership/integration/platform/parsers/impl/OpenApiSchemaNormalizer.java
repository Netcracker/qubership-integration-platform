package org.qubership.integration.platform.parsers.impl;

import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.qubership.integration.platform.parsers.impl.OpenApiNodes.NodeKind;
import org.qubership.integration.platform.parsers.impl.OpenApiNodes.Reference;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.qubership.integration.platform.parsers.impl.OpenApiNodes.COMPONENT_SCHEMA_PREFIX;
import static org.qubership.integration.platform.parsers.impl.OpenApiNodes.SCHEMA_URI_KEYWORDS;
import static org.qubership.integration.platform.parsers.impl.OpenApiSchemaResources.VIRTUAL_ROOT_URI;

final class OpenApiSchemaNormalizer {
    private OpenApiSchemaNormalizer() {
    }

    private static final Pattern COMPONENT_SUFFIX = Pattern.compile("_[0-9]+$");

    static ObjectNode reuseSchemaResources(ObjectNode schema) {
        Map<URI, ResourceOccurrence> resources = new HashMap<>();
        Map<ObjectNode, String> replacements = new IdentityHashMap<>();
        findRepeatedResources(schema, NodeKind.SCHEMA, VIRTUAL_ROOT_URI, JsonPointer.empty(), JsonPointer.empty(),
                resources, replacements);
        replacements.forEach((node, reference) -> {
            if (reference == null) {
                node.remove("$id");
            } else {
                node.removeAll().put("$ref", reference);
            }
        });
        return schema;
    }

    private static boolean canInlineWithoutResourceId(ObjectNode schema) {
        // The mapper reads root-relative pointers. Keep an inline copy across resource scopes when
        // its validation does not depend on the resource URI or any nested resource identities.
        return schema.findValues("$id").size() == 1
                && SCHEMA_URI_KEYWORDS.stream().noneMatch(keyword -> schema.findValue(keyword) != null);
    }

    private record ResourceOccurrence(ObjectNode schema, JsonPointer pointer) { }

    private static void findRepeatedResources(
            JsonNode node, NodeKind kind, URI base, JsonPointer scope, JsonPointer path,
            Map<URI, ResourceOccurrence> resources, Map<ObjectNode, String> replacements) {
        if (node instanceof ObjectNode object) {
            if (kind == NodeKind.SCHEMA && object.path("$id").isTextual()) {
                URI id = OpenApiNodes.tryResolveSchemaBase(base, object);
                if (id != null) {
                    ResourceOccurrence previous = resources.putIfAbsent(id, new ResourceOccurrence(object, path));
                    if (previous != null && previous.schema().equals(object)) {
                        String pointer = referenceWithinSchemaResource(scope, previous.pointer());
                        if ((!scope.matches() || pointer == null) && canInlineWithoutResourceId(object)) {
                            replacements.put(object, null);
                        } else {
                            replacements.put(object, pointer != null ? pointer : object.path("$id").asText());
                        }
                        return;
                    }
                    base = id;
                    scope = path;
                }
            }
            if (kind == NodeKind.SCHEMA || kind == NodeKind.SCHEMA_MAP) {
                for (String definitions : List.of("$defs", "definitions")) {
                    if (kind == NodeKind.SCHEMA && object.has(definitions)) {
                        findRepeatedResources(object.path(definitions), NodeKind.SCHEMA_MAP,
                                base, scope, path.appendProperty(definitions), resources, replacements);
                    }
                }
                for (Map.Entry<String, JsonNode> entry : object.properties()) {
                    String name = entry.getKey();
                    if (kind == NodeKind.SCHEMA && ("$defs".equals(name) || "definitions".equals(name))) {
                        continue;
                    }
                    NodeKind child = kind.child(name);
                    if (child == NodeKind.SCHEMA || child == NodeKind.SCHEMA_MAP) {
                        findRepeatedResources(entry.getValue(), child, base, scope, path.appendProperty(name),
                                resources, replacements);
                    }
                }
            }
        } else if (node.isArray() && kind == NodeKind.SCHEMA) {
            for (int i = 0; i < node.size(); i++) {
                findRepeatedResources(node.get(i), kind, base, scope, path.appendIndex(i), resources, replacements);
            }
        }
    }

    private static String referenceWithinSchemaResource(JsonPointer resource, JsonPointer target) {
        if (resource == null) {
            return null;
        }
        String scope = resource.toString();
        String location = target.toString();
        if (!location.startsWith(scope + "/")) {
            return null;
        }
        // Draft-07 validators can follow a pointer into $defs without indexing its resource IDs.
        return OpenApiSchemaResources.pointerFragment(location.substring(scope.length()));
    }

    // Swagger requires an object in media types and component schema entries.
    static boolean normalizeBooleanSchemas(JsonNode node, NodeKind kind) {
        boolean changed = false;
        if (node.isArray()) {
            NodeKind itemKind = kind == NodeKind.NAMED_MAP ? NodeKind.OBJECT : kind;
            for (JsonNode item : node) {
                changed |= normalizeBooleanSchemas(item, itemKind);
            }
        } else if (node instanceof ObjectNode object) {
            for (Map.Entry<String, JsonNode> field : object.properties()) {
                String name = field.getKey();
                JsonNode value = field.getValue();
                if (OpenApiNodes.isLiteralField(kind, name, value, false)) {
                    continue;
                }
                if (value.isBoolean() && kind == NodeKind.OBJECT && "schema".equals(name)) {
                    replaceBooleanSchema(object, name, value);
                    changed = true;
                } else if (kind == NodeKind.OBJECT && "schemas".equals(name) && value instanceof ObjectNode schemas) {
                    for (Map.Entry<String, JsonNode> schema : schemas.properties()) {
                        if (schema.getValue().isBoolean()) {
                            replaceBooleanSchema(schemas, schema.getKey(), schema.getValue());
                            changed = true;
                        }
                    }
                }
                if (value.isContainerNode()) {
                    changed |= normalizeBooleanSchemas(value, kind.child(name));
                }
            }
        }
        return changed;
    }

    private static void replaceBooleanSchema(ObjectNode parent, String key, JsonNode value) {
        ObjectNode schema = parent.putObject(key);
        if (!value.booleanValue()) {
            schema.putObject("not");
        }
    }

    static void alignOperationSchemaReferences(JsonNode stored, JsonNode resolved) {
        alignSchemaReferences(stored, resolved, NodeKind.OBJECT);
    }

    private static void alignSchemaReferences(JsonNode stored, JsonNode resolved, NodeKind kind) {
        if (stored instanceof ObjectNode object && resolved.isObject()) {
            if (kind == NodeKind.SCHEMA) {
                String oldRef = object.path("$ref").asText();
                String newRef = resolved.path("$ref").asText();
                if (oldRef.startsWith(COMPONENT_SCHEMA_PREFIX) && !oldRef.equals(newRef)
                        && COMPONENT_SUFFIX.matcher(oldRef).replaceFirst("").equals(COMPONENT_SUFFIX.matcher(newRef).replaceFirst(""))) {
                    object.set("$ref", resolved.get("$ref"));
                }
            }
            for (Map.Entry<String, JsonNode> field : object.properties()) {
                String name = field.getKey();
                if (field.getValue().isContainerNode() && !OpenApiNodes.isLiteralField(kind, name, field.getValue(), false)) {
                    alignSchemaReferences(field.getValue(), resolved.path(name), kind.child(name));
                }
            }
        } else if (stored.isArray() && resolved.isArray()) {
            NodeKind itemKind = kind == NodeKind.NAMED_MAP ? NodeKind.OBJECT : kind;
            for (int i = 0; i < Math.min(stored.size(), resolved.size()); i++) {
                alignSchemaReferences(stored.get(i), resolved.get(i), itemKind);
            }
        }
    }

    // The operation schema resolver sees only components after Swagger projects the document.
    static boolean promoteLocalSchemas(JsonNode document, List<Reference> references) {
        Map<String, String> names = new HashMap<>();
        for (Reference reference : references) {
            if (!reference.isLocalSchemaPointer()) {
                continue;
            }
            String pointer = URI.create(reference.value()).getFragment();
            String name = names.get(pointer);
            if (name == null) {
                JsonNode target = document.at(pointer);
                if (!target.isObject()) {
                    continue;
                }
                ObjectNode schemas = document.withObjectProperty("components").withObjectProperty("schemas");
                name = "CipInlineSchema-" + UUID.nameUUIDFromBytes(pointer.getBytes(StandardCharsets.UTF_8));
                while (schemas.has(name)) {
                    name += "_";
                }
                schemas.set(name, target);
                names.put(pointer, name);
            }
            reference.node().put("$ref", COMPONENT_SCHEMA_PREFIX + name);
        }
        return !names.isEmpty();
    }

    static boolean composeSchemaReferences(List<Reference> references) {
        boolean changed = false;
        for (Reference reference : references) {
            ObjectNode schema = reference.node();
            if (reference.kind() == NodeKind.SCHEMA && schema.has("$ref") && schema.size() > 1) {
                // Append the reference so JSON Pointers into allOf keep their targets.
                JsonNode target = schema.remove("$ref");
                ArrayNode allOf = schema.get("allOf") instanceof ArrayNode existing ? existing : schema.putArray("allOf");
                allOf.add(schema.objectNode().set("$ref", target));
                changed = true;
            }
        }
        return changed;
    }
}
