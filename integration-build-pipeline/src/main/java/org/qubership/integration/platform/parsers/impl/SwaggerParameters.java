package org.qubership.integration.platform.parsers.impl;

import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.swagger.models.Swagger;
import io.swagger.models.parameters.RefParameter;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.PathItem;
import org.qubership.integration.platform.parsers.impl.OpenApiNodes.Reference;
import org.qubership.integration.platform.parsers.impl.OpenApiReferenceScan.PathItemTarget;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.qubership.integration.platform.parsers.impl.OpenApiNodes.HTTP_METHODS;

final class SwaggerParameters {
    private SwaggerParameters() {
    }

    static void inheritSwaggerParameters(Swagger swagger) {
        if (swagger.getPaths() == null) {
            return;
        }
        // Swagger conversion turns operation-level body and form parameters into request bodies.
        swagger.getPaths().values().forEach(path -> {
            List<io.swagger.models.parameters.Parameter> inherited = path.getParameters();
            if (inherited == null || inherited.isEmpty()) {
                return;
            }
            path.getOperationMap().values().forEach(operation -> {
                List<io.swagger.models.parameters.Parameter> declared = operation.getParameters();
                Set<ParameterIdentity> overrides = declared.stream().map(parameter -> swaggerParameterIdentity(swagger, parameter))
                        .collect(Collectors.toSet());
                List<io.swagger.models.parameters.Parameter> effective = new ArrayList<>(inherited);
                effective.removeIf(parameter -> overrides.contains(swaggerParameterIdentity(swagger, parameter)));
                effective.addAll(declared);
                operation.setParameters(effective);
            });
            path.setParameters(null);
        });
    }

    private static ParameterIdentity swaggerParameterIdentity(Swagger swagger, io.swagger.models.parameters.Parameter parameter) {
        Set<String> visited = new HashSet<>();
        while (parameter instanceof RefParameter reference) {
            String name = reference.getSimpleRef();
            if (!visited.add(name) || swagger.getParameters() == null || !swagger.getParameters().containsKey(name)) {
                return new ParameterIdentity(reference.get$ref(), null);
            }
            parameter = swagger.getParameters().get(name);
        }
        return new ParameterIdentity(parameter.getName(), parameter.getIn());
    }

    // Swagger's ParameterProcessor replaces referenced parameters by name alone.
    static void materializeSwaggerParameters(OpenApiReferenceScan scan) throws IOException {
        Map<ObjectNode, Path> pathItems = new IdentityHashMap<>();
        scan.documents().forEach((path, document) -> document.path("paths").properties().forEach(entry -> {
            if (entry.getKey().startsWith("/") && entry.getValue() instanceof ObjectNode item) {
                pathItems.put(item, path);
            }
        }));
        scan.paths().targets().values().forEach(target -> pathItems.put(target.item(), target.document()));
        for (Map.Entry<ObjectNode, Path> entry : pathItems.entrySet()) {
            ObjectNode item = entry.getKey();
            Path file = entry.getValue();
            materializeSwaggerParameters(item.path("parameters"), file, scan);
            for (String method : HTTP_METHODS) {
                materializeSwaggerParameters(item.path(method).path("parameters"), file, scan);
            }
        }
    }

