package org.qubership.integration.platform.parsers.impl;

import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import org.qubership.integration.platform.parsers.impl.OpenApiReferenceScan.PathItemTarget;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

import static org.qubership.integration.platform.parsers.impl.OpenApiNodes.HTTP_METHODS;

final class OpenApiPathItems {
    private OpenApiPathItems() {
    }

    private static final String COMPONENT_REQUEST_BODY_PREFIX = "#/components/requestBodies/";
    private static final String COMPONENT_RESPONSE_PREFIX = "#/components/responses/";

    static void selectMethods(JsonNode specification, Path mainPath, OpenApiReferenceScan scan,
                              Map<String, Set<String>> methodsByPath) {
        if (specification.path("paths") instanceof ObjectNode paths) {
            for (Map.Entry<String, JsonNode> entry : paths.properties()) {
                if (entry.getKey().startsWith("/")) {
                    JsonPointer location = JsonPointer.empty().appendProperty("paths").appendProperty(entry.getKey());
                    retainSelectedMethods(entry.getValue(), methodsByPath.getOrDefault(entry.getKey(), Set.of()),
                            location, scan.references().fragments().getOrDefault(mainPath, Set.of()));
                }
            }
        }
        scan.markRewritten(mainPath);
        scan.paths().targets().values().forEach(target -> {
            Set<String> methods = scan.paths().methods().get(target.item());
            if (methods != null) {
                retainSelectedMethods(target.item(), methods, JsonPointer.compile(target.pointer()),
                        scan.references().fragments().getOrDefault(target.document(), Set.of()));
                scan.markRewritten(target.document());
            }
        });
    }

    private static void retainSelectedMethods(JsonNode path, Set<String> methods, JsonPointer location,
                                              Set<JsonPointer> referencedFragments) {
        if (path instanceof ObjectNode item) {
            for (String method : HTTP_METHODS) {
                String target = location.appendProperty(method).toString();
                if (!methods.contains(method) && referencedFragments.stream().noneMatch(fragment ->
                        fragment.toString().equals(target) || fragment.toString().startsWith(target + "/"))) {
                    item.remove(method);
                }
            }
        }
    }

    // Give each Path Item in an overlay its own lookup so Swagger reads its fields in their source file.
    static Map<String, List<String>> isolateExternalPathItems(JsonNode specification, Path mainPath, OpenApiReferenceScan scan)
            throws IOException {
        Map<String, List<String>> references = new LinkedHashMap<>();
        if (specification.path("paths") instanceof ObjectNode paths) {
            Map<String, JsonNode> externalPaths = new LinkedHashMap<>();
            Set<ObjectNode> isolated = Collections.newSetFromMap(new IdentityHashMap<>());
            for (Map.Entry<String, JsonNode> entry : paths.properties()) {
                if (!entry.getKey().startsWith("/") || !(entry.getValue() instanceof ObjectNode item)) {
                    continue;
                }
                List<PathItemTarget> chain = pathItemChain(item, scan.paths().targets());
                if (chain.isEmpty() || item.size() == 1 && chain.stream()
                        .noneMatch(target -> target.item().has("$ref") && target.item().size() > 1)) {
                    continue;
                }
                List<String> lookups = new ArrayList<>();
                int number = 0;
                for (PathItemTarget target : chain) {
                    if (target.item().size() == 1 && target.item().has("$ref")) {
                        continue;
                    }
                    String lookupPath;
                    do {
                        lookupPath = entry.getKey() + "/__cip_external_path_" + ++number;
                    } while (paths.has(lookupPath) || externalPaths.containsKey(lookupPath));
                    ObjectNode lookup = item.objectNode().put("$ref", target.referenceFrom(mainPath));
                    externalPaths.put(lookupPath, lookup);
                    scan.markReachable(lookup);
                    lookups.add(lookupPath);
                    isolated.add(target.item());
                    scan.markRewritten(target.document());
                }
                isolated.add(item);
                scan.markRewritten(mainPath);
                references.put(entry.getKey(), lookups);
            }
            isolated.forEach(item -> item.remove("$ref"));
            paths.setAll(externalPaths);
        }
        return references;
    }

