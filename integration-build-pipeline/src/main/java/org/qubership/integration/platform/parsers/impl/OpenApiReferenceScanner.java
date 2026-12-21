package org.qubership.integration.platform.parsers.impl;

import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.swagger.parser.util.DeserializationUtils;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.impl.OpenApiNodes.NodeKind;
import org.qubership.integration.platform.parsers.impl.OpenApiNodes.Reference;
import org.qubership.integration.platform.parsers.impl.OpenApiReferenceScan.PathItemTarget;
import org.qubership.integration.platform.parsers.impl.OpenApiReferenceScan.ScopedSource;
import org.qubership.integration.platform.parsers.impl.OpenApiSchemaResources.IndexedSchemaResource;
import org.qubership.integration.platform.parsers.impl.SwaggerParameters.ParameterIdentity;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static org.qubership.integration.platform.parsers.impl.OpenApiNodes.WEBHOOKS;

final class OpenApiReferenceScanner {
    private final Map<Path, JsonNode> documents = new LinkedHashMap<>();
    private final Map<Path, JsonNode> parsedCompanions = new HashMap<>();
    private Map<URI, IndexedSchemaResource> companionResources;
    private final Map<Path, Map<URI, IndexedSchemaResource>> documentSchemaResources = new HashMap<>();
    private final Map<Path, Map<URI, JsonPointer>> schemaResources = new HashMap<>();
    private final Map<ObjectNode, ScopedSource> scopedSourcePaths = new IdentityHashMap<>();
    private final Set<ReferenceTarget> fragments = new HashSet<>();
    private final Map<ReferenceTarget, Set<String>> scannedPathItemMethods = new HashMap<>();
    private final Map<Path, Set<String>> webhooks = new HashMap<>();
    private final Map<Path, Set<JsonPointer>> referencedFragments = new HashMap<>();
    private final List<OpenApiRecursiveSchemas.Edge> schemaEdges = new ArrayList<>();
    private final Map<Path, List<Reference>> schemaReferences = new HashMap<>();
    private final Map<ObjectNode, PathItemTarget> pathItems = new IdentityHashMap<>();
    private final Map<ObjectNode, Set<String>> pathItemMethods = new IdentityHashMap<>();
    private final Map<ObjectNode, String> aliases = new IdentityHashMap<>();
    private final Map<ObjectNode, ObjectNode> localOperationObjects = new IdentityHashMap<>();
    private final Set<Path> rewrittenDocuments = new HashSet<>();
    private final Set<ObjectNode> reachable = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<ObjectNode> unresolvedExamples = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Deque<DocumentReference> pending = new ArrayDeque<>();
    private final Path mainPath;
    private final boolean swagger;
    private final Map<Path, String> available;
    private final boolean discoveringRoot;
    private final boolean openApi31;
    private final Map<Path, Map<JsonPointer, ParameterIdentity>> shadowed;
    private boolean external;

    static OpenApiReferenceScan collectReferences(
            Path mainPath, JsonNode root, boolean swagger, ScanPurpose purpose, Map<Path, String> available,
            Map<String, Set<String>> selectedOperations) {
        return new OpenApiReferenceScanner(mainPath, root, swagger, purpose, available, selectedOperations)
                .scan(selectedOperations != null);
    }

    private OpenApiReferenceScanner(
            Path mainPath, JsonNode root, boolean swagger, ScanPurpose purpose, Map<Path, String> available,
            Map<String, Set<String>> selectedOperations) {
        this.mainPath = mainPath;
        this.swagger = swagger;
        this.available = available;
        documents.put(mainPath, root);
        discoveringRoot = purpose == ScanPurpose.ROOT_DISCOVERY;
        openApi31 = root.path("openapi").asText().startsWith("3.1") || root.path("openapi").asText().startsWith("3.2");
        shadowed = selectedOperations == null ? Map.of()
                : SwaggerParameters.shadowedParameters(mainPath, root, selectedOperations, path ->
                        path.equals(mainPath) ? root : parsedCompanions.computeIfAbsent(path, key -> {
                            String text = available.get(key);
                            return text == null ? null : DeserializationUtils.deserializeIntoTree(text, key.toString());
                        }));
        List<Reference> roots = discoveringRoot ? OpenApiNodes.documentReferences(root, swagger)
                : OpenApiNodes.operationReferences(root, swagger, selectedOperations, mainPath);
        roots.stream().filter(ref -> !SwaggerParameters.isShadowed(ref.location(), shadowed.get(mainPath)))
                .forEach(ref -> pending.add(new DocumentReference(mainPath, ref)));
    }

