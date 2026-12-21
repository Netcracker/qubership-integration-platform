package org.qubership.integration.platform.parsers.impl;

import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.parser.util.DeserializationUtils;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.impl.OpenApiNodes.NodeKind;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

final class OpenApiSchemaResources {
    private OpenApiSchemaResources() {
    }

    static final URI VIRTUAL_ROOT_URI = URI.create("https://cip.local/");

    static Map<URI, JsonPointer> schemaResourceLocations(JsonNode document) {
        Map<URI, JsonPointer> locations = new HashMap<>();
        NodeKind rootKind = document.has("openapi") || document.has("swagger") ? NodeKind.OBJECT : NodeKind.SCHEMA;
        OpenApiNodes.findReferences(document, false, rootKind, null, null, null, locations, JsonPointer.empty(), false);
        return locations;
    }

    static URI enclosingSchemaBase(JsonNode document, JsonPointer fragment) {
        URI base = null;
        for (JsonPointer pointer = fragment; pointer != null && !pointer.matches(); pointer = pointer.tail()) {
            base = OpenApiNodes.resolveSchemaBase(base, document);
            document = document.isArray() ? document.path(pointer.getMatchingIndex()) : document.path(pointer.getMatchingProperty());
        }
        return base;
    }

    static String sanitizeReferenceForMessage(String reference) {
        if (reference == null || reference.isEmpty()) {
            return reference;
        }
        try {
            URI uri = URI.create(reference);
            if (uri.getRawUserInfo() == null && uri.getRawQuery() == null) {
                return reference;
            }
            StringBuilder sanitized = new StringBuilder();
            if (uri.getScheme() != null) {
                sanitized.append(uri.getScheme()).append(':');
            }
            if (uri.getRawAuthority() != null) {
                sanitized.append("//");
                if (uri.getHost() != null) {
                    sanitized.append(uri.getHost());
                    if (uri.getPort() != -1) {
                        sanitized.append(':').append(uri.getPort());
                    }
                } else {
                    String authority = uri.getRawAuthority();
                    int at = authority.lastIndexOf('@');
                    sanitized.append(at >= 0 ? authority.substring(at + 1) : authority);
                }
            }
            if (uri.getRawPath() != null) {
                sanitized.append(uri.getRawPath());
            }
            if (uri.getRawFragment() != null) {
                sanitized.append('#').append(uri.getRawFragment());
            }
            return sanitized.toString();
        } catch (IllegalArgumentException e) {
            int hash = reference.indexOf('#');
            String beforeFragment = hash >= 0 ? reference.substring(0, hash) : reference;
            String fragment = hash >= 0 ? reference.substring(hash) : "";
            int query = beforeFragment.indexOf('?');
            if (query >= 0) {
                beforeFragment = beforeFragment.substring(0, query);
            }
            int schemeEnd = beforeFragment.indexOf("://");
            if (schemeEnd >= 0) {
                int authorityStart = schemeEnd + 3;
                int pathStart = beforeFragment.indexOf('/', authorityStart);
                String authority = pathStart >= 0
                        ? beforeFragment.substring(authorityStart, pathStart)
                        : beforeFragment.substring(authorityStart);
                int at = authority.lastIndexOf('@');
                if (at >= 0) {
                    beforeFragment = beforeFragment.substring(0, authorityStart)
                            + authority.substring(at + 1)
                            + (pathStart >= 0 ? beforeFragment.substring(pathStart) : "");
                }
            }
            return beforeFragment + fragment;
        }
    }

    static Map<URI, IndexedSchemaResource> indexDocumentSchemaResources(Path file, JsonNode document) {
        Map<URI, IndexedSchemaResource> indexed = new LinkedHashMap<>();
        if (document == null || !document.isObject()) {
            return indexed;
        }
        URI base = documentUri(file);
        Map<String, JsonPointer> rootAnchors = new HashMap<>();
        NodeKind rootKind = document.hasNonNull("openapi") || document.hasNonNull("swagger")
                ? NodeKind.OBJECT : NodeKind.SCHEMA;
        indexed.put(base, new IndexedSchemaResource(file, JsonPointer.empty(), rootAnchors));
        indexSchemaResourceTree(file, document, rootKind, base, rootAnchors, JsonPointer.empty(), indexed);
        return indexed;
    }

    static URI resolveReference(URI base, URI reference) {
        if (reference.getScheme() == null && reference.getRawAuthority() == null
                && (reference.getRawPath() == null || reference.getRawPath().isEmpty())
                && reference.getRawQuery() == null && reference.getRawFragment() != null) {
            return URI.create(OpenApiNodes.withoutFragment(base) + "#" + reference.getRawFragment());
        }
        return base.resolve(reference).normalize();
    }

    static URI referenceUri(String reference, String sourceName, JsonPointer location) {
        try {
            return URI.create(reference);
        } catch (IllegalArgumentException e) {
            String field = location == null ? "" : " at '" + location.appendProperty("$ref") + "'";
            throw new SpecificationParserException("Invalid OpenAPI reference syntax" + field + " in '"
                    + sourceName + "'. Correct the reference and retry.");
        }
    }

