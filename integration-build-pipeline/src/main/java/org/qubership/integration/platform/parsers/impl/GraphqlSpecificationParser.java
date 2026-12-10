/*
 * Copyright 2024-2025 NetCracker Technology Corporation
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.qubership.integration.platform.parsers.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import graphql.language.AstPrinter;
import graphql.language.Document;
import graphql.language.FieldDefinition;
import graphql.language.ObjectTypeDefinition;
import graphql.language.ObjectTypeExtensionDefinition;
import graphql.language.SchemaDefinition;
import graphql.language.SchemaExtensionDefinition;
import graphql.parser.InvalidSyntaxException;
import graphql.parser.ParserEnvironment;
import graphql.parser.ParserOptions;
import lombok.extern.slf4j.Slf4j;
import org.qubership.integration.platform.codegen.graphql.configuration.GraphQLCodegenConfiguration;
import org.qubership.integration.platform.io.model.exportimport.ExportImportConstants;
import org.qubership.integration.platform.parsers.Parser;
import org.qubership.integration.platform.parsers.SpecificationParser;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.SpecificationSource;
import org.qubership.integration.platform.parsers.model.ParsedOperation;
import org.qubership.integration.platform.parsers.model.ParsedOperationImpl;
import org.qubership.integration.platform.parsers.model.ParsedSystemModel;
import org.qubership.integration.platform.parsers.model.ParsedSystemModelImpl;

import java.util.*;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Parser("graphqlschema")
public class GraphqlSpecificationParser implements SpecificationParser {
    public static final String MUTATION_NAME = "mutation";
    public static final String QUERY_NAME = "query";
    private static final String SUBSCRIPTION_NAME = "subscription";
    public static final String OPERATION_IN_SPEC_KEY = "operation";

    private final graphql.parser.Parser graphqlParser;
    private final ParserOptions graphqlParserOptions;
    private final ObjectMapper jsonMapper;

    public GraphqlSpecificationParser(graphql.parser.Parser graphqlParser,
                                      ParserOptions graphqlParserOptions,
                                      ObjectMapper jsonMapper) {
        this.graphqlParser = graphqlParser;
        this.graphqlParserOptions = graphqlParserOptions;
        this.jsonMapper = jsonMapper;
    }

    @Override
    public ParsedSystemModel parseSpecification(
            String groupId,
            Collection<SpecificationSource> sources,
            Consumer<String> messageHandler
    ) {
        SpecificationSource first = sources == null ? null : sources.stream().findFirst().orElse(null);
        return parseSources(first == null ? List.of() : List.of(first), first);
    }

    public static boolean isGraphqlSource(String fileName) {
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

    public ParsedSystemModel parseStoredSpecification(Collection<SpecificationSource> sources) {
        try {
            List<SpecificationSource> sdlSources = filterSdlSources(sources, SpecificationSource::getName);
            SpecificationSource root = selectRoot(sdlSources);
            return parseSources(orderedSources(sdlSources, root), root);
        } catch (SpecificationParserException e) {
            throw e;
        } catch (Exception e) {
            throw new SpecificationParserException(SPECIFICATION_FILE_PROCESSING_ERROR, e);
        }
    }

    private ParsedSystemModel parseSources(List<SpecificationSource> sources, SpecificationSource root) {
        try {
            List<Document> documents = sources.stream()
                    .map(this::parseSourceDocument)
                    .toList();
            List<ParsedOperation> operationList = getParsedOperations(documents);
            return ParsedSystemModelImpl.builder()
                    .operations(operationList)
                    .rootSourceName(root == null ? null : root.getName())
                    .build();
        } catch (SpecificationParserException e) {
            throw e;
        } catch (Exception e) {
            throw new SpecificationParserException(SPECIFICATION_FILE_PROCESSING_ERROR, e);
        }
    }

    private Document parseSourceDocument(SpecificationSource source) {
        try {
            return parseDocument(source.getSource() == null ? "" : source.getSource());
        } catch (InvalidSyntaxException e) {
            throw invalidSyntaxException(source.getName(), e);
        }
    }

    private static SpecificationParserException invalidSyntaxException(String sourceName, InvalidSyntaxException e) {
        String name = sourceName == null || sourceName.isBlank() ? "GraphQL source" : "'" + sourceName + "'";
        var location = e.getLocation();
        String position = location != null
                ? " at line " + location.getLine() + ", column " + location.getColumn()
                : "";
        return new SpecificationParserException(
                "Invalid GraphQL SDL in " + name + position + ": " + e.getMessage(), e);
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
        List<SpecificationSource> schemaRoots = new ArrayList<>();
        List<SpecificationSource> queryRoots = new ArrayList<>();
        List<SpecificationSource> mutationRoots = new ArrayList<>();
        List<SpecificationSource> subscriptionRoots = new ArrayList<>();
        for (SpecificationSource candidate : candidates) {
            Document document;
            try {
                ParserEnvironment environment = ParserEnvironment.newParserEnvironment()
                        .document(candidate.getSource() == null ? "" : candidate.getSource())
                        .parserOptions(options)
                        .build();
                document = parser.parseDocument(environment);
            } catch (InvalidSyntaxException e) {
                throw invalidSyntaxException(candidate.getName(), e);
            }
            boolean hasSchema = document.getDefinitions().stream()
                    .anyMatch(def -> def instanceof SchemaDefinition && !(def instanceof SchemaExtensionDefinition));
            if (hasSchema) {
                schemaRoots.add(candidate);
            }
            boolean hasQuery = false;
            boolean hasMutation = false;
            boolean hasSubscription = false;
            for (ObjectTypeDefinition typeDef : document.getDefinitionsOfType(ObjectTypeDefinition.class)) {
                if (typeDef instanceof ObjectTypeExtensionDefinition) {
                    continue;
                }
                String typeName = typeDef.getName();
                if ("Query".equals(typeName)) {
                    hasQuery = true;
                } else if ("Mutation".equals(typeName)) {
                    hasMutation = true;
                } else if ("Subscription".equals(typeName)) {
                    hasSubscription = true;
                }
            }
            if (hasQuery) {
                queryRoots.add(candidate);
            }
            if (hasMutation) {
                mutationRoots.add(candidate);
            }
            if (hasSubscription) {
                subscriptionRoots.add(candidate);
            }
        }
        List<SpecificationSource> roots = !schemaRoots.isEmpty() ? schemaRoots
                : !queryRoots.isEmpty() ? queryRoots
                : !mutationRoots.isEmpty() ? mutationRoots
                : subscriptionRoots;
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

    private static List<SpecificationSource> orderedSources(
            Collection<SpecificationSource> sources, SpecificationSource root) {
        if (sources == null || sources.isEmpty()) {
            return List.of();
        }
        List<SpecificationSource> ordered = new ArrayList<>(sources.size());
        if (root != null) {
            ordered.add(root);
        }
        for (SpecificationSource source : sources) {
            if (source != null && source != root) {
                ordered.add(source);
            }
        }
        return ordered;
    }

    private static SpecificationSource selectRoot(Collection<SpecificationSource> sources) {
        List<SpecificationSource> roots = sources.stream().filter(SpecificationSource::isMainSource).toList();
        if (roots.size() > 1) {
            throw new SpecificationParserException(ExportImportConstants.MULTIPLE_MAIN_SOURCES_ERROR_MESSAGE);
        }
        return roots.isEmpty() ? sources.stream().findFirst().orElse(null) : roots.getFirst();
    }

    private Document parseDocument(String specificationText) {
        ParserEnvironment environment = ParserEnvironment.newParserEnvironment()
                .document(specificationText).parserOptions(graphqlParserOptions).build();
        return graphqlParser.parseDocument(environment);
    }

    public boolean hasHistoricalOperation(Collection<SpecificationSource> sources, String method, String name, String sdl) {
        return historicalFields(sources).test(method, name, sdl);
    }

    public HistoricalFields historicalFields(Collection<SpecificationSource> sources) {
        List<SpecificationSource> sdlSources = filterSdlSources(sources, SpecificationSource::getName);
        SpecificationSource root = selectRoot(sdlSources);
        var fields = orderedSources(sdlSources, root).stream()
                .map(this::parseSourceDocument)
                .flatMap(document -> document.getDefinitionsOfType(ObjectTypeDefinition.class).stream())
                .filter(definition -> QUERY_NAME.equalsIgnoreCase(definition.getName())
                        || MUTATION_NAME.equalsIgnoreCase(definition.getName()))
                .collect(Collectors.groupingBy(definition -> definition.getName().toLowerCase(Locale.ROOT),
                        Collectors.flatMapping(definition -> definition.getFieldDefinitions().stream()
                                .map(AstPrinter::printAst), Collectors.toSet())));
        return (method, name, sdl) -> {
            FieldDefinition saved = readField(sdl);
            return saved != null && saved.getName().equals(name)
                    && fields.getOrDefault(method, Set.of()).contains(AstPrinter.printAst(saved));
        };
    }

    @FunctionalInterface
    public interface HistoricalFields {
        boolean test(String method, String name, String sdl);
    }

    public boolean sameField(String first, String second) {
        if (first.equals(second)) {
            return true;
        }
        FieldDefinition saved = readField(first);
        FieldDefinition current = readField(second);
        return saved != null && current != null && AstPrinter.printAst(saved).equals(AstPrinter.printAst(current));
    }

    private FieldDefinition readField(String sdl) {
        try {
            Document document = parseDocument("type SavedField {\n" + sdl + "\n}");
            if (document.getDefinitions().size() == 1
                    && document.getDefinitions().getFirst() instanceof ObjectTypeDefinition object
                    && object.getFieldDefinitions().size() == 1) {
                return object.getFieldDefinitions().getFirst();
            }
        } catch (InvalidSyntaxException e) {
            return null;
        }
        return null;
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

    private List<ParsedOperation> getParsedOperations(List<Document> documents) {
        List<ParsedOperation> operations = new ArrayList<>();
        Map<String, String> declaredRoots = operationRootTypes(documents);
        for (Document document : documents) {
            for (ObjectTypeDefinition definition : document.getDefinitionsOfType(ObjectTypeDefinition.class)) {
                String typeName = definition.getName();
                if (typeName.equals(declaredRoots.get(QUERY_NAME))) {
                    operations.addAll(parseObjectTypeOperations(definition, QUERY_NAME));
                } else if (typeName.equals(declaredRoots.get(MUTATION_NAME))) {
                    operations.addAll(parseObjectTypeOperations(definition, MUTATION_NAME));
                } else if (typeName.equals(declaredRoots.get(SUBSCRIPTION_NAME))) {
                    operations.addAll(parseObjectTypeOperations(definition, SUBSCRIPTION_NAME));
                }
            }
        }

        return operations;
    }

    private static String printField(FieldDefinition field) {
        if (field.getDescription() == null || field.getInputValueDefinitions().isEmpty()) {
            return AstPrinter.printAst(field);
        }
        if (field.getInputValueDefinitions().stream().map(AstPrinter::printAst).anyMatch(argument -> argument.contains("\n"))) {
            return AstPrinter.printAst(field);
        }
        FieldDefinition withoutArguments = field.transform(builder -> builder.inputValueDefinitions(List.of()));
        String described = AstPrinter.printAst(withoutArguments);
        String signature = AstPrinter.printAst(withoutArguments.transform(builder -> builder.description(null)));
        return described.substring(0, described.length() - signature.length())
                + AstPrinter.printAst(field.transform(builder -> builder.description(null)));
    }

    private List<ParsedOperation> parseObjectTypeOperations(ObjectTypeDefinition objectTypeDefinition, String method) {
        return objectTypeDefinition.getFieldDefinitions().stream()
                .map(field -> {
                    String operationDefString = printField(field);
                    return (ParsedOperation) ParsedOperationImpl.builder()
                            .name(field.getName())
                            .method(method)
                            .path(operationDefString)
                            .specification(
                                    jsonMapper.convertValue(
                                            // TODO convert with comments, if possible
                                            Map.of(OPERATION_IN_SPEC_KEY, operationDefString),
                                            JsonNode.class))
                            .build();
                })
                .collect(Collectors.toList());
    }
}