    private OpenApiReferenceScan scan(boolean selected) {
        while (!pending.isEmpty()) {
            visit(pending.remove());
        }
        // The Swagger resolver can retain a local alias as an invalid reference after bundling.
        aliases.forEach((node, target) -> node.put("$ref", target));
        OpenApiPathItems.materializeLocalOperationObjects(localOperationObjects, openApi31);
        if (selected) {
            documents.forEach((path, document) -> OpenApiNodes.documentReferences(document, swagger).stream()
                    .filter(ref -> ref.kind() == NodeKind.PATH_ITEM && !reachable.contains(ref.node()))
                    .forEach(ref -> {
                        ref.node().remove("$ref");
                        rewrittenDocuments.add(path);
                    }));
        }
        shadowed.forEach((path, parameters) -> {
            JsonNode document = documents.get(path);
            if (document == null) {
                return;
            }
            Set<JsonPointer> explicitTargets = referencedFragments.getOrDefault(path, Set.of());
            parameters.forEach((location, identity) -> {
                if (explicitTargets.stream().anyMatch(target -> SwaggerParameters.isInside(target, location))) {
                    return;
                }
                if (document.at(location) instanceof ObjectNode parameter) {
                    // Keep the JSON Pointer address and identity while the source no longer needs this parameter's schema.
                    parameter.removeAll().put("name", identity.name()).put("in", identity.location()).putObject("schema");
                    rewrittenDocuments.add(path);
                }
            });
        });
        return new OpenApiReferenceScan(external, documents, rewrittenDocuments,
                new OpenApiReferenceScan.References(reachable, unresolvedExamples, webhooks, referencedFragments),
                new OpenApiReferenceScan.PathItems(pathItems, pathItemMethods),
                new OpenApiReferenceScan.Schemas(schemaReferences, schemaResources, scopedSourcePaths, schemaEdges));
    }

    private record Address(Path target, String pointer, URI uri, boolean local, boolean indexed) { }

