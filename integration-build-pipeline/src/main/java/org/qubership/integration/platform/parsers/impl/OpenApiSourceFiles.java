package org.qubership.integration.platform.parsers.impl;

import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.swagger.models.Swagger;
import io.swagger.models.parameters.RefParameter;
import io.swagger.parser.SwaggerParser;
import io.swagger.parser.SwaggerResolver;
import io.swagger.parser.util.DeserializationUtils;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.parser.OpenAPIResolver;
import io.swagger.v3.parser.converter.SwaggerConverter;
import io.swagger.v3.parser.core.extensions.SwaggerParserExtension;
import io.swagger.v3.parser.core.models.ParseOptions;
import io.swagger.v3.parser.core.models.SwaggerParseResult;
import org.apache.commons.io.FileUtils;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.SpecificationSource;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

final class OpenApiSourceFiles {

    private static final URI VIRTUAL_ROOT_URI = URI.create("https://cip.local/");
    private static final Set<String> HTTP_METHODS = Arrays.stream(PathItem.HttpMethod.values())
            .map(method -> method.name().toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
    private static final Set<String> PATH_MAPS = Set.of("paths", "pathItems", "webhooks");
    private static final String COMPONENT_SCHEMA_PREFIX = "#/components/schemas/";
    private static final String COMPONENT_RESPONSE_PREFIX = "#/components/responses/";
    private static final Pattern COMPONENT_SUFFIX = Pattern.compile("_[0-9]+$");
    private static final String WEBHOOKS = "webhooks";
    private static final String EXAMPLES = "examples";
    private static final Set<String> VALUE_FIELDS = Set.of("example", "value", "default", "const", "enum");
    private static final Set<String> SCHEMA_URI_KEYWORDS = Set.of(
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

    private OpenApiSourceFiles() {
    }

    static SpecificationSource selectMainSource(Collection<SpecificationSource> sources) {
        List<SpecificationSource> candidates = sources.stream().filter(SpecificationSource::isMainSource).toList();
        if (candidates.size() < 2) {
            return candidates.stream().findFirst().or(() -> sources.stream().findFirst())
                    .orElseThrow(() -> new SpecificationParserException("Missing OpenAPI source file"));
        }
        Map<Path, String> available = indexSourcesByPath(sources, false);
        Map<Path, Set<Path>> reachable = new HashMap<>();
        for (SpecificationSource candidate : candidates) {
            Path path = relativePath(candidate.getName());
            JsonNode document = DeserializationUtils.deserializeIntoTree(candidate.getSource(), candidate.getName());
            boolean swagger = document.hasNonNull("swagger");
            ReferenceScan scan = collectReferences(path, document, swagger, ScanPurpose.ROOT_DISCOVERY, available, null);
            reachable.put(path, scan.documents().keySet());
        }
        List<SpecificationSource> roots = candidates.stream().filter(candidate -> {
            Path path = relativePath(candidate.getName());
            return reachable.entrySet().stream().noneMatch(other -> !path.equals(other.getKey())
                    && other.getValue().contains(path) && !reachable.get(path).contains(other.getKey()));
        }).toList();
        if (roots.size() != 1) {
            List<SpecificationSource> competing = roots.isEmpty() ? candidates : roots;
            String names = competing.stream().map(SpecificationSource::getName).collect(Collectors.joining(", "));
            throw new SpecificationParserException("The upload contains multiple OpenAPI definitions (" + names
                    + "). Upload one definition and its dependencies at a time.");
        }
        return roots.getFirst();
    }

    static OpenAPI read(
            SwaggerParserExtension parser,
            Collection<SpecificationSource> sources,
            SpecificationSource main,
            JsonNode specification,
            String parseableText,
            boolean requireReferencedFiles,
            Set<SwaggerSpecificationParser.OperationLocation> selectedOperations) throws IOException {
        if (specification == null) {
            return parser.readContents(parseableText, null, new ParseOptions()).getOpenAPI();
        }
        Set<String> selectedPaths = selectedOperations == null ? null : groupMethodsByPath(selectedOperations).keySet();
        boolean pathsMerged = resolveLocalPathItems(specification, selectedPaths, main.getName());
        boolean swagger = specification.hasNonNull("swagger");
        String openApiVersion = specification.path("openapi").asText();
        boolean supportsReferenceSiblings = openApiVersion.startsWith("3.1") || openApiVersion.startsWith("3.2");
        boolean booleanSchemasNormalized = supportsReferenceSiblings && normalizeBooleanSchemas(specification, NodeKind.OBJECT);
        if (!requireReferencedFiles && sources.size() == 1) {
            boolean composed = supportsReferenceSiblings && composeSchemaReferences(documentReferences(specification, swagger));
            String text = pathsMerged || composed || booleanSchemasNormalized ? specification.toString() : parseableText;
            return parser.readContents(text, null, new ParseOptions()).getOpenAPI();
        }
        Map<Path, String> available = indexSourcesByPath(sources, true);
        Path mainPath = relativePath(main.getName());
        ReferenceScan scan = collectReferences(
                mainPath, specification, swagger, ScanPurpose.OPERATION_EXTRACTION, available, selectedOperations);
        if (!scan.hasExternalReferences() && scan.scopedSourcePaths().isEmpty()) {
            boolean composed = supportsReferenceSiblings && composeSchemaReferences(scan.schemaReferences().getOrDefault(mainPath, List.of()));
            String text = pathsMerged || composed || booleanSchemasNormalized || scan.rewrittenDocuments().contains(mainPath)
                    ? specification.toString() : parseableText;
            return parser.readContents(text, null, new ParseOptions()).getOpenAPI();
        }

        if (selectedOperations != null && !supportsReferenceSiblings) {
            Map<String, Set<String>> methodsByPath = groupMethodsByPath(selectedOperations);
            if (specification.path("paths") instanceof ObjectNode paths) {
                for (Map.Entry<String, JsonNode> entry : paths.properties()) {
                    if (entry.getKey().startsWith("/")) {
                        JsonPointer location = JsonPointer.empty().appendProperty("paths").appendProperty(entry.getKey());
                        retainSelectedMethods(entry.getValue(), methodsByPath.getOrDefault(entry.getKey(), Set.of()),
                                location, scan.referencedFragments().getOrDefault(mainPath, Set.of()));
                    }
                }
            }
            scan.rewrittenDocuments().add(mainPath);
            scan.pathItems().values().forEach(target -> {
                Set<String> methods = scan.pathItemMethods().get(target.item());
                if (methods != null) {
                    retainSelectedMethods(target.item(), methods, JsonPointer.compile(target.pointer()),
                            scan.referencedFragments().getOrDefault(target.document(), Set.of()));
                    scan.rewrittenDocuments().add(target.document());
                }
            });
        }
        Map<String, List<String>> externalPathItems = isolateExternalPathItems(specification, mainPath, scan);
        Map<String, String> inheritedParameters = swagger
                ? isolateInheritedParameters(specification, mainPath, scan, externalPathItems.keySet()) : Map.of();
        if (swagger) {
            materializeSwaggerParameters(scan);
        }
        Path directory = Files.createTempDirectory("openapi-");
        try {
            OpenApiRecursiveSchemas recursive = OpenApiRecursiveSchemas.prepare(
                    specification, mainPath, directory, scan.schemaEdges(), scan.reachable());
            Map<URI, JsonNode> resolutionSources = new LinkedHashMap<>();
            scan.scopedSourcePaths().entrySet().removeIf(entry -> !entry.getKey().has("$ref"));
            scan.scopedSourcePaths().forEach((node, source) ->
                    node.put("$ref", directory.resolve(source.document()).toUri().toASCIIString()
                            + source.fragment()));
            for (Map.Entry<Path, JsonNode> entry : scan.documents().entrySet()) {
                Path path = entry.getKey();
                Path file = directory.resolve(path);
                Files.createDirectories(file.getParent());
                JsonNode document = entry.getValue();
                JsonNode projected = retainWebhooks(document, scan.webhooks().getOrDefault(path, Set.of()));
                // Swagger resolves references throughout each file, including unused components.
                List<Reference> inactiveReferences = documentReferences(projected, swagger).stream()
                        .filter(ref -> scan.unresolvedExamples().contains(ref.node())
                                || !ref.value().startsWith("#") && !scan.reachable().contains(ref.node()))
                        .toList();
                inactiveReferences.forEach(ref -> ref.node().remove("$ref"));
                boolean composed = supportsReferenceSiblings
                        && composeSchemaReferences(scan.schemaReferences().getOrDefault(path, List.of()));
                boolean changed = projected != document || !inactiveReferences.isEmpty() || composed
                        || scan.rewrittenDocuments().contains(path)
                        || path.equals(mainPath) && (pathsMerged || booleanSchemasNormalized);
                if (supportsReferenceSiblings) {
                    resolutionSources.put(file.toUri(), projected);
                    Map<URI, JsonPointer> locations = new HashMap<>(schemaResourceLocations(projected));
                    locations.putAll(scan.schemaResources().getOrDefault(path, Map.of()));
                    locations.forEach((base, pointer) -> {
                        JsonNode resource = projected.at(pointer);
                        if (!resource.isMissingNode()) {
                            resolutionSources.putIfAbsent(file.toUri().resolve(base).normalize(), resource);
                        }
                    });
                } else {
                    String original = path.equals(mainPath) ? parseableText : available.get(path);
                    Files.writeString(file, changed ? projected.toString() : original);
                }
            }
            ParseOptions options = new ParseOptions();
            Path location = directory.resolve(mainPath);
            SwaggerParseResult parsed;
            if (supportsReferenceSiblings) {
                URI rootLocation = location.toUri();
                parsed = parser.readContents(resolutionSources.get(rootLocation).toString(), null, options);
                OpenApi31SourceDereferencer.resolve(parsed, rootLocation, options, resolutionSources);
            } else {
                String stagedRoot = location.toString().replace('\\', '/');
                if (swagger) {
                    var result = new SwaggerParser().readWithInfo(stagedRoot, List.of(), false);
                    if (result.getSwagger() != null) {
                        var settings = new SwaggerResolver.Settings().addParametersToEachOperation(false);
                        Swagger resolved = new SwaggerResolver(result.getSwagger(), List.of(), stagedRoot, settings).resolve();
                        inheritSwaggerParameters(resolved);
                    }
                    parsed = new SwaggerConverter().convert(result);
                } else {
                    parsed = parser.readLocation(stagedRoot, null, options);
                    if (parsed.getOpenAPI() != null) {
                        // Resolve parameter references before the operation reader applies overrides by name and location.
                        var settings = new OpenAPIResolver.Settings().addParametersToEachOperation(false);
                        options.setResolve(true);
                        new OpenAPIResolver(parsed.getOpenAPI(), List.of(), stagedRoot, settings, options).resolve(parsed);
                    }
                }
            }
            OpenAPI api = recursive.restore(parsed.getOpenAPI());
            mergeExternalPathItems(api, externalPathItems);
            restoreInheritedParameters(api, inheritedParameters);
            resolveOperationBodies(api);
            return api;
        } finally {
            FileUtils.deleteDirectory(directory.toFile());
        }
    }

    private static void inheritSwaggerParameters(Swagger swagger) {
        if (swagger.getPaths() == null) {
            return;
        }
        // Swagger conversion turns operation-level body and form parameters into request bodies.
        swagger.getPaths().values().forEach(path -> {
            var inherited = path.getParameters();
            if (inherited == null || inherited.isEmpty()) {
                return;
            }
            path.getOperationMap().values().forEach(operation -> {
                var declared = operation.getParameters();
                Set<ParameterIdentity> overrides = declared.stream().map(parameter -> swaggerParameterIdentity(swagger, parameter))
                        .collect(Collectors.toSet());
                var effective = new ArrayList<>(inherited);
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
    private static void materializeSwaggerParameters(ReferenceScan scan) throws IOException {
        Map<ObjectNode, Path> pathItems = new IdentityHashMap<>();
        scan.documents().forEach((path, document) -> document.path("paths").properties().forEach(entry -> {
            if (entry.getKey().startsWith("/") && entry.getValue() instanceof ObjectNode item) {
                pathItems.put(item, path);
            }
        }));
        scan.pathItems().values().forEach(target -> pathItems.put(target.item(), target.document()));
        for (var entry : pathItems.entrySet()) {
            ObjectNode item = entry.getKey();
            Path file = entry.getValue();
            materializeSwaggerParameters(item.path("parameters"), file, scan);
            for (String method : HTTP_METHODS) {
                materializeSwaggerParameters(item.path(method).path("parameters"), file, scan);
            }
        }
    }

    private static void materializeSwaggerParameters(JsonNode parameters, Path file, ReferenceScan scan) throws IOException {
        if (!parameters.isArray()) {
            return;
        }
        for (JsonNode node : parameters) {
            if (!(node instanceof ObjectNode reference) || !reference.hasNonNull("$ref") || !scan.reachable().contains(reference)) {
                continue;
            }
            AddressedObject target = structuralReferences(
                    new AddressedObject(file, JsonPointer.empty(), reference), scan.documents()::get).getLast();
            if (!(target.node() instanceof ObjectNode parameter) || parameter.has("$ref")
                    || !parameter.path("name").isTextual() || !parameter.path("in").isTextual()) {
                continue;
            }
            ObjectNode copy = parameter.deepCopy();
            for (Reference nested : documentReferences(copy, true)) {
                URI uri = referenceUri(nested.value(), target.document().toString(), nested.location());
                if (!target.document().equals(file) && !uri.isAbsolute()
                        && uri.getRawAuthority() == null && !uri.getPath().startsWith("/")) {
                    Path document = uri.getPath().isEmpty() ? target.document()
                            : target.document().resolveSibling(uri.getPath()).normalize();
                    nested.node().put("$ref", new PathItemTarget(document, uri.getFragment(), nested.node()).referenceFrom(file));
                }
                scan.reachable().add(nested.node());
            }
            reference.removeAll();
            reference.setAll(copy);
            scan.rewrittenDocuments().add(file);
        }
    }

    private static Map<String, String> isolateInheritedParameters(
            JsonNode specification, Path mainPath, ReferenceScan scan, Set<String> overlays) throws IOException {
        Map<String, String> lookups = new LinkedHashMap<>();
        if (overlays.isEmpty() || !(specification.path("paths") instanceof ObjectNode paths)) {
            return lookups;
        }
        for (String path : overlays) {
            JsonNode local = paths.path(path).path("parameters");
            PathItemTarget inherited = local.isArray() ? null : scan.pathItems().get(paths.path(path));
            Set<ObjectNode> visited = Collections.newSetFromMap(new IdentityHashMap<>());
            while (!local.isArray() && inherited != null && visited.add(inherited.item())) {
                local = inherited.item().path("parameters");
                if (!local.isArray()) {
                    inherited = scan.pathItems().get(inherited.item());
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
                    scan.reachable().add(proxy);
                }
            }
            lookups.put(path, lookup);
        }
        return lookups;
    }

    private static void restoreInheritedParameters(OpenAPI api, Map<String, String> lookups) {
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

    private static Map<String, Set<String>> groupMethodsByPath(
            Set<SwaggerSpecificationParser.OperationLocation> selectedOperations) {
        Map<String, Set<String>> byPath = new LinkedHashMap<>();
        for (SwaggerSpecificationParser.OperationLocation location : selectedOperations) {
            byPath.computeIfAbsent(location.path(), ignored -> new HashSet<>()).add(location.method());
        }
        return byPath;
    }

    // Give each Path Item in an overlay its own lookup so Swagger reads its fields in their source file.
    private static Map<String, List<String>> isolateExternalPathItems(JsonNode specification, Path mainPath, ReferenceScan scan)
            throws IOException {
        Map<String, List<String>> references = new LinkedHashMap<>();
        if (specification.path("paths") instanceof ObjectNode paths) {
            Map<String, JsonNode> externalPaths = new LinkedHashMap<>();
            Set<ObjectNode> isolated = Collections.newSetFromMap(new IdentityHashMap<>());
            for (Map.Entry<String, JsonNode> entry : paths.properties()) {
                if (!entry.getKey().startsWith("/") || !(entry.getValue() instanceof ObjectNode item)) {
                    continue;
                }
                List<PathItemTarget> chain = pathItemChain(item, scan.pathItems());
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
                    scan.reachable().add(lookup);
                    lookups.add(lookupPath);
                    isolated.add(target.item());
                    scan.rewrittenDocuments().add(target.document());
                }
                isolated.add(item);
                scan.rewrittenDocuments().add(mainPath);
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

    private static void mergeExternalPathItems(OpenAPI api, Map<String, List<String>> references) {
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

    private static void resolveOperationBodies(OpenAPI api) {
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
        return resolveComponent(body, components.getRequestBodies(), "#/components/requestBodies/", RequestBody::get$ref);
    }

    static ApiResponse resolveResponse(ApiResponse response, Components components) {
        return resolveComponent(response, components.getResponses(), COMPONENT_RESPONSE_PREFIX, ApiResponse::get$ref);
    }

    private static boolean resolveLocalPathItems(JsonNode specification, Set<String> selectedPaths, String sourceName) {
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
                    merged.set(field.getKey(), field.getValue());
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
            location = JsonPointer.compile(referenceUri(ref, sourceName, location).getFragment());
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

    private static List<Reference> documentReferences(JsonNode document, boolean swagger) {
        List<Reference> refs = new ArrayList<>();
        findReferences(document, swagger, NodeKind.OBJECT, null, null, refs, null, JsonPointer.empty(), false);
        return refs.stream().filter(ref -> !ref.isScopedFragment()).toList();
    }

    private static List<Reference> operationReferences(
            JsonNode document, boolean swagger, Set<SwaggerSpecificationParser.OperationLocation> selectedOperations,
            Path source) {
        JsonNode paths = document.path("paths");
        if (selectedOperations == null) {
            return references(paths, swagger, NodeKind.PATH_MAP, null, null, null,
                    JsonPointer.empty().appendProperty("paths"), source);
        }
        List<Reference> refs = new ArrayList<>();
        groupMethodsByPath(selectedOperations).forEach((path, methods) ->
                refs.addAll(references(paths.path(path), swagger, NodeKind.PATH_ITEM, methods, null, null,
                        JsonPointer.empty().appendProperty("paths").appendProperty(path), source)));
        return refs;
    }

    private static JsonNode retainWebhooks(JsonNode document, Set<String> names) {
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

    private static List<Reference> references(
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

    private static void findReferences(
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
            } else if (value.isContainerNode()) {
                NodeKind child = kind.child(name);
                URI childBase = child == NodeKind.SCHEMA || child == NodeKind.SCHEMA_MAP ? resource : null;
                JsonPointer childLocation = location == null ? null : location.appendProperty(name);
                findReferences(value, swagger, child, methods, childBase, refs, resourceLocations,
                        childLocation, strictSchemaIds);
            }
        }
    }

    private static boolean isLiteralField(NodeKind kind, String name, JsonNode value, boolean swagger) {
        return !kind.isMap() && (name.startsWith("x-") || VALUE_FIELDS.contains(name)
                || kind == NodeKind.LINK && ("parameters".equals(name) || "requestBody".equals(name))
                || EXAMPLES.equals(name) && (swagger || value.isArray()));
    }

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
                URI id = tryResolveSchemaBase(base, object);
                if (id != null) {
                    ResourceOccurrence previous = resources.putIfAbsent(id, new ResourceOccurrence(object, path));
                    if (previous != null && previous.schema().equals(object)) {
                        String pointer = referenceWithinSchemaResource(scope, previous.pointer(), null);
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

    private static Map<URI, JsonPointer> schemaResourceLocations(JsonNode document) {
        Map<URI, JsonPointer> locations = new HashMap<>();
        NodeKind rootKind = document.has("openapi") || document.has("swagger") ? NodeKind.OBJECT : NodeKind.SCHEMA;
        findReferences(document, false, rootKind, null, null, null, locations, JsonPointer.empty(), false);
        return locations;
    }

    private static String referenceWithinSchemaResource(JsonPointer resource, JsonPointer target, String fragment) {
        if (resource == null || fragment != null && !fragment.isEmpty() && !fragment.startsWith("/")) {
            return null;
        }
        String scope = resource.toString();
        String location = target.toString();
        if (!location.startsWith(scope + "/")) {
            return null;
        }
        // Draft-07 validators can follow a pointer into $defs without indexing its resource IDs.
        String pointer = location.substring(scope.length()) + Objects.toString(fragment, "");
        try {
            return new URI(null, null, "", pointer).toASCIIString();
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException(e);
        }
    }

    // Swagger requires an object in media types and component schema entries.
    private static boolean normalizeBooleanSchemas(JsonNode node, NodeKind kind) {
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
                if (isLiteralField(kind, name, value, false)) {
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

    private enum NodeKind {
        OBJECT, NAMED_MAP, SCHEMA, SCHEMA_MAP, EXAMPLE, EXAMPLE_MAP, PATH_ITEM, PATH_MAP, LINK, LINK_MAP, RESPONSE, RESPONSE_MAP;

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
                    if (this == OBJECT && "responses".equals(name)) {
                        yield RESPONSE_MAP;
                    }
                    yield NAMED_OBJECTS.contains(name) ? NAMED_MAP : OBJECT;
                }
            };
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
                if (field.getValue().isContainerNode() && !isLiteralField(kind, name, field.getValue(), false)) {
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

    private static boolean composeSchemaReferences(List<Reference> references) {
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

    private static String externalAlias(JsonNode document, String reference) {
        Set<String> visited = new HashSet<>();
        String target = reference;
        while (target != null && target.startsWith("#/") && visited.add(target)) {
            JsonNode alias = document.at(URI.create(target).getFragment());
            target = alias.isObject() && alias.size() == 1 ? alias.path("$ref").textValue() : null;
        }
        return target == null || target.isEmpty() || target.startsWith("#") ? null : target;
    }

    private static ReferenceScan collectReferences(
            Path mainPath, JsonNode root, boolean swagger, ScanPurpose purpose, Map<Path, String> available,
            Set<SwaggerSpecificationParser.OperationLocation> selectedOperations) {
        Map<Path, JsonNode> documents = new LinkedHashMap<>();
        documents.put(mainPath, root);
        Map<Path, JsonNode> parsedCompanions = new HashMap<>();
        Map<URI, IndexedSchemaResource> companionResources = null;
        Map<Path, Map<URI, IndexedSchemaResource>> documentSchemaResources = new HashMap<>();
        Map<Path, Map<URI, JsonPointer>> schemaResources = new HashMap<>();
        Map<ObjectNode, ScopedSource> scopedSourcePaths = new IdentityHashMap<>();
        Set<ReferenceTarget> fragments = new HashSet<>();
        Map<ReferenceTarget, Set<String>> scannedPathItemMethods = new HashMap<>();
        Map<Path, Set<String>> webhooks = new HashMap<>();
        Map<Path, Set<JsonPointer>> referencedFragments = new HashMap<>();
        List<OpenApiRecursiveSchemas.Edge> schemaEdges = new ArrayList<>();
        Map<Path, List<Reference>> schemaReferences = new HashMap<>();
        Map<ObjectNode, PathItemTarget> pathItems = new IdentityHashMap<>();
        Map<ObjectNode, Set<String>> pathItemMethods = new IdentityHashMap<>();
        Map<ObjectNode, String> aliases = new IdentityHashMap<>();
        Map<ObjectNode, ObjectNode> localResponses = new IdentityHashMap<>();
        Set<Path> rewrittenDocuments = new HashSet<>();
        Set<ObjectNode> reachable = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<ObjectNode> unresolvedExamples = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<DocumentReference> pending = new ArrayDeque<>();
        boolean discoveringRoot = purpose == ScanPurpose.ROOT_DISCOVERY;
        boolean openApi31 = root.path("openapi").asText().startsWith("3.1") || root.path("openapi").asText().startsWith("3.2");
        Map<Path, Map<JsonPointer, ParameterIdentity>> shadowed = selectedOperations == null ? Map.of()
                : shadowedParameters(mainPath, root, groupMethodsByPath(selectedOperations), path ->
                        path.equals(mainPath) ? root : parsedCompanions.computeIfAbsent(path, key -> {
                            String text = available.get(key);
                            return text == null ? null : DeserializationUtils.deserializeIntoTree(text, key.toString());
                        }));
        List<Reference> roots = discoveringRoot ? documentReferences(root, swagger)
                : operationReferences(root, swagger, selectedOperations, mainPath);
        roots.stream().filter(ref -> !isShadowed(ref.location(), shadowed.get(mainPath)))
                .forEach(ref -> pending.add(new DocumentReference(mainPath, ref)));
        boolean external = false;
        while (!pending.isEmpty()) {
            DocumentReference next = pending.remove();
            Path path = next.document();
            Reference current = next.reference();
            String reference = current.value();
            URI originalUri = referenceUri(reference, path.toString(), current.location());
            URI lookupBase = null;
            URI resolvedUri = null;
            if (openApi31 && current.kind() == NodeKind.SCHEMA) {
                lookupBase = (current.resourceBase() == null
                        ? documentUri(path) : documentUri(path).resolve(current.resourceBase())).normalize();
                if (originalUri.getScheme() == null && originalUri.getRawAuthority() == null
                        && (originalUri.getRawPath() == null || originalUri.getRawPath().isEmpty())
                        && originalUri.getRawQuery() == null && originalUri.getRawFragment() != null) {
                    resolvedUri = URI.create(withoutFragment(lookupBase) + "#" + originalUri.getRawFragment());
                } else {
                    resolvedUri = lookupBase.resolve(originalUri).normalize();
                }
            }
            boolean example = current.kind() == NodeKind.EXAMPLE;
            boolean local = false;
            URI uri = originalUri;
            Path target = null;
            String pointer = null;
            boolean resolvedByResourceIndex = false;
            boolean missingPhysical = false;
            if (openApi31 && current.kind() == NodeKind.SCHEMA
                    && (!reference.startsWith("#") || current.isScopedFragment())) {
                Map<URI, IndexedSchemaResource> embeddedResources = documentSchemaResources.computeIfAbsent(
                        path, key -> indexDocumentSchemaResources(key, documents.get(key)));
                URI resourceId = withoutFragment(resolvedUri);
                IndexedSchemaResource embedded = embeddedResources.get(resourceId);
                if (embedded != null && (!embedded.pointer().matches()
                        || current.isScopedFragment() || !resourceId.equals(lookupBase))) {
                    String resolvedPointer = resolveIndexedPointer(embedded, resolvedUri.getFragment());
                    if (resolvedPointer != null) {
                        target = embedded.document();
                        pointer = resolvedPointer.isEmpty() ? null : resolvedPointer;
                        local = target.equals(path);
                        resolvedByResourceIndex = true;
                    }
                }
            }
            if (!resolvedByResourceIndex) {
                if (current.resourceBase() != null) {
                    URI scoped = current.resourceBase().resolve(originalUri).normalize();
                    if (scoped.equals(current.resourceBase()) || withoutFragment(scoped).equals(current.resourceBase())) {
                        reference = "#" + Objects.toString(scoped.getRawFragment(), "");
                        uri = URI.create(reference);
                        if (!discoveringRoot) {
                            current.node().put("$ref", reference);
                            rewrittenDocuments.add(path);
                        }
                    } else if (!scoped.isAbsolute() && scoped.getAuthority() == null && !scoped.getPath().startsWith("/")) {
                        reference = scoped.toString();
                        uri = scoped;
                        if (!discoveringRoot) {
                            current.node().put("$ref", reference);
                            rewrittenDocuments.add(path);
                        }
                    }
                }
                local = reference.startsWith("#");
                boolean workspaceFile = !uri.isAbsolute() && uri.getAuthority() == null && !uri.getPath().startsWith("/");
                target = local ? path : workspaceFile ? path.resolveSibling(uri.getPath()).normalize() : null;
                pointer = uri.getFragment();
                missingPhysical = target == null || !available.containsKey(target) && !documents.containsKey(target);
                boolean anchorFragment = !missingPhysical && openApi31 && current.kind() == NodeKind.SCHEMA
                        && pointer != null && !pointer.isEmpty() && !pointer.startsWith("/");
                if (openApi31 && current.kind() == NodeKind.SCHEMA && (missingPhysical || anchorFragment)) {
                    if (companionResources == null) {
                        companionResources = indexCompanionSchemaResources(
                                mainPath, available, documents, parsedCompanions, documentSchemaResources);
                    }
                    IndexedSchemaResource resource = companionResources.get(withoutFragment(resolvedUri));
                    if (resource == null && local) {
                        Map<URI, IndexedSchemaResource> embeddedResources = documentSchemaResources.computeIfAbsent(
                                path, key -> indexDocumentSchemaResources(key, documents.get(key)));
                        resource = embeddedResources.get(withoutFragment(resolvedUri));
                    }
                    if (resource != null) {
                        String resolvedPointer = resolveIndexedPointer(resource, resolvedUri.getFragment());
                        if (resolvedPointer != null) {
                            target = resource.document();
                            pointer = resolvedPointer.isEmpty() ? null : resolvedPointer;
                            local = target.equals(path);
                            resolvedByResourceIndex = true;
                            missingPhysical = false;
                        }
                    }
                }
            }
            if (missingPhysical) {
                if (discoveringRoot) {
                    continue;
                }
                if (example) {
                    unresolvedExamples.add(current.node());
                    continue;
                }
                if (target == null) {
                    throw new SpecificationParserException("Reference '" + sanitizeReferenceForMessage(reference)
                            + "' in '" + path + "' must point to an uploaded source file");
                }
                throw new SpecificationParserException("Missing OpenAPI source file '" + target + "' referenced by '" + path + "'");
            }
            Path resolvedTarget = target;
            if (!documents.containsKey(resolvedTarget)) {
                JsonNode document = parsedCompanions.get(resolvedTarget);
                if (document == null) {
                    String source = available.get(resolvedTarget);
                    try {
                        document = DeserializationUtils.deserializeIntoTree(source, resolvedTarget.toString());
                    } catch (RuntimeException e) {
                        if (example) {
                            unresolvedExamples.add(current.node());
                            continue;
                        }
                        throw e;
                    }
                }
                if (document == null || document.isNull()) {
                    if (example) {
                        unresolvedExamples.add(current.node());
                        continue;
                    }
                    throw new SpecificationParserException("Empty OpenAPI source file '" + resolvedTarget + "'");
                }
                documents.put(resolvedTarget, document);
                if (!discoveringRoot && openApi31 && normalizeBooleanSchemas(document, NodeKind.OBJECT)) {
                    rewrittenDocuments.add(resolvedTarget);
                }
                if (discoveringRoot) {
                    documentReferences(document, swagger).forEach(ref -> pending.add(new DocumentReference(resolvedTarget, ref)));
                }
            }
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
                    continue;
                }
                if (!example) {
                    throw new SpecificationParserException("Cannot resolve OpenAPI reference '"
                            + sanitizeReferenceForMessage(reference) + "' in '" + path + "'");
                }
                unresolvedExamples.add(current.node());
                continue;
            }
            reachable.add(current.node());
            if (fragment != null) {
                referencedFragments.computeIfAbsent(resolvedTarget, ignored -> new HashSet<>()).add(fragment);
            }
            external |= !local;
            if (!discoveringRoot && openApi31 && current.kind() == NodeKind.SCHEMA) {
                recordSchemaEdge(schemaEdges, path, current, target, fragment, referencedNode);
            }
            if (!discoveringRoot && openApi31 && current.kind() == NodeKind.SCHEMA
                    && (resolvedByResourceIndex || !local && current.resourceBase() != null)) {
                String suffix = resolvedByResourceIndex
                        ? pointerFragment(pointer)
                        : uri.getRawFragment() == null ? "" : "#" + uri.getRawFragment();
                scopedSourcePaths.put(current.node(), new ScopedSource(target, suffix));
                if (resolvedByResourceIndex) {
                    rewrittenDocuments.add(path);
                }
            }
            if (!discoveringRoot && !swagger && local && current.kind() == NodeKind.RESPONSE
                    && referencedNode instanceof ObjectNode response) {
                localResponses.put(current.node(), response);
                if (!isResponseComponentReference(reference)) {
                    rewrittenDocuments.add(path);
                }
            }
            if (!discoveringRoot && current.kind() == NodeKind.PATH_ITEM && referencedNode instanceof ObjectNode item) {
                pathItems.put(current.node(), new PathItemTarget(target, pointer, item));
                if (current.methods() != null) {
                    pathItemMethods.computeIfAbsent(item, ignored -> new HashSet<>()).addAll(current.methods());
                }
            }
            if (!discoveringRoot && local && !path.equals(mainPath) && fragment != null) {
                String alias = externalAlias(document, reference);
                if (alias != null) {
                    aliases.put(current.node(), alias);
                    rewrittenDocuments.add(path);
                }
            }
            ReferenceTarget targetKey = new ReferenceTarget(target, pointer, current.kind());
            boolean shouldScan = false;
            Set<String> methodsToScan = null;
            if (fragment != null || !local) {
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
                URI resource = !swagger && current.kind() == NodeKind.SCHEMA ? enclosingSchemaBase(document, fragment) : null;
                Map<URI, JsonPointer> locations = openApi31
                        ? schemaResources.computeIfAbsent(target, key -> schemaResourceLocations(documents.get(key))) : null;
                JsonPointer location = fragment == null ? JsonPointer.empty() : fragment;
                references(referencedNode, swagger, current.kind(), methodsToScan, resource, locations, location, resolvedTarget)
                        .stream()
                        .filter(ref -> current.kind() != NodeKind.PATH_ITEM
                                || !isShadowed(ref.location(), shadowed.get(resolvedTarget)))
                        .forEach(ref -> pending.add(new DocumentReference(resolvedTarget, ref)));
            }
            if (current.kind() == NodeKind.SCHEMA && current.node().size() > 1) {
                schemaReferences.computeIfAbsent(path, ignored -> new ArrayList<>()).add(current);
            }
        }
        // The Swagger resolver can retain a local alias as an invalid reference after bundling.
        aliases.forEach((node, target) -> node.put("$ref", target));
        materializeLocalResponses(localResponses, openApi31);
        if (selectedOperations != null) {
            documents.forEach((path, document) -> documentReferences(document, swagger).stream()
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
                if (explicitTargets.stream().anyMatch(target -> isInside(target, location))) {
                    return;
                }
                if (document.at(location) instanceof ObjectNode parameter) {
                    // Keep the JSON Pointer address and identity while the source no longer needs this parameter's schema.
                    parameter.removeAll().put("name", identity.name()).put("in", identity.location()).putObject("schema");
                    rewrittenDocuments.add(path);
                }
            });
        });
        return new ReferenceScan(external, documents, webhooks, schemaReferences,
                reachable, unresolvedExamples, rewrittenDocuments, pathItems, pathItemMethods,
                schemaResources, scopedSourcePaths, referencedFragments, schemaEdges);
    }

    private static Map<Path, Map<JsonPointer, ParameterIdentity>> shadowedParameters(
            Path mainPath, JsonNode root, Map<String, Set<String>> methodsByPath, Function<Path, JsonNode> source) {
        Map<ParameterAddress, ParameterIdentity> shadowed = new HashMap<>();
        Set<ParameterAddress> needed = new HashSet<>();
        methodsByPath.forEach((path, methods) -> {
            JsonPointer pointer = JsonPointer.empty().appendProperty("paths").appendProperty(path);
            List<AddressedObject> chain = structuralReferences(new AddressedObject(mainPath, pointer, root.at(pointer)), source);
            var parameters = chain.stream().filter(item -> item.node().path("parameters").isArray()).findFirst();
            if (parameters.isEmpty()) {
                return;
            }
            AddressedObject inherited = parameters.get();
            Map<String, Set<ParameterIdentity>> overrides = new HashMap<>();
            for (String method : methods) {
                var operation = chain.stream().filter(item -> item.node().has(method)).findFirst();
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
        var chain = new ArrayList<AddressedObject>();
        Set<ParameterAddress> visited = new HashSet<>();
        chain.add(item);
        while (item.node().path("$ref").isTextual()) {
            URI uri = referenceUri(item.node().path("$ref").asText(), item.document().toString(), item.pointer());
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

    private static boolean isShadowed(JsonPointer pointer, Map<JsonPointer, ParameterIdentity> parameters) {
        return pointer != null && parameters != null && parameters.keySet().stream().anyMatch(path -> isInside(pointer, path));
    }

    private static boolean isInside(JsonPointer pointer, JsonPointer parent) {
        return pointer.equals(parent) || pointer.toString().startsWith(parent + "/");
    }

    private record AddressedObject(Path document, JsonPointer pointer, JsonNode node) {}

    private record ParameterAddress(Path document, JsonPointer pointer) {}

    private record ParameterIdentity(String name, String location) {}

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

    private static URI enclosingSchemaBase(JsonNode document, JsonPointer fragment) {
        URI base = null;
        for (JsonPointer pointer = fragment; pointer != null && !pointer.matches(); pointer = pointer.tail()) {
            base = resolveSchemaBase(base, document);
            document = document.isArray() ? document.path(pointer.getMatchingIndex()) : document.path(pointer.getMatchingProperty());
        }
        return base;
    }

    private static URI resolveSchemaBase(URI parent, JsonNode schema) {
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

    private static URI tryResolveSchemaBase(URI parent, JsonNode schema) {
        try {
            return resolveSchemaBase(parent, schema);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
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

    private static URI withoutFragment(URI uri) {
        String value = uri.toString();
        int fragment = value.indexOf('#');
        return fragment < 0 ? uri : URI.create(value.substring(0, fragment));
    }

    private enum ScanPurpose {
        ROOT_DISCOVERY,
        OPERATION_EXTRACTION
    }

    private static Map<URI, IndexedSchemaResource> indexDocumentSchemaResources(Path file, JsonNode document) {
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

    private static URI referenceUri(String reference, String sourceName, JsonPointer location) {
        try {
            return URI.create(reference);
        } catch (IllegalArgumentException e) {
            String field = location == null ? "" : " at '" + location.appendProperty("$ref") + "'";
            throw new SpecificationParserException("Invalid OpenAPI reference syntax" + field + " in '"
                    + sourceName + "'. Correct the reference and retry.");
        }
    }

    private static boolean isResponseComponentReference(String reference) {
        return reference.startsWith(COMPONENT_RESPONSE_PREFIX) && reference.indexOf('%') < 0
                && reference.indexOf('/', COMPONENT_RESPONSE_PREFIX.length()) < 0;
    }

    private static void materializeLocalResponses(Map<ObjectNode, ObjectNode> references, boolean allowSiblings) {
        references.forEach((source, target) -> {
            if (isResponseComponentReference(source.path("$ref").asText())) {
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

    private static Map<URI, IndexedSchemaResource> indexCompanionSchemaResources(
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

    private static Map<Path, String> indexSourcesByPath(
            Collection<SpecificationSource> sources, boolean skipNullSource) {
        Map<Path, String> indexed = new LinkedHashMap<>();
        for (SpecificationSource source : sources) {
            if (skipNullSource && source.getSource() == null) {
                continue;
            }
            Path path = relativePath(source.getName());
            if (indexed.containsKey(path)) {
                throw new SpecificationParserException(
                        "More than one OpenAPI source uses the path " + path
                                + ". Remove or rename a duplicate and upload the files again.");
            }
            indexed.put(path, source.getSource());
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
                    URI resolved = withoutFragment(base.resolve(URI.create(node.path("$id").asText())).normalize());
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
            if (isLiteralField(kind, name, value, false) || !value.isContainerNode()) {
                continue;
            }
            indexSchemaResourceTree(file, value, kind.child(name), activeBase, activeAnchors,
                    location.appendProperty(name), indexed);
        }
    }

    private static String resolveIndexedPointer(IndexedSchemaResource resource, String fragment) {
        if (fragment == null || fragment.isEmpty()) {
            return resource.pointer().toString();
        }
        if (fragment.startsWith("/")) {
            return resource.pointer().toString() + fragment;
        }
        JsonPointer anchor = resource.anchors().get(fragment);
        return anchor == null ? null : anchor.toString();
    }

    private static URI documentUri(Path path) {
        String normalized = path.toString().replace('\\', '/');
        try {
            return VIRTUAL_ROOT_URI.resolve(new URI(null, null, normalized, null));
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Invalid OpenAPI source path '" + path + "'", e);
        }
    }

    private static String pointerFragment(String pointer) {
        if (pointer == null || pointer.isEmpty()) {
            return "";
        }
        try {
            return new URI(null, null, "", pointer).toASCIIString();
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException(e);
        }
    }

    private record IndexedSchemaResource(Path document, JsonPointer pointer, Map<String, JsonPointer> anchors) {
    }

    private record ReferenceScan(
            boolean hasExternalReferences, Map<Path, JsonNode> documents, Map<Path, Set<String>> webhooks,
            Map<Path, List<Reference>> schemaReferences,
            Set<ObjectNode> reachable, Set<ObjectNode> unresolvedExamples,
            Set<Path> rewrittenDocuments, Map<ObjectNode, PathItemTarget> pathItems,
            Map<ObjectNode, Set<String>> pathItemMethods,
            Map<Path, Map<URI, JsonPointer>> schemaResources, Map<ObjectNode, ScopedSource> scopedSourcePaths,
            Map<Path, Set<JsonPointer>> referencedFragments, List<OpenApiRecursiveSchemas.Edge> schemaEdges) {
    }

    private record ScopedSource(Path document, String fragment) {
    }

    private record PathItemTarget(Path document, String pointer, ObjectNode item) {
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

    private record DocumentReference(Path document, Reference reference) {
    }

    private static final class InvalidSchemaId extends RuntimeException {
        private final String location;

        private InvalidSchemaId(String location) {
            this.location = location;
        }
    }

    private record Reference(ObjectNode node, String value, NodeKind kind, URI resourceBase, Set<String> methods,
                             JsonPointer location) {
        boolean isScopedFragment() {
            return resourceBase != null && value.startsWith("#");
        }
    }

    private record ReferenceTarget(Path path, String pointer, NodeKind kind) {
    }

    private static Path relativePath(String name) {
        Path path = Path.of(name).normalize();
        if (path.isAbsolute() || path.startsWith("..") || path.toString().isEmpty()) {
            throw new SpecificationParserException("Invalid OpenAPI source file name '" + name + "'");
        }
        return path;
    }
}
