package org.qubership.integration.platform.parsers.impl;

import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.qubership.integration.platform.parsers.impl.OpenApiNodes.Reference;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

record OpenApiReferenceScan(
        boolean hasExternalReferences, Map<Path, JsonNode> documents, Set<Path> rewrittenDocuments,
        References references, PathItems paths, Schemas schemas) {

    record References(Set<ObjectNode> reachable, Set<ObjectNode> unresolvedExamples,
                      Map<Path, Set<String>> webhooks, Map<Path, Set<JsonPointer>> fragments) {
        boolean inactive(Reference ref) {
            return unresolvedExamples.contains(ref.node())
                    || !ref.value().startsWith("#") && !reachable.contains(ref.node());
        }
    }

    record PathItems(Map<ObjectNode, PathItemTarget> targets, Map<ObjectNode, Set<String>> methods) {}

    record Schemas(Map<Path, List<Reference>> references, Map<Path, Map<URI, JsonPointer>> resources,
                   Map<ObjectNode, ScopedSource> scopedSources, List<OpenApiRecursiveSchemas.Edge> edges) {
        List<Reference> referencesIn(Path path) {
            return references.getOrDefault(path, List.of());
        }

        void resolveScopedSources(Path directory) {
            scopedSources.forEach((node, source) -> {
                if (node.has("$ref")) {
                    node.put("$ref", directory.resolve(source.document()).toUri().toASCIIString() + source.fragment());
                }
            });
        }
    }

    void markRewritten(Path document) {
        rewrittenDocuments.add(document);
    }

    void markReachable(ObjectNode reference) {
        references.reachable().add(reference);
    }

    record ScopedSource(Path document, String fragment) {
    }

    record PathItemTarget(Path document, String pointer, ObjectNode item) {
        String referenceFrom(Path source) throws IOException {
            if (document.equals(source)) {
                return "#" + Objects.toString(pointer, "");
            }
            Path parent = source.getParent() == null ? Path.of("") : source.getParent();
            try {
                return new URI(null, null, "./" + parent.relativize(document), pointer).toASCIIString();
            } catch (URISyntaxException e) {
                throw new IOException("Cannot address OpenAPI source '" + document + "'", e);
            }
        }
    }
}