    private Address address(Path path, Reference current) {
        URI original = OpenApiSchemaResources.referenceUri(current.value(), path.toString(), current.location());
        boolean schema = openApi31 && current.kind() == NodeKind.SCHEMA;
        URI base = schema ? OpenApiSchemaResources.documentUri(path) : null;
        if (schema && current.resourceBase() != null) {
            base = base.resolve(current.resourceBase()).normalize();
        }
        URI resolved = schema ? OpenApiSchemaResources.resolveReference(base, original) : null;
        if (schema && (!current.value().startsWith("#") || current.isScopedFragment())) {
            URI resourceId = OpenApiNodes.withoutFragment(resolved);
            IndexedSchemaResource embedded = embeddedResource(path, resourceId);
            if (embedded != null && (!embedded.pointer().matches() || current.isScopedFragment() || !resourceId.equals(base))) {
                Address indexed = indexedAddress(path, embedded, resolved.getFragment(), original);
                if (indexed != null) {
                    return indexed;
                }
            }
        }

        URI uri = scopedUri(path, current, original);
        boolean local = uri.toString().startsWith("#");
        Path target = local ? path : workspaceFile(uri) ? path.resolveSibling(uri.getPath()).normalize() : null;
        String pointer = uri.getFragment();
        boolean missingPhysical = target == null || !available.containsKey(target) && !documents.containsKey(target);
        boolean anchor = pointer != null && !pointer.isEmpty() && !pointer.startsWith("/");
        if (schema && (missingPhysical || anchor)) {
            if (companionResources == null) {
                companionResources = OpenApiSchemaResources.indexCompanionSchemaResources(
                        mainPath, available, documents, parsedCompanions, documentSchemaResources);
            }
            URI resourceId = OpenApiNodes.withoutFragment(resolved);
            IndexedSchemaResource resource = companionResources.get(resourceId);
            if (resource == null && local) {
                resource = embeddedResource(path, resourceId);
            }
            Address indexed = indexedAddress(path, resource, resolved.getFragment(), uri);
            if (indexed != null) {
                return indexed;
            }
        }
        if (missingPhysical) {
            if (discoveringRoot) {
                return null;
            }
            if (current.kind() == NodeKind.EXAMPLE) {
                unresolvedExamples.add(current.node());
                return null;
            }
            if (target == null) {
                throw new SpecificationParserException("Reference '" + OpenApiSchemaResources.sanitizeReferenceForMessage(uri.toString())
                        + "' in '" + path + "' must point to an uploaded source file");
            }
            throw new SpecificationParserException("Missing OpenAPI source file '" + target + "' referenced by '" + path + "'");
        }
        return new Address(target, pointer, uri, local, false);
    }

    private IndexedSchemaResource embeddedResource(Path path, URI resourceId) {
        return documentSchemaResources.computeIfAbsent(path,
                key -> OpenApiSchemaResources.indexDocumentSchemaResources(key, documents.get(key))).get(resourceId);
    }

    private static Address indexedAddress(Path path, IndexedSchemaResource resource, String fragment, URI uri) {
        if (resource == null) {
            return null;
        }
        String pointer = OpenApiSchemaResources.resolveIndexedPointer(resource, fragment);
        if (pointer == null) {
            return null;
        }
        return new Address(resource.document(), pointer.isEmpty() ? null : pointer, uri, resource.document().equals(path), true);
    }

    private static boolean workspaceFile(URI uri) {
        return !uri.isAbsolute() && uri.getAuthority() == null && !uri.getPath().startsWith("/");
    }

    private URI scopedUri(Path path, Reference current, URI original) {
        URI base = current.resourceBase();
        if (base == null) {
            return original;
        }
        URI scoped = base.resolve(original).normalize();
        if (scoped.equals(base) || OpenApiNodes.withoutFragment(scoped).equals(base)) {
            scoped = URI.create("#" + Objects.toString(scoped.getRawFragment(), ""));
        } else if (!workspaceFile(scoped)) {
            return original;
        }
        if (!discoveringRoot) {
            current.node().put("$ref", scoped.toString());
            rewrittenDocuments.add(path);
        }
        return scoped;
    }