    private static void materializeSwaggerParameters(JsonNode parameters, Path file, OpenApiReferenceScan scan) throws IOException {
        if (!parameters.isArray()) {
            return;
        }
        for (JsonNode node : parameters) {
            if (!(node instanceof ObjectNode reference) || !reference.hasNonNull("$ref") || !scan.references().reachable().contains(reference)) {
                continue;
            }
            AddressedObject target = structuralReferences(
                    new AddressedObject(file, JsonPointer.empty(), reference), scan.documents()::get).getLast();
            if (!(target.node() instanceof ObjectNode parameter) || parameter.has("$ref")
                    || !parameter.path("name").isTextual() || !parameter.path("in").isTextual()) {
                continue;
            }
            ObjectNode copy = parameter.deepCopy();
            for (Reference nested : OpenApiNodes.documentReferences(copy, true)) {
                URI uri = OpenApiSchemaResources.referenceUri(nested.value(), target.document().toString(), nested.location());
                if (!target.document().equals(file) && !uri.isAbsolute()
                        && uri.getRawAuthority() == null && !uri.getPath().startsWith("/")) {
                    Path document = uri.getPath().isEmpty() ? target.document()
                            : target.document().resolveSibling(uri.getPath()).normalize();
                    nested.node().put("$ref", new PathItemTarget(document, uri.getFragment(), nested.node()).referenceFrom(file));
                }
                scan.markReachable(nested.node());
            }
            reference.removeAll();
            reference.setAll(copy);
            scan.markRewritten(file);
        }
    }

    static Map<String, String> isolateInheritedParameters(
            JsonNode specification, Path mainPath, OpenApiReferenceScan scan, Set<String> overlays) throws IOException {
        Map<String, String> lookups = new LinkedHashMap<>();
        if (overlays.isEmpty() || !(specification.path("paths") instanceof ObjectNode paths)) {
            return lookups;
        }
        for (String path : overlays) {
            JsonNode local = paths.path(path).path("parameters");
            PathItemTarget inherited = local.isArray() ? null : scan.paths().targets().get(paths.path(path));
            Set<ObjectNode> visited = Collections.newSetFromMap(new IdentityHashMap<>());
            while (!local.isArray() && inherited != null && visited.add(inherited.item())) {
                local = inherited.item().path("parameters");
                if (!local.isArray()) {
                    inherited = scan.paths().targets().get(inherited.item());
                }
            }
            if (!local.isArray() || local.isEmpty()) {
                continue;
            }
            String lookup = path + "/__cip_inherited_parameters";
            while (paths.has(lookup)) {
                lookup += "_";
            }
            ArrayNode parameters = paths.putObject(lookup).putObject("get").putArray("parameters");
            for (int index = 0; index < local.size(); index++) {
                if (inherited == null) {
                    parameters.add(local.get(index));
                } else if (local.get(index) instanceof ObjectNode parameter) {
                    String pointer = Objects.toString(inherited.pointer(), "") + "/parameters/" + index;
                    String reference = new PathItemTarget(inherited.document(), pointer, parameter).referenceFrom(mainPath);
                    ObjectNode proxy = parameters.addObject().put("$ref", reference);
                    scan.markReachable(proxy);
                }
            }
            lookups.put(path, lookup);
        }
        return lookups;
    }

    static void restoreInheritedParameters(OpenAPI api, Map<String, String> lookups) {
        if (api == null || api.getPaths() == null) {
            return;
        }
        lookups.forEach((path, lookup) -> {
            PathItem parsed = api.getPaths().remove(lookup);
            PathItem pathItem = api.getPaths().get(path);
            if (pathItem != null && parsed != null && parsed.getGet() != null && parsed.getGet().getParameters() != null) {
                pathItem.setParameters(parsed.getGet().getParameters());
            }
        });
    }