    private static List<PathItemTarget> pathItemChain(ObjectNode item, Map<ObjectNode, PathItemTarget> targets) {
        List<PathItemTarget> chain = new ArrayList<>();
        Set<ObjectNode> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        while (targets.containsKey(item)) {
            if (!visited.add(item)) {
                return List.of();
            }
            PathItemTarget next = targets.get(item);
            chain.add(next);
            item = next.item();
        }
        return item.has("$ref") ? List.of() : chain;
    }

    static void mergeExternalPathItems(OpenAPI api, Map<String, List<String>> references) {
        if (api == null || api.getPaths() == null) {
            return;
        }
        references.forEach((path, lookups) -> {
            for (String lookup : lookups) {
                PathItem external = resolvePathItem(api.getPaths().remove(lookup), api);
                if (external == null) {
                    continue;
                }
                PathItem local = api.getPaths().computeIfAbsent(path, ignored -> new PathItem());
                mergePathItemFields(local, external);
            }
        });
    }

    private static void mergePathItemFields(PathItem local, PathItem external) {
        Map<PathItem.HttpMethod, Operation> operations = local.readOperationsMap();
        external.readOperationsMap().forEach((method, operation) -> {
            if (!operations.containsKey(method)) {
                local.operation(method, operation);
            }
        });
        if (local.getParameters() == null || local.getParameters().isEmpty()) {
            local.setParameters(external.getParameters());
        }
        if (local.getServers() == null) {
            local.setServers(external.getServers());
        }
        if (local.getSummary() == null) {
            local.setSummary(external.getSummary());
        }
        if (local.getDescription() == null) {
            local.setDescription(external.getDescription());
        }
        if (external.getExtensions() != null) {
            external.getExtensions().forEach((name, value) -> {
                if (local.getExtensions() == null || !local.getExtensions().containsKey(name)) {
                    local.addExtension(name, value);
                }
            });
        }
    }

    static void resolveOperationBodies(OpenAPI api) {
        if (api == null || api.getPaths() == null || api.getComponents() == null) {
            return;
        }
        Components components = api.getComponents();
        api.getPaths().values().stream().filter(Objects::nonNull).forEach(path -> path.readOperations().forEach(operation -> {
            operation.setRequestBody(resolveRequestBody(operation.getRequestBody(), components));
            if (operation.getResponses() != null) {
                operation.getResponses().replaceAll((status, response) -> resolveResponse(response, components));
            }
        }));
    }

    static RequestBody resolveRequestBody(RequestBody body, Components components) {
        return resolveComponent(body, components.getRequestBodies(), COMPONENT_REQUEST_BODY_PREFIX, RequestBody::get$ref);
    }

    static ApiResponse resolveResponse(ApiResponse response, Components components) {
        return resolveComponent(response, components.getResponses(), COMPONENT_RESPONSE_PREFIX, ApiResponse::get$ref);
    }

