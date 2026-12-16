package org.qubership.integration.platform.parsers.resolvers;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.qubership.integration.platform.parsers.resolvers.async.AsyncApiSchemaResolver;

import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

class SchemaCopyTest {
    static Stream<SchemaResolver> resolvers() {
        return Stream.of(new SwaggerSchemaResolver(), new AsyncApiSchemaResolver());
    }

    @Test
    void tupleKeywordsFollowTheOutputDialect() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        SwaggerSchemaResolver resolver = new SwaggerSchemaResolver();
        JsonNode point = mapper.readTree("""
                {
                  "$schema": "https://json-schema.org/draft/2020-12/schema",
                  "type": "array", "prefixItems": [{"type": "number"}], "items": false
                }
                """);
        ObjectNode components = mapper.createObjectNode();
        components.putObject("schemas").set("Point", point);

        JsonNode resolved = mapper.readTree(resolver.resolveRef("#/components/schemas/Point", components));
        assertEquals("http://json-schema.org/draft-07/schema#", resolved.path("$schema").asText());
        assertEquals(point.get("prefixItems"), resolved.get("items"));
        assertEquals(point.get("items"), resolved.get("additionalItems"));
        assertEquals(point, mapper.readTree(resolver.resolveInlineSchema(point.toString(), components)));
    }

    @ParameterizedTest
    @MethodSource("resolvers")
    void resolvesOnlyReachableSchemasWithoutChangingTheInput(SchemaResolver resolver) throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode components = mapper.createObjectNode();
        ObjectNode schemas = components.putObject("schemas");
        schemas.putObject("Order").putObject("properties").putObject("item").put("$ref", "#/components/schemas/Item");
        schemas.putObject("Item").put("type", "string");
        ObjectNode unused = spy(mapper.createObjectNode());
        schemas.set("Unused", unused);
        String original = components.toString();

        String result = resolver.resolveRef("#/components/schemas/Order", components);

        assertTrue(mapper.readTree(result).path("definitions").has("Item"));
        assertEquals(original, components.toString());
        verify(unused, never()).deepCopy();
    }
}