    static Map<Path, Map<JsonPointer, ParameterIdentity>> shadowedParameters(
            Path mainPath, JsonNode root, Map<String, Set<String>> methodsByPath, Function<Path, JsonNode> source) {
        Map<ParameterAddress, ParameterIdentity> shadowed = new HashMap<>();
        Set<ParameterAddress> needed = new HashSet<>();
        methodsByPath.forEach((path, methods) -> {
            JsonPointer pointer = JsonPointer.empty().appendProperty("paths").appendProperty(path);
            List<AddressedObject> chain = structuralReferences(new AddressedObject(mainPath, pointer, root.at(pointer)), source);
            Optional<AddressedObject> parameters = chain.stream().filter(item -> item.node().path("parameters").isArray()).findFirst();
            if (parameters.isEmpty()) {
                return;
            }
            AddressedObject inherited = parameters.get();
            Map<String, Set<ParameterIdentity>> overrides = new HashMap<>();
            for (String method : methods) {
                Optional<AddressedObject> operation = chain.stream().filter(item -> item.node().has(method)).findFirst();
                if (operation.isPresent()) {
                    AddressedObject owner = operation.get();
                    Set<ParameterIdentity> identities = new HashSet<>();
                    owner.node().path(method).path("parameters").forEach(parameter -> {
                        ParameterIdentity identity = parameterIdentity(owner.document(), parameter, source);
                        if (identity != null) {
                            identities.add(identity);
                        }
                    });
                    overrides.put(method, identities);
                }
            }
            JsonNode list = inherited.node().path("parameters");
            for (int i = 0; i < list.size(); i++) {
                ParameterIdentity identity = parameterIdentity(inherited.document(), list.get(i), source);
                ParameterAddress address = new ParameterAddress(inherited.document(),
                        inherited.pointer().appendProperty("parameters").appendIndex(i));
                if (identity != null && !overrides.isEmpty() && overrides.values().stream().allMatch(set -> set.contains(identity))) {
                    shadowed.put(address, identity);
                } else {
                    needed.add(address);
                }
            }
        });
        Map<Path, Map<JsonPointer, ParameterIdentity>> byDocument = new HashMap<>();
        shadowed.forEach((address, identity) -> {
            if (!needed.contains(address)) {
                byDocument.computeIfAbsent(address.document(), ignored -> new HashMap<>()).put(address.pointer(), identity);
            }
        });
        return byDocument;
    }

    private static ParameterIdentity parameterIdentity(Path document, JsonNode parameter, Function<Path, JsonNode> source) {
        List<AddressedObject> chain = structuralReferences(new AddressedObject(document, JsonPointer.empty(), parameter), source);
        JsonNode node = chain.getLast().node();
        return !node.has("$ref") && node.path("name").isTextual() && node.path("in").isTextual()
                ? new ParameterIdentity(node.path("name").asText(), node.path("in").asText()) : null;
    }

    private static List<AddressedObject> structuralReferences(AddressedObject item, Function<Path, JsonNode> source) {
        List<AddressedObject> chain = new ArrayList<AddressedObject>();
        Set<ParameterAddress> visited = new HashSet<>();
        chain.add(item);
        while (item.node().path("$ref").isTextual()) {
            URI uri = OpenApiSchemaResources.referenceUri(item.node().path("$ref").asText(), item.document().toString(), item.pointer());
            if (uri.isAbsolute() || uri.getRawAuthority() != null || uri.getPath().startsWith("/")) {
                break;
            }
            Path document = uri.getPath().isEmpty() ? item.document() : item.document().resolveSibling(uri.getPath()).normalize();
            String fragment = Objects.toString(uri.getFragment(), "");
            if (!fragment.isEmpty() && !fragment.startsWith("/")) {
                break;
            }
            JsonPointer pointer = JsonPointer.compile(fragment);
            if (!visited.add(new ParameterAddress(document, pointer))) {
                break;
            }
            JsonNode root = source.apply(document);
            if (root == null || root.at(pointer).isMissingNode()) {
                break;
            }
            item = new AddressedObject(document, pointer, root.at(pointer));
            chain.add(item);
        }
        return chain;
    }

    static boolean isShadowed(JsonPointer pointer, Map<JsonPointer, ParameterIdentity> parameters) {
        return pointer != null && parameters != null && parameters.keySet().stream().anyMatch(path -> isInside(pointer, path));
    }

    static boolean isInside(JsonPointer pointer, JsonPointer parent) {
        return pointer.equals(parent) || pointer.toString().startsWith(parent + "/");
    }

    private record AddressedObject(Path document, JsonPointer pointer, JsonNode node) {}

    private record ParameterAddress(Path document, JsonPointer pointer) {}

    record ParameterIdentity(String name, String location) {}
}
