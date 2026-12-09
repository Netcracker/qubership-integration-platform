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
import graphql.language.SchemaDefinition;
import graphql.language.SchemaExtensionDefinition;
import graphql.parser.InvalidSyntaxException;
import graphql.parser.ParserEnvironment;
import graphql.parser.ParserOptions;
import lombok.extern.slf4j.Slf4j;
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

    public ParsedSystemModel parseStoredSpecification(Collection<SpecificationSource> sources) {
        try {
            SpecificationSource root = selectRoot(sources);
            return parseSources(orderedSources(sources, root), root);
        } catch (SpecificationParserException e) {
            throw e;
        } catch (Exception e) {
            throw new SpecificationParserException(SPECIFICATION_FILE_PROCESSING_ERROR, e);
        }
    }

    private ParsedSystemModel parseSources(List<SpecificationSource> sources, SpecificationSource root) {
        try {
            List<Document> documents = sources.stream()
                    .map(source -> parseDocument(source.getSource() == null ? "" : source.getSource()))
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
        SpecificationSource root = selectRoot(sources);
        var fields = orderedSources(sources, root).stream()
                .map(source -> parseDocument(source.getSource() == null ? "" : source.getSource()))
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

    private List<ParsedOperation> getParsedOperations(List<Document> documents) {
        List<ParsedOperation> operations = new ArrayList<>();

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
