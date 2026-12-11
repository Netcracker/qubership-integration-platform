package org.qubership.integration.platform.parsers.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import graphql.parser.Parser;
import graphql.parser.ParserOptions;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.io.model.exportimport.ExportImportConstants;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.SpecificationSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GraphqlSpecificationParserTest {

    private final GraphqlSpecificationParser parser = new GraphqlSpecificationParser(
            new Parser(), ParserOptions.getDefaultParserOptions(), new ObjectMapper());

    @Test
    void selectsTheFileDefiningTheQueryTypeDeclaredByASchemaExtension() {
        var types = new SpecificationSource("types.graphql", "type Item { id: ID! }", true);
        var root = new SpecificationSource("orders-v2.0.0.graphql", """
                extend schema { query: ShopQueries }
                type ShopQueries { item: Item }
                """, true);

        assertEquals("orders-v2.0.0.graphql", GraphqlSpecificationParser.selectUploadRoot(List.of(types, root)));
    }

    @Test
    void recordsSelectedRootSourceName() {
        var secondary = new SpecificationSource("types.graphql", "type Order { id: ID! }", false);
        var root = new SpecificationSource("schema.graphql", "type Query { order(id: ID!): String }", true);

        var parsed = parser.parseStoredSpecification(List.of(secondary, root));

        assertEquals("schema.graphql", parsed.getRootSourceName());
        assertEquals(1, parsed.getOperations().size());
        assertEquals("order", parsed.getOperations().getFirst().getName());
    }

    @Test
    void rejectsMultipleMarkedGraphqlRoots() {
        var first = new SpecificationSource("first.graphql", "type Query { payment: String }", true);
        var second = new SpecificationSource("second.graphql", "type Query { refund: String }", true);

        SpecificationParserException error = assertThrows(SpecificationParserException.class,
                () -> parser.parseStoredSpecification(List.of(first, second)));

        assertTrue(error.getMessage().contains(ExportImportConstants.MULTIPLE_MAIN_SOURCES_ERROR_MESSAGE));
    }

    @Test
    void parsesOperationsFromCompanionExtendTypeAndSplitMutation() {
        var base = new SpecificationSource("base.graphql", """
                type Query {
                  payment: String
                }
                """, true);
        var queryExtension = new SpecificationSource("extension.graphql", """
                extend type Query {
                  refunds: [String!]!
                }
                """, false);
        var mutationFile = new SpecificationSource("mutation.graphql", """
                type Mutation {
                  cancelPayment(id: ID!): Boolean
                }
                """, false);

        var parsed = parser.parseStoredSpecification(List.of(base, queryExtension, mutationFile));
        assertEquals("base.graphql", parsed.getRootSourceName());
        assertEquals(List.of("payment", "refunds", "cancelPayment"),
                parsed.getOperations().stream().map(op -> op.getName()).toList());

        var reversed = parser.parseStoredSpecification(List.of(mutationFile, queryExtension, base));
        assertEquals("base.graphql", reversed.getRootSourceName());
        assertEquals(3, reversed.getOperations().size());
        assertTrue(parser.hasHistoricalOperation(List.of(base, queryExtension, mutationFile),
                "query", "refunds", "refunds: [String!]!"));
    }

    @Test
    void parsesExplicitSchemaRootWithCompanionMutation() {
        var base = new SpecificationSource("schema.graphql", """
                schema {
                  query: RootQuery
                  mutation: RootMutation
                }
                type RootQuery {
                  order(id: ID!): String
                }
                """, true);
        var mutations = new SpecificationSource("mutations.graphql", """
                type RootMutation {
                  createOrder(name: String!): ID!
                }
                """, false);

        var parsed = parser.parseStoredSpecification(List.of(mutations, base));

        assertEquals(2, parsed.getOperations().size());
        assertTrue(parsed.getOperations().stream()
                .anyMatch(op -> "query".equals(op.getMethod()) && "order".equals(op.getName())));
        assertTrue(parsed.getOperations().stream()
                .anyMatch(op -> "mutation".equals(op.getMethod()) && "createOrder".equals(op.getName())));
    }

    @Test
    void publishedParseSpecificationReadsOnlyFirstSource() {
        var first = new SpecificationSource("orders.graphql", "type Query { orders: [String!]! }");
        var readme = new SpecificationSource("README.md", "API documentation.");
        var extension = new SpecificationSource("refunds.graphql", "extend type Query { refunds: [String!]! }");

        var withReadme = parser.parseSpecification("orders", List.of(first, readme), warning -> { });
        assertEquals(List.of("orders"), withReadme.getOperations().stream().map(op -> op.getName()).toList());

        var withExtension = parser.parseSpecification("orders", List.of(first, extension), warning -> { });
        assertEquals(List.of("orders"), withExtension.getOperations().stream().map(op -> op.getName()).toList());
    }
}