    static boolean resolveLocalPathItems(JsonNode specification, Set<String> selectedPaths, String sourceName) {
        if (!(specification.get("paths") instanceof ObjectNode paths)) {
            return false;
        }
        Map<String, JsonNode> resolved = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> entry : paths.properties()) {
            JsonNode path = entry.getValue();
            if (entry.getKey().startsWith("/") && (selectedPaths == null || selectedPaths.contains(entry.getKey()))
                    && path instanceof ObjectNode item && item.path("$ref").asText().startsWith("#/")) {
                JsonPointer location = JsonPointer.empty().appendProperty("paths").appendProperty(entry.getKey());
                ObjectNode merged = mergeLocalPathItem(item, specification, sourceName, location);
                if (merged != item) {
                    resolved.put(entry.getKey(), merged);
                }
            }
        }
        // Swagger deserialization drops the sibling operations of a Path Item reference.
        paths.setAll(resolved);
        return !resolved.isEmpty();
    }

    private static ObjectNode mergeLocalPathItem(ObjectNode item, JsonNode specification, String sourceName,
                                                 JsonPointer location) {
        ObjectNode merged = item.objectNode();
        JsonNode current = item;
        Set<String> visited = new HashSet<>();
        while (current.isObject()) {
            for (Map.Entry<String, JsonNode> field : current.properties()) {
                if (!"$ref".equals(field.getKey()) && !merged.has(field.getKey())) {
                    merged.set(field.getKey(), field.getValue().deepCopy());
                }
            }
            JsonNode reference = current.get("$ref");
            if (reference == null) {
                return merged;
            }
            String ref = reference.asText();
            if (!ref.startsWith("#")) {
                return merged.set("$ref", reference);
            }
            if (!ref.startsWith("#/") || !visited.add(ref)) {
                return item;
            }
            location = JsonPointer.compile(OpenApiSchemaResources.referenceUri(ref, sourceName, location).getFragment());
            current = specification.at(location);
        }
        return item;
    }

    static PathItem resolvePathItem(PathItem path, OpenAPI api) {
        return resolveReference(path, PathItem::get$ref, ref -> ref.startsWith("#/paths/")
                ? componentAt(api.getPaths(), "#/paths/", ref)
                : componentAt(api.getComponents() == null ? null : api.getComponents().getPathItems(),
                        "#/components/pathItems/", ref));
    }

    static List<Parameter> resolveParameters(List<Parameter> parameters, Components components) {
        return parameters == null ? List.of() : parameters.stream()
                .map(parameter -> resolveComponent(parameter, components.getParameters(), "#/components/parameters/", Parameter::get$ref))
                .toList();
    }

    private static <T> T resolveComponent(T original, Map<String, T> components, String prefix, Function<T, String> reference) {
        return resolveReference(original, reference, ref -> componentAt(components, prefix, ref));
    }

    private static <T> T componentAt(Map<String, T> components, String prefix, String ref) {
        if (components == null || !ref.startsWith(prefix)) {
            return null;
        }
        String key = ref.substring(prefix.length()).replace("~1", "/").replace("~0", "~");
        return components.get(key);
    }

    private static <T> T resolveReference(T original, Function<T, String> reference, Function<String, T> lookup) {
        if (original == null) {
            return original;
        }
        T current = original;
        String ref = reference.apply(current);
        if (ref == null) {
            return original;
        }
        Set<String> visited = new HashSet<>();
        while (ref != null && visited.add(ref)) {
            current = lookup.apply(ref);
            if (current == null) {
                return original;
            }
            ref = reference.apply(current);
        }
        return ref == null ? current : original;
    }

    static boolean isDirectOperationComponent(String reference) {
        String prefix = reference.startsWith(COMPONENT_RESPONSE_PREFIX) ? COMPONENT_RESPONSE_PREFIX : COMPONENT_REQUEST_BODY_PREFIX;
        return reference.startsWith(prefix) && reference.indexOf('%') < 0 && reference.indexOf('/', prefix.length()) < 0;
    }

    static void materializeLocalOperationObjects(Map<ObjectNode, ObjectNode> references, boolean allowSiblings) {
        references.forEach((source, target) -> {
            if (isDirectOperationComponent(source.path("$ref").asText())) {
                return;
            }
            Set<ObjectNode> visited = Collections.newSetFromMap(new IdentityHashMap<>());
            visited.add(source);
            JsonNode description = source.get("description");
            JsonNode summary = source.get("summary");
            while (visited.add(target)) {
                if (description == null) {
                    description = target.get("description");
                }
                if (summary == null) {
                    summary = target.get("summary");
                }
                JsonNode reference = target.get("$ref");
                ObjectNode next = references.get(target);
                if (next != null) {
                    target = next;
                    continue;
                }
                if (reference != null && reference.asText().startsWith("#")) {
                    break;
                }
                if (reference == null) {
                    source.removeAll().setAll(target);
                } else {
                    source.removeAll().set("$ref", reference);
                }
                if (allowSiblings) {
                    if (description != null) {
                        source.set("description", description);
                    }
                    if (summary != null) {
                        source.set("summary", summary);
                    }
                }
                break;
            }
        });
    }
}