    private void visit(DocumentReference next) {
        Path path = next.document();
        Reference current = next.reference();
        Address address = address(path, current);
        if (address == null || !loadDocument(address.target(), current)) {
            return;
        }
        Path target = address.target();
        String pointer = address.pointer();
        JsonNode document = documents.get(target);
        JsonPointer fragment = pointer != null && pointer.startsWith("/") ? JsonPointer.compile(pointer) : null;
        JsonNode referencedNode = fragment == null ? document : document.at(fragment);
        if (!discoveringRoot && openApi31 && current.kind() == NodeKind.SCHEMA && referencedNode.isBoolean()) {
            ObjectNode normalized = JsonNodeFactory.instance.objectNode();
            if (!referencedNode.booleanValue()) {
                normalized.putObject("not");
            }
            if (fragment == null || fragment.matches()) {
                documents.put(target, normalized);
                document = normalized;
            } else {
                JsonNode parent = document.at(fragment.head());
                if (parent instanceof ObjectNode object) {
                    object.set(fragment.last().getMatchingProperty(), normalized);
                } else if (parent instanceof ArrayNode array) {
                    array.set(fragment.last().getMatchingIndex(), normalized);
                }
            }
            referencedNode = normalized;
            rewrittenDocuments.add(target);
        }
        if (referencedNode.isMissingNode() || referencedNode.isNull()) {
            if (discoveringRoot) {
                return;
            }
            if (current.kind() != NodeKind.EXAMPLE) {
                throw new SpecificationParserException("Cannot resolve OpenAPI reference '"
                        + OpenApiSchemaResources.sanitizeReferenceForMessage(address.uri().toString()) + "' in '" + path + "'");
            }
            unresolvedExamples.add(current.node());
            return;
        }
        reachable.add(current.node());
        if (fragment != null) {
            referencedFragments.computeIfAbsent(target, ignored -> new HashSet<>()).add(fragment);
        }
        external |= !address.local();
        if (!discoveringRoot) {
            recordReference(path, current, address, document, fragment, referencedNode);
        }
        enqueueReferences(current, address, document, fragment, referencedNode);
        if (current.kind() == NodeKind.SCHEMA && (current.node().size() > 1 || current.isLocalSchemaPointer())) {
            schemaReferences.computeIfAbsent(path, ignored -> new ArrayList<>()).add(current);
        }
    }

    private boolean loadDocument(Path resolvedTarget, Reference current) {
        boolean example = current.kind() == NodeKind.EXAMPLE;
        if (!documents.containsKey(resolvedTarget)) {
            JsonNode document = parsedCompanions.get(resolvedTarget);
            if (document == null) {
                String source = available.get(resolvedTarget);
                try {
                    document = DeserializationUtils.deserializeIntoTree(source, resolvedTarget.toString());
                } catch (RuntimeException e) {
                    if (example) {
                        unresolvedExamples.add(current.node());
                        return false;
                    }
                    throw e;
                }
            }
            if (document == null || document.isNull()) {
                if (example) {
                    unresolvedExamples.add(current.node());
                    return false;
                }
                throw new SpecificationParserException("Empty OpenAPI source file '" + resolvedTarget + "'");
            }
            documents.put(resolvedTarget, document);
            if (!discoveringRoot && openApi31 && OpenApiSchemaNormalizer.normalizeBooleanSchemas(document, NodeKind.OBJECT)) {
                rewrittenDocuments.add(resolvedTarget);
            }
            if (discoveringRoot) {
                OpenApiNodes.documentReferences(document, swagger).forEach(ref -> pending.add(new DocumentReference(resolvedTarget, ref)));
            }
        }
        return true;
    }

    private void recordReference(Path path, Reference current, Address address, JsonNode document,
                                 JsonPointer fragment, JsonNode referencedNode) {
        Path target = address.target();
        String pointer = address.pointer();
        boolean local = address.local();
        String reference = address.uri().toString();
        if (openApi31 && current.kind() == NodeKind.SCHEMA) {
            recordSchemaEdge(schemaEdges, path, current, target, fragment, referencedNode);
        }
        if (openApi31 && current.kind() == NodeKind.SCHEMA
                && (address.indexed() || !local && current.resourceBase() != null)) {
            String suffix = address.indexed()
                    ? OpenApiSchemaResources.pointerFragment(pointer)
                    : address.uri().getRawFragment() == null ? "" : "#" + address.uri().getRawFragment();
            scopedSourcePaths.put(current.node(), new ScopedSource(target, suffix));
            if (address.indexed()) {
                rewrittenDocuments.add(path);
            }
        }
        if (!swagger && local && (current.kind() == NodeKind.RESPONSE || current.kind() == NodeKind.REQUEST_BODY)
                && referencedNode instanceof ObjectNode response) {
            localOperationObjects.put(current.node(), response);
            if (!OpenApiPathItems.isDirectOperationComponent(reference)) {
                rewrittenDocuments.add(path);
            }
        }
        if (current.kind() == NodeKind.PATH_ITEM && referencedNode instanceof ObjectNode item) {
            pathItems.put(current.node(), new PathItemTarget(target, pointer, item));
            if (current.methods() != null) {
                pathItemMethods.computeIfAbsent(item, ignored -> new HashSet<>()).addAll(current.methods());
            }
        }
        if (local && !path.equals(mainPath) && fragment != null) {
            String alias = externalAlias(document, reference);
            if (alias != null) {
                aliases.put(current.node(), alias);
                rewrittenDocuments.add(path);
            }
        }
    }