    static Map<URI, IndexedSchemaResource> indexCompanionSchemaResources(
            Path mainPath, Map<Path, String> available, Map<Path, JsonNode> documents,
            Map<Path, JsonNode> parsedCompanions,
            Map<Path, Map<URI, IndexedSchemaResource>> documentSchemaResources) {
        Map<URI, IndexedSchemaResource> indexed = new LinkedHashMap<>();
        JsonNode mainDocument = documents.get(mainPath);
        if (mainDocument != null && mainDocument.isObject()) {
            documentSchemaResources.computeIfAbsent(mainPath, key -> indexDocumentSchemaResources(key, mainDocument))
                    .forEach(indexed::putIfAbsent);
        }
        for (Map.Entry<Path, String> entry : available.entrySet()) {
            Path file = entry.getKey();
            if (file.equals(mainPath)) {
                continue;
            }
            JsonNode document = documents.get(file);
            if (document == null) {
                document = parsedCompanions.computeIfAbsent(file,
                        key -> safeDeserializeTree(entry.getValue(), key.toString()));
            }
            if (document == null || !document.isObject()
                    || document.hasNonNull("openapi") || document.hasNonNull("swagger")) {
                continue;
            }
            URI base = documentUri(file);
            Map<String, JsonPointer> rootAnchors = new HashMap<>();
            indexed.putIfAbsent(base, new IndexedSchemaResource(file, JsonPointer.empty(), rootAnchors));
            indexSchemaResourceTree(file, document, NodeKind.SCHEMA, base, rootAnchors, JsonPointer.empty(), indexed);
        }
        return indexed;
    }

    private static JsonNode safeDeserializeTree(String source, String name) {
        try {
            return DeserializationUtils.deserializeIntoTree(source, name);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static void indexSchemaResourceTree(
            Path file, JsonNode node, NodeKind kind, URI base, Map<String, JsonPointer> anchors,
            JsonPointer location, Map<URI, IndexedSchemaResource> indexed) {
        URI activeBase = base;
        Map<String, JsonPointer> activeAnchors = anchors;
        if ((kind == NodeKind.SCHEMA || kind == NodeKind.OBJECT) && node.isObject()) {
            if (node.path("$id").isTextual()) {
                try {
                    URI resolved = OpenApiNodes.withoutFragment(base.resolve(URI.create(node.path("$id").asText())).normalize());
                    activeBase = resolved;
                    IndexedSchemaResource existing = indexed.get(resolved);
                    if (existing == null) {
                        activeAnchors = new HashMap<>();
                        indexed.put(resolved, new IndexedSchemaResource(file, location, activeAnchors));
                    } else {
                        activeAnchors = existing.anchors();
                    }
                } catch (IllegalArgumentException ignored) {
                    // Ignore malformed $id values in unreferenced companion schemas.
                }
            }
            if (node.path("$anchor").isTextual()) {
                String anchor = node.path("$anchor").asText();
                if (!anchor.isEmpty()) {
                    activeAnchors.putIfAbsent(anchor, location);
                }
            }
        }
        if (node.isArray()) {
            NodeKind itemKind = kind == NodeKind.NAMED_MAP ? NodeKind.OBJECT : kind;
            for (int i = 0; i < node.size(); i++) {
                indexSchemaResourceTree(file, node.get(i), itemKind, activeBase, activeAnchors,
                        location.appendIndex(i), indexed);
            }
            return;
        }
        for (Map.Entry<String, JsonNode> field : node.properties()) {
            String name = field.getKey();
            JsonNode value = field.getValue();
            if (OpenApiNodes.isLiteralField(kind, name, value, false) || !value.isContainerNode()) {
                continue;
            }
            indexSchemaResourceTree(file, value, kind.child(name), activeBase, activeAnchors,
                    location.appendProperty(name), indexed);
        }
    }

    static String resolveIndexedPointer(IndexedSchemaResource resource, String fragment) {
        if (fragment == null || fragment.isEmpty()) {
            return resource.pointer().toString();
        }
        if (fragment.startsWith("/")) {
            return resource.pointer().toString() + fragment;
        }
        JsonPointer anchor = resource.anchors().get(fragment);
        return anchor == null ? null : anchor.toString();
    }

    static URI documentUri(Path path) {
        String normalized = path.toString().replace('\\', '/');
        try {
            return VIRTUAL_ROOT_URI.resolve(new URI(null, null, normalized, null));
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Invalid OpenAPI source path '" + path + "'", e);
        }
    }

    static String pointerFragment(String pointer) {
        if (pointer == null || pointer.isEmpty()) {
            return "";
        }
        try {
            return new URI(null, null, "", pointer).toASCIIString();
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException(e);
        }
    }

    record IndexedSchemaResource(Path document, JsonPointer pointer, Map<String, JsonPointer> anchors) {
    }
}
