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

package org.qubership.integration.platform.parsers.resolvers;


import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.qubership.integration.platform.parsers.SpecificationParserException;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;
import java.util.UUID;

import static org.qubership.integration.platform.parsers.schemas.SchemasConstants.DEFINITIONS_NODE_NAME;
import static org.qubership.integration.platform.parsers.schemas.SchemasConstants.SCHEMA_HEADER_NODE_NAME;
import static org.qubership.integration.platform.parsers.schemas.SchemasConstants.SCHEMA_HEADER_VALUE;
import static org.qubership.integration.platform.parsers.schemas.SchemasConstants.SCHEMA_ID_NODE_NAME;


@Slf4j
public class SwaggerSchemaResolver extends CommonSchemaResolver implements SchemaResolver {

    private static final String SCHEMA_RESOLVING_ERROR = "An error occurred during schema resolving";
    private static final String REF_KEY = "\"$ref\"";

    @Override
    public String resolveRef(String schemaRef, JsonNode componentsNode) {

        ObjectNode schemaNode = getSchemaNode(schemaRef, componentsNode).deepCopy();
        // getResolvedSchema always emits Draft 7, even when the component declares another dialect.
        schemaNode.set(SCHEMA_HEADER_NODE_NAME, SCHEMA_HEADER_VALUE);
        Map<String, JsonNode> schemaRefs = getNestedRefs(schemaNode, componentsNode, "swagger",
                Collections.emptyList(), () -> resourceUri(schemaId(schemaRef)));

        return getResolvedSchema(schemaRef, schemaNode, schemaRefs);
    }

    public String resolveInlineSchema(String schemaAsString, JsonNode componentsNode) {
        boolean hasTuple = schemaAsString.contains("\"prefixItems\"");
        if (!hasTuple && !schemaAsString.contains(REF_KEY)) {
            return schemaAsString;
        }
        try {
            ObjectNode schemaNode = (ObjectNode) OBJECT_MAPPER.readTree(schemaAsString);
            Map<String, JsonNode> schemaRefs = getNestedRefs(schemaNode, componentsNode, "swagger",
                    Collections.emptyList(), () -> inlineResourceUri(schemaNode, schemaAsString));
            if (!schemaRefs.isEmpty()) {
                ObjectNode definitions = schemaNode.withObjectProperty(DEFINITIONS_NODE_NAME);
                schemaRefs.forEach(definitions::set);
            } else if (!hasTuple) {
                return schemaAsString;
            }
            return OBJECT_MAPPER.writeValueAsString(schemaNode);
        } catch (JsonProcessingException e) {
            throw new SpecificationParserException(SCHEMA_RESOLVING_ERROR, e);
        }
    }

    private static String inlineResourceUri(ObjectNode schema, String text) {
        String id = schema.path(SCHEMA_ID_NODE_NAME).asText("");
        if (!URI.create(id).isAbsolute()) {
            String synthetic = SCHEMA_ID_VALUE_DOMAIN + UUID.nameUUIDFromBytes(text.getBytes(StandardCharsets.UTF_8));
            id = URI.create(synthetic).resolve(id).toASCIIString();
            schema.put(SCHEMA_ID_NODE_NAME, id);
        }
        return resourceUri(id);
    }

    private static String resourceUri(String schemaId) {
        int fragment = schemaId.indexOf('#');
        return fragment < 0 ? schemaId : schemaId.substring(0, fragment);
    }
}
