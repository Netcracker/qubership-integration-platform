package org.qubership.integration.platform.parsers.impl;

import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.models.Swagger;
import io.swagger.parser.SwaggerParser;
import io.swagger.parser.SwaggerResolver;
import io.swagger.parser.util.DeserializationUtils;
import io.swagger.parser.util.SwaggerDeserializationResult;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.parser.OpenAPIResolver;
import io.swagger.v3.parser.converter.SwaggerConverter;
import io.swagger.v3.parser.core.extensions.SwaggerParserExtension;
import io.swagger.v3.parser.core.models.ParseOptions;
import io.swagger.v3.parser.core.models.SwaggerParseResult;
import org.apache.commons.io.FileUtils;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.SpecificationSource;
import org.qubership.integration.platform.parsers.impl.OpenApiNodes.NodeKind;
import org.qubership.integration.platform.parsers.impl.OpenApiNodes.Reference;
import org.qubership.integration.platform.parsers.impl.OpenApiReferenceScanner.ScanPurpose;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

final class OpenApiSourceFiles {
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
            OpenApiReferenceScan scan = OpenApiReferenceScanner.collectReferences(path, document, swagger, ScanPurpose.ROOT_DISCOVERY, available, null);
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
            Map<String, Set<String>> selectedOperations) throws IOException {
        if (specification == null) {
            return parser.readContents(parseableText, null, new ParseOptions()).getOpenAPI();
        }
        Set<String> selectedPaths = selectedOperations == null ? null : selectedOperations.keySet();
        boolean pathsMerged = OpenApiPathItems.resolveLocalPathItems(specification, selectedPaths, main.getName());
        boolean swagger = specification.hasNonNull("swagger");
        String openApiVersion = specification.path("openapi").asText();
        boolean supportsReferenceSiblings = openApiVersion.startsWith("3.1") || openApiVersion.startsWith("3.2");
        boolean booleanSchemasNormalized = supportsReferenceSiblings && OpenApiSchemaNormalizer.normalizeBooleanSchemas(specification, NodeKind.OBJECT);
        if (!requireReferencedFiles && sources.size() == 1) {
            List<Reference> references = swagger ? List.of() : OpenApiNodes.documentReferences(specification, false);
            boolean promoted = OpenApiSchemaNormalizer.promoteLocalSchemas(specification, references);
            boolean composed = supportsReferenceSiblings && OpenApiSchemaNormalizer.composeSchemaReferences(references);
            String text = pathsMerged || promoted || composed || booleanSchemasNormalized ? specification.toString() : parseableText;
            return parser.readContents(text, null, new ParseOptions()).getOpenAPI();
        }
        Map<Path, String> available = indexSourcesByPath(sources, true);
        Path mainPath = relativePath(main.getName());
        OpenApiReferenceScan scan = OpenApiReferenceScanner.collectReferences(
                mainPath, specification, swagger, ScanPurpose.OPERATION_EXTRACTION, available, selectedOperations);
        if (!swagger && OpenApiSchemaNormalizer.promoteLocalSchemas(specification, scan.schemas().referencesIn(mainPath))) {
            scan.markRewritten(mainPath);
        }
        boolean inheritParameters = swagger && specification.path("paths").valueStream().anyMatch(path -> path.has("parameters"));
        if (!inheritParameters && !scan.hasExternalReferences() && scan.schemas().scopedSources().isEmpty()) {
            boolean composed = supportsReferenceSiblings && OpenApiSchemaNormalizer.composeSchemaReferences(scan.schemas().referencesIn(mainPath));
            String text = pathsMerged || composed || booleanSchemasNormalized || scan.rewrittenDocuments().contains(mainPath)
                    ? specification.toString() : parseableText;
            return parser.readContents(text, null, new ParseOptions()).getOpenAPI();
        }

        if (selectedOperations != null && !supportsReferenceSiblings) {
            OpenApiPathItems.selectMethods(specification, mainPath, scan, selectedOperations);
        }
        Map<String, List<String>> externalPathItems = OpenApiPathItems.isolateExternalPathItems(specification, mainPath, scan);
        Map<String, String> inheritedParameters = swagger
                ? SwaggerParameters.isolateInheritedParameters(specification, mainPath, scan, externalPathItems.keySet()) : Map.of();
        if (swagger) {
            SwaggerParameters.materializeSwaggerParameters(scan);
        }
        // OpenAPI 3.1 resolves uploaded documents by URI in memory. Only the older parsers read files.
        Path directory = supportsReferenceSiblings
                ? Path.of(System.getProperty("java.io.tmpdir"), "openapi-" + UUID.randomUUID())
                : Files.createTempDirectory("openapi-");
        try {
            OpenApiRecursiveSchemas recursive = OpenApiRecursiveSchemas.prepare(
                    specification, directory, scan.schemas().edges(), scan.references().reachable());
            Map<URI, JsonNode> resolutionSources = stageSources(
                    directory, mainPath, scan, available, parseableText, swagger, supportsReferenceSiblings,
                    pathsMerged || booleanSchemasNormalized);
            SwaggerParseResult parsed = parseStaged(parser, directory.resolve(mainPath), swagger, supportsReferenceSiblings, resolutionSources);
            OpenAPI api = recursive.restore(parsed.getOpenAPI());
            OpenApiPathItems.mergeExternalPathItems(api, externalPathItems);
            SwaggerParameters.restoreInheritedParameters(api, inheritedParameters);
            OpenApiPathItems.resolveOperationBodies(api);
            return api;
        } finally {
            if (!supportsReferenceSiblings) {
                FileUtils.deleteDirectory(directory.toFile());
            }
        }
    }

    private static Map<URI, JsonNode> stageSources(
            Path directory, Path mainPath, OpenApiReferenceScan scan, Map<Path, String> available,
            String parseableText, boolean swagger, boolean supportsReferenceSiblings, boolean rootChanged) throws IOException {
        Map<URI, JsonNode> resolutionSources = new LinkedHashMap<>();
        scan.schemas().resolveScopedSources(directory);
        for (Map.Entry<Path, JsonNode> entry : scan.documents().entrySet()) {
            Path path = entry.getKey();
            Path file = directory.resolve(path);
            JsonNode document = entry.getValue();
            JsonNode projected = OpenApiNodes.retainWebhooks(document, scan.references().webhooks().getOrDefault(path, Set.of()));
            // Swagger resolves references throughout each file, including unused components.
            boolean collectResources = supportsReferenceSiblings && (projected.has("openapi") || projected.has("swagger"));
            Map<URI, JsonPointer> locations = collectResources ? new HashMap<>() : null;
            List<Reference> inactiveReferences = OpenApiNodes.documentReferences(projected, swagger, locations).stream()
                    .filter(scan.references()::inactive)
                    .toList();
            inactiveReferences.forEach(ref -> ref.node().remove("$ref"));
            boolean composed = supportsReferenceSiblings
                    && OpenApiSchemaNormalizer.composeSchemaReferences(scan.schemas().referencesIn(path));
            boolean changed = projected != document || !inactiveReferences.isEmpty() || composed
                    || scan.rewrittenDocuments().contains(path)
                    || path.equals(mainPath) && rootChanged;
            if (supportsReferenceSiblings) {
                resolutionSources.put(file.toUri(), projected);
                if (!collectResources) {
                    locations = OpenApiSchemaResources.schemaResourceLocations(projected);
                }
                locations.putAll(scan.schemas().resources().getOrDefault(path, Map.of()));
                locations.forEach((base, pointer) -> {
                    JsonNode resource = projected.at(pointer);
                    if (!resource.isMissingNode()) {
                        resolutionSources.putIfAbsent(file.toUri().resolve(base).normalize(), resource);
                    }
                });
            } else {
                String original = path.equals(mainPath) ? parseableText : available.get(path);
                Files.createDirectories(file.getParent());
                Files.writeString(file, changed ? projected.toString() : original);
            }
        }
        return resolutionSources;
    }

    private static SwaggerParseResult parseStaged(SwaggerParserExtension parser, Path location, boolean swagger,
                                                   boolean supportsReferenceSiblings, Map<URI, JsonNode> resolutionSources) {
        ParseOptions options = new ParseOptions();
        SwaggerParseResult parsed;
        if (supportsReferenceSiblings) {
            URI rootLocation = location.toUri();
            parsed = parser.readContents(resolutionSources.get(rootLocation).toString(), null, options);
            OpenApi31SourceDereferencer.resolve(parsed, rootLocation, options, resolutionSources);
        } else {
            String stagedRoot = location.toString().replace('\\', '/');
            if (swagger) {
                SwaggerDeserializationResult result = new SwaggerParser().readWithInfo(stagedRoot, List.of(), false);
                if (result.getSwagger() != null) {
                    SwaggerResolver.Settings settings = new SwaggerResolver.Settings().addParametersToEachOperation(false);
                    Swagger resolved = new SwaggerResolver(result.getSwagger(), List.of(), stagedRoot, settings).resolve();
                    SwaggerParameters.inheritSwaggerParameters(resolved);
                }
                parsed = new SwaggerConverter().convert(result);
            } else {
                parsed = parser.readLocation(stagedRoot, null, options);
                if (parsed.getOpenAPI() != null) {
                    // Resolve parameter references before the operation reader applies overrides by name and location.
                    OpenAPIResolver.Settings settings = new OpenAPIResolver.Settings().addParametersToEachOperation(false);
                    options.setResolve(true);
                    new OpenAPIResolver(parsed.getOpenAPI(), List.of(), stagedRoot, settings, options).resolve(parsed);
                }
            }
        }
        return parsed;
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

    private static Path relativePath(String name) {
        Path path = Path.of(name).normalize();
        if (path.isAbsolute() || path.startsWith("..") || path.toString().isEmpty()) {
            throw new SpecificationParserException("Invalid OpenAPI source file name '" + name + "'");
        }
        return path;
    }
}
