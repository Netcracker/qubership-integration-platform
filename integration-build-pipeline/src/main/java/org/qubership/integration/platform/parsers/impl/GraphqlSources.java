package org.qubership.integration.platform.parsers.impl;

import graphql.language.Document;
import graphql.language.ObjectTypeDefinition;
import graphql.language.ObjectTypeExtensionDefinition;
import graphql.language.SchemaDefinition;
import graphql.language.SchemaExtensionDefinition;
import graphql.language.SourceLocation;
import graphql.parser.InvalidSyntaxException;
import graphql.parser.ParserEnvironment;
import graphql.parser.ParserOptions;
import org.qubership.integration.platform.codegen.graphql.configuration.GraphQLCodegenConfiguration;
import org.qubership.integration.platform.io.model.exportimport.ExportImportConstants;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.SpecificationSource;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.qubership.integration.platform.parsers.impl.GraphqlSpecificationParser.MUTATION_NAME;
import static org.qubership.integration.platform.parsers.impl.GraphqlSpecificationParser.QUERY_NAME;
import static org.qubership.integration.platform.parsers.impl.GraphqlSpecificationParser.SUBSCRIPTION_NAME;

public final class GraphqlSources {
    private static final String INVALID_SDL = "Invalid GraphQL SDL in '%s'%s: %s";

    private GraphqlSources() {
    }

    public static Document parse(graphql.parser.Parser parser, ParserOptions options, String text, String name) {
        ParserEnvironment environment = ParserEnvironment.newParserEnvironment()
                .document(text == null ? "" : text).parserOptions(options).build();
        try {
            return parser.parseDocument(environment);
        } catch (InvalidSyntaxException e) {
            if (name == null) {
                throw e;
            }
            SourceLocation location = e.getLocation();
            String position = location == null ? "" : " at line " + location.getLine() + ", column " + location.getColumn();
            throw new SpecificationParserException(INVALID_SDL.formatted(name, position, e.getMessage()), e);
        }
    }

    public static String selectUploadRoot(Collection<SpecificationSource> sources) {
        return selectUploadRoot(sources, GraphQLCodegenConfiguration.graphqlOperationParserOptions());
    }

    public static String selectUploadRoot(Collection<SpecificationSource> sources, ParserOptions options) {
        List<SpecificationSource> sdlSources = filterSdlSources(sources, SpecificationSource::getName);
        List<SpecificationSource> candidates = sdlSources.stream()
                .filter(SpecificationSource::isMainSource)
                .toList();
        if (candidates.size() < 2) {
            return candidates.stream().findFirst().or(() -> sdlSources.stream().findFirst())
                    .map(SpecificationSource::getName)
                    .orElseThrow(() -> new SpecificationParserException("Missing GraphQL source file"));
        }
        graphql.parser.Parser parser = new graphql.parser.Parser();
        Map<SpecificationSource, Document> documents = new LinkedHashMap<>();
        for (SpecificationSource candidate : candidates) {
            documents.put(candidate, parse(parser, options, candidate.getSource(), candidate.getName()));
        }
        List<SpecificationSource> roots = candidates.stream()
                .filter(candidate -> documents.get(candidate).getDefinitionsOfType(SchemaDefinition.class).stream()
                        .anyMatch(definition -> !(definition instanceof SchemaExtensionDefinition)))
                .toList();
        if (roots.isEmpty()) {
            Map<String, String> rootTypes = operationRootTypes(List.copyOf(documents.values()));
            roots = List.of(QUERY_NAME, MUTATION_NAME, SUBSCRIPTION_NAME).stream()
                    .map(role -> candidates.stream().filter(candidate ->
                            documents.get(candidate).getDefinitionsOfType(ObjectTypeDefinition.class).stream()
                                    .anyMatch(type -> !(type instanceof ObjectTypeExtensionDefinition)
                                            && type.getName().equals(rootTypes.get(role))))
                            .toList())
                    .filter(matches -> !matches.isEmpty())
                    .findFirst()
                    .orElseGet(List::of);
        }
        if (roots.size() > 1) {
            String filesList = roots.stream()
                    .map(SpecificationSource::getName)
                    .collect(Collectors.joining(", "));
            throw new SpecificationParserException(
                    "The upload contains more than one GraphQL schema root (" + filesList
                            + "). Upload each schema and its source files separately.");
        }
        return roots.size() == 1 ? roots.getFirst().getName() : candidates.getFirst().getName();
    }

