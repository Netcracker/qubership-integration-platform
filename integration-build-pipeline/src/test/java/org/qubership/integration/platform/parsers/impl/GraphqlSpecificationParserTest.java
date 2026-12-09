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
}