    private void enqueueReferences(Reference current, Address address, JsonNode document,
                                   JsonPointer fragment, JsonNode referencedNode) {
        Path target = address.target();
        ReferenceTarget targetKey = new ReferenceTarget(target, address.pointer(), current.kind());
        boolean shouldScan = false;
        Set<String> methodsToScan = null;
        if (fragment != null || !address.local()) {
            if (current.kind() == NodeKind.PATH_ITEM && current.methods() != null) {
                if (!fragments.contains(targetKey)) {
                    Set<String> seen = scannedPathItemMethods.computeIfAbsent(targetKey, ignored -> new HashSet<>());
                    methodsToScan = current.methods().stream()
                            .filter(method -> !seen.contains(method))
                            .collect(Collectors.toSet());
                    if (!methodsToScan.isEmpty()) {
                        seen.addAll(methodsToScan);
                        shouldScan = true;
                    }
                }
            } else {
                shouldScan = fragments.add(targetKey);
            }
        }
        if (shouldScan) {
            if (fragment != null && fragment.matchesProperty(WEBHOOKS) && !fragment.tail().matches()) {
                webhooks.computeIfAbsent(target, ignored -> new HashSet<>()).add(fragment.tail().getMatchingProperty());
            }
            URI resource = !swagger && current.kind() == NodeKind.SCHEMA ? OpenApiSchemaResources.enclosingSchemaBase(document, fragment) : null;
            Map<URI, JsonPointer> locations = openApi31
                    ? schemaResources.computeIfAbsent(target, key -> OpenApiSchemaResources.schemaResourceLocations(documents.get(key))) : null;
            JsonPointer location = fragment == null ? JsonPointer.empty() : fragment;
            OpenApiNodes.references(referencedNode, swagger, current.kind(), methodsToScan, resource, locations, location, target)
                    .stream()
                    .filter(ref -> current.kind() != NodeKind.PATH_ITEM
                            || !SwaggerParameters.isShadowed(ref.location(), shadowed.get(target)))
                    .forEach(ref -> pending.add(new DocumentReference(target, ref)));
        }
    }

    private static String externalAlias(JsonNode document, String reference) {
        Set<String> visited = new HashSet<>();
        String target = reference;
        while (target != null && target.startsWith("#/") && visited.add(target)) {
            JsonNode alias = document.at(URI.create(target).getFragment());
            target = alias.isObject() && alias.size() == 1 ? alias.path("$ref").textValue() : null;
        }
        return target == null || target.isEmpty() || target.startsWith("#") ? null : target;
    }

    private static void recordSchemaEdge(List<OpenApiRecursiveSchemas.Edge> edges, Path document, Reference reference,
                                         Path targetDocument, JsonPointer targetPointer, JsonNode target) {
        if (reference.location() != null && target instanceof ObjectNode schema) {
            edges.add(new OpenApiRecursiveSchemas.Edge(
                    new OpenApiRecursiveSchemas.Address(document, reference.location()),
                    new OpenApiRecursiveSchemas.Address(targetDocument,
                            targetPointer == null ? JsonPointer.empty() : targetPointer),
                    reference.node(), schema));
        }
    }

    enum ScanPurpose {
        ROOT_DISCOVERY,
        OPERATION_EXTRACTION
    }

    private record DocumentReference(Path document, Reference reference) {
    }

    private record ReferenceTarget(Path path, String pointer, NodeKind kind) {
    }
}