    public static String composeSources(Collection<SpecificationSource> sources) {
        if (sources == null || sources.isEmpty()) {
            return "";
        }
        List<SpecificationSource> sdlSources = filterSdlSources(sources, SpecificationSource::getName);
        List<SpecificationSource> markedRoots = sdlSources.stream()
                .filter(SpecificationSource::isMainSource)
                .toList();
        if (markedRoots.size() > 1) {
            String text = markedRoots.getFirst().getSource();
            return text == null ? "" : text;
        }
        SpecificationSource root = markedRoots.isEmpty() ? sdlSources.getFirst() : markedRoots.getFirst();
        return orderedSources(sdlSources, root).stream()
                .map(SpecificationSource::getSource)
                .filter(text -> text != null && !text.isBlank())
                .collect(Collectors.joining("\n\n"));
    }

    public static <T> List<T> orderedSources(
            Collection<T> sources, T root) {
        if (sources == null || sources.isEmpty()) {
            return List.of();
        }
        List<T> ordered = new ArrayList<>(sources.size());
        if (root != null) {
            ordered.add(root);
        }
        for (T source : sources) {
            if (source != null && source != root) {
                ordered.add(source);
            }
        }
        return ordered;
    }

    static SpecificationSource selectRoot(Collection<SpecificationSource> sources) {
        List<SpecificationSource> roots = sources.stream().filter(SpecificationSource::isMainSource).toList();
        if (roots.size() > 1) {
            throw new SpecificationParserException(ExportImportConstants.MULTIPLE_MAIN_SOURCES_ERROR_MESSAGE);
        }
        return roots.isEmpty() ? sources.stream().findFirst().orElse(null) : roots.getFirst();
    }

    private static boolean isGraphqlSource(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return false;
        }
        String lower = fileName.trim().toLowerCase(Locale.ROOT);
        return lower.endsWith(".graphql") || lower.endsWith(".graphqls") || lower.endsWith(".gql");
    }

    public static <T> List<T> filterSdlSources(Collection<T> sources, Function<T, String> nameExtractor) {
        if (sources == null || sources.isEmpty()) {
            return List.of();
        }
        List<T> sdlSources = sources.stream()
                .filter(source -> source != null && isGraphqlSource(nameExtractor.apply(source)))
                .toList();
        return sdlSources.isEmpty() ? sources.stream().filter(Objects::nonNull).toList() : sdlSources;
    }

    public static Map<String, String> operationRootTypes(List<Document> documents) {
        Map<String, String> declaredRoots = new HashMap<>();
        List<SchemaDefinition> schemas = documents.stream()
                .flatMap(document -> document.getDefinitionsOfType(SchemaDefinition.class).stream())
                .toList();
        if (schemas.stream().allMatch(SchemaExtensionDefinition.class::isInstance)) {
            declaredRoots.putAll(Map.of(QUERY_NAME, "Query", MUTATION_NAME, "Mutation", SUBSCRIPTION_NAME, "Subscription"));
        }
        for (SchemaDefinition definition : schemas) {
            if (!(definition instanceof SchemaExtensionDefinition)) {
                definition.getOperationTypeDefinitions()
                        .forEach(root -> declaredRoots.put(root.getName(), root.getTypeName().getName()));
            }
        }
        for (SchemaDefinition definition : schemas) {
            if (definition instanceof SchemaExtensionDefinition) {
                definition.getOperationTypeDefinitions()
                        .forEach(root -> declaredRoots.put(root.getName(), root.getTypeName().getName()));
            }
        }

        return declaredRoots;
    }
}
