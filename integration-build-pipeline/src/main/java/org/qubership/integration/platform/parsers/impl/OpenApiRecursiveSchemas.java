package org.qubership.integration.platform.parsers.impl;

import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.swagger.v3.core.util.Json31;
import io.swagger.v3.oas.models.OpenAPI;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

record OpenApiRecursiveSchemas(String targetMarker, String referenceMarker) {
    private static final String SCHEMA_COMPONENTS = "#/components/schemas/";

    record Address(Path document, JsonPointer pointer) {
        Address parent() {
            return pointer.matches() ? null : new Address(document, pointer.head());
        }

        String referenceFrom(Path directory) throws URISyntaxException {
            URI file = directory.resolve(document).toUri();
            return new URI(file.getScheme(), file.getAuthority(), file.getPath(), null,
                    pointer.matches() ? null : pointer.toString()).toASCIIString();
        }
    }

    record Edge(Address source, Address target, ObjectNode reference, ObjectNode schema) {}

    static OpenApiRecursiveSchemas prepare(JsonNode root, Path mainPath, Path directory, List<Edge> edges,
                                           Set<ObjectNode> reachable) throws IOException {
        if (edges.isEmpty() || edges.stream().noneMatch(edge -> !edge.target().document().equals(mainPath))) {
            return new OpenApiRecursiveSchemas(null, null);
        }
        Map<Address, ObjectNode> targets = new LinkedHashMap<>();
        edges.forEach(edge -> targets.putIfAbsent(edge.target(), edge.schema()));
        Graph graph = new Graph(targets.keySet());
        // A nested target is traversed as part of its enclosing schema even without a reference to it.
        for (Address target : targets.keySet()) {
            graph.connect(enclosingTarget(target.parent(), targets), target);
        }
        List<Address> owners = new ArrayList<>(edges.size());
        for (Edge edge : edges) {
            Address owner = enclosingTarget(edge.source(), targets);
            graph.connect(owner, edge.target());
            owners.add(owner);
        }
        Map<Address, Integer> cyclic = graph.companionCycles(mainPath);

        String marker = "x-cip-" + UUID.randomUUID();
        String targetMarker = marker + "-target";
        Map<Address, String> names = new HashMap<>();
        int sequence = 0;
        for (int i = 0; i < edges.size(); i++) {
            Edge edge = edges.get(i);
            Integer component = cyclic.get(owners.get(i));
            if (component == null || !component.equals(cyclic.get(edge.target()))) {
                continue;
            }

            String name = names.get(edge.target());
            if (name == null) {
                ObjectNode schemas = root.withObjectProperty("components").withObjectProperty("schemas");
                do {
                    name = "CipRecursiveSchema" + ++sequence;
                } while (schemas.has(name));
                names.put(edge.target(), name);
                edge.schema().put(targetMarker, name);
                // The cut edge may have been the only route by which Swagger reached the target.
                try {
                    ObjectNode lookup = schemas.putObject(name).put("$ref", edge.target().referenceFrom(directory));
                    reachable.add(lookup);
                } catch (URISyntaxException e) {
                    throw new IOException("Cannot address recursive OpenAPI schema in " + edge.target().document(), e);
                }
            }

            edge.reference().remove("$ref");
            edge.reference().put(marker, name);
        }
        return names.isEmpty() ? new OpenApiRecursiveSchemas(null, null) : new OpenApiRecursiveSchemas(targetMarker, marker);
    }

    private static Address enclosingTarget(Address address, Map<Address, ObjectNode> targets) {
        while (address != null && !targets.containsKey(address)) {
            address = address.parent();
        }
        return address;
    }

    OpenAPI restore(OpenAPI api) {
        if (targetMarker == null || api == null) {
            return api;
        }
        ObjectNode document = Json31.mapper().valueToTree(api);
        ObjectNode definitions = document.objectNode();
        restoreReferences(document, definitions);
        document.withObjectProperty("components").withObjectProperty("schemas").setAll(definitions);
        return Json31.mapper().convertValue(document, OpenAPI.class);
    }

    private void restoreReferences(JsonNode node, ObjectNode definitions) {
        node.forEach(child -> restoreReferences(child, definitions));
        if (node instanceof ObjectNode object) {
            JsonNode reference = object.remove(referenceMarker);
            if (reference != null) {
                String ref = SCHEMA_COMPONENTS + reference.asText();
                if (object.isEmpty()) {
                    object.put("$ref", ref);
                } else {
                    // Draft-07 ignores constraints next to a reference.
                    object.withArrayProperty("allOf").addObject().put("$ref", ref);
                }
            }
            JsonNode target = object.remove(targetMarker);
            if (target != null) {
                ObjectNode definition = object.deepCopy().without(List.of("$id", "$anchor"));
                definitions.set(target.asText(), definition);
                object.removeAll().put("$ref", SCHEMA_COMPONENTS + target.asText());
            }
        }
    }

    private static final class Graph {
        private final Map<Address, Set<Address>> forward = new LinkedHashMap<>();
        private final Map<Address, Set<Address>> reverse = new HashMap<>();

        Graph(Set<Address> addresses) {
            addresses.forEach(address -> {
                forward.put(address, new HashSet<>());
                reverse.put(address, new HashSet<>());
            });
        }

        void connect(Address source, Address target) {
            if (source != null && forward.get(source).add(target)) {
                reverse.get(target).add(source);
            }
        }

        Map<Address, Integer> companionCycles(Path mainPath) {
            List<Address> finished = new ArrayList<>();
            Set<Address> visited = new HashSet<>();
            for (Address address : forward.keySet()) {
                if (visited.add(address)) {
                    finishTraversal(address, visited, finished);
                }
            }
            Map<Address, Integer> cycles = new HashMap<>();
            visited.clear();
            int number = 0;
            for (Address address : finished.reversed()) {
                if (!visited.add(address)) {
                    continue;
                }
                List<Address> component = new ArrayList<>();
                component.add(address);
                for (int i = 0; i < component.size(); i++) {
                    for (Address neighbor : reverse.get(component.get(i))) {
                        if (visited.add(neighbor)) {
                            component.add(neighbor);
                        }
                    }
                }
                boolean cyclic = component.size() > 1 || forward.get(address).contains(address);
                if (cyclic && component.stream().anyMatch(member -> !member.document().equals(mainPath))) {
                    int componentNumber = ++number;
                    component.forEach(member -> cycles.put(member, componentNumber));
                }
            }
            return cycles;
        }

        private void finishTraversal(Address root, Set<Address> visited, List<Address> finished) {
            record Step(Address address, Iterator<Address> neighbors) {}

            var stack = new ArrayDeque<Step>();
            stack.push(new Step(root, forward.get(root).iterator()));
            while (!stack.isEmpty()) {
                Step step = stack.peek();
                if (step.neighbors().hasNext()) {
                    Address neighbor = step.neighbors().next();
                    if (visited.add(neighbor)) {
                        stack.push(new Step(neighbor, forward.get(neighbor).iterator()));
                    }
                } else {
                    finished.add(stack.pop().address());
                }
            }
        }
    }
}
