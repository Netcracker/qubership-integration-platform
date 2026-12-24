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
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import lombok.extern.slf4j.Slf4j;

import java.util.*;

import static org.qubership.integration.platform.parsers.schemas.SchemasConstants.*;


@Slf4j
public abstract class CommonSchemaResolver implements SchemaResolver {
    private static final String COMPONENTS_PREFIX = "#/components";
    private static final String DEFINITIONS_PREFIX = "#/definitions/";
    protected static final String SCHEMAS_PREFIX = "#/components/schemas/";
    protected static final String MESSAGES_PREFIX = "#/components/messages/";
    protected static final String COMPONENTS_REF_PREFIX = "#/components/";
    private static final String SCHEMA_ID_VALUE_DOMAIN = "http://system.catalog/schemas/";
    private static final String DEFAULT_SCHEMA_VALUE = "{\"$schema\": \"http://json-schema.org/draft-07/schema#\"}";

    protected static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final String REF_FIELD_NAME = "$ref";
    private static final String PAYLOAD_FIELD_NAME = "payload";
    private static final String HEADERS_FIELD_NAME = "headers";
    private static final String EMPTY_STRING_REPLACEMENT = "";
    private static final Set<String> DATA_FIELD_NAMES = Set.of("const", "enum", "default", "example", "examples");
    private static final Set<String> SCHEMA_MAP_FIELD_NAMES = Set.of("properties", "patternProperties", "definitions", "$defs", "dependentSchemas", "dependencies");

    private record SchemaWalkNode(JsonNode node, boolean schemaMap) {
    }


    @Override
    public abstract String resolveRef(String schemaRef, JsonNode componentsNode);

    protected ObjectNode getSchemaNode(String schemaRef, JsonNode componentsJsonNode) {
        ObjectNode resolvedSchema = OBJECT_MAPPER.createObjectNode();

        JsonNode componentNode = componentsJsonNode.at(schemaRef.replace(COMPONENTS_PREFIX, EMPTY_STRING_REPLACEMENT));
        if (componentNode.isObject()) {
            resolvedSchema = (ObjectNode) componentNode.deepCopy();
        }
        return resolvedSchema;
    }

    protected String getResolvedSchema(String schemaRef, ObjectNode resolvedSchemaOriginal, Map<String, JsonNode> schemaRefs) {
        ObjectNode resolvedSchema = resolvedSchemaOriginal.deepCopy();
        ObjectNode definitions = OBJECT_MAPPER.createObjectNode();
        // A schema's own definitions stay beside the components it references.
        if (resolvedSchema.get(DEFINITIONS_NODE_NAME) instanceof ObjectNode ownDefinitions) {
            definitions.setAll(ownDefinitions);
        }
        schemaRefs.forEach(definitions::set);
        try {
            resolvedSchema.set(DEFINITIONS_NODE_NAME, OBJECT_MAPPER.readTree(OBJECT_MAPPER.writeValueAsString(definitions)));
            resolvedSchema.set(SCHEMA_ID_NODE_NAME, new TextNode(SCHEMA_ID_VALUE_DOMAIN.concat(schemaRef.replace(MESSAGES_PREFIX, EMPTY_STRING_REPLACEMENT))));
            resolvedSchema.set(SCHEMA_HEADER_NODE_NAME, SCHEMA_HEADER_VALUE);
                return OBJECT_MAPPER.writeValueAsString(resolvedSchema);
        } catch (JsonProcessingException e) {
            log.error("Error during parsing components node", e);
        }

        return DEFAULT_SCHEMA_VALUE;
    }

    protected void convertPayloadToSchemaNode(ObjectNode componentNode) {
        ObjectNode payloadNode = (ObjectNode) componentNode.get(PAYLOAD_FIELD_NAME);
        if (payloadNode != null) {
            Iterator<Map.Entry<String, JsonNode>> payloadNodeIterator = payloadNode.fields();
            while (payloadNodeIterator.hasNext()) {
                Map.Entry<String, JsonNode> payloadField = payloadNodeIterator.next();
                componentNode.set(payloadField.getKey(), payloadField.getValue());
            }
            componentNode.remove(PAYLOAD_FIELD_NAME);
        }
        componentNode.remove(HEADERS_FIELD_NAME);
    }

    protected Map<String, JsonNode> getNestedRefs(ObjectNode schemaNode, JsonNode componentsNode, String modelType, List<String> refList) {
        Map<String, JsonNode> result = new LinkedHashMap<>();
        Set<String> visited = new HashSet<>(refList);
        Deque<SchemaWalkNode> pending = new ArrayDeque<>();
        pending.push(new SchemaWalkNode(schemaNode, false));

        while (!pending.isEmpty()) {
            SchemaWalkNode current = pending.pop();
            JsonNode node = current.node();
            if (node.isArray()) {
                for (int index = node.size() - 1; index >= 0; index--) {
                    pending.push(new SchemaWalkNode(node.get(index), false));
                }
                continue;
            }
            if (!node.isObject()) {
                continue;
            }

            ObjectNode objectNode = (ObjectNode) node;
            ObjectNode definition = null;
            JsonNode refNode = objectNode.get(REF_FIELD_NAME);
            if (isComponentRef(refNode)) {
                String originalRef = refNode.asText();
                String rewrittenRef = getNewRef(originalRef);
                objectNode.set(REF_FIELD_NAME, new TextNode(rewrittenRef));
                if (visited.add(originalRef)) {
                    JsonNode referencedNode = componentsNode.at(originalRef.replace(COMPONENTS_PREFIX, EMPTY_STRING_REPLACEMENT));
                    definition = referencedNode.isObject()
                            ? ((ObjectNode) referencedNode).deepCopy()
                            : OBJECT_MAPPER.createObjectNode();
                    if ("asyncapi".equals(modelType)) {
                        convertPayloadToSchemaNode(definition);
                        definition.remove(SCHEMA_ID_NODE_NAME);
                    }
                    String definitionKey = rewrittenRef.replace(DEFINITIONS_PREFIX, EMPTY_STRING_REPLACEMENT);
                    if (originalRef.startsWith(SCHEMAS_PREFIX)) {
                        result.put(definitionKey, definition);
                    } else {
                        result.putIfAbsent(definitionKey, definition);
                    }
                }
            }

            List<SchemaWalkNode> children = new ArrayList<>();
            Iterator<Map.Entry<String, JsonNode>> fields = objectNode.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> field = fields.next();
                String fieldName = field.getKey();
                if (!current.schemaMap() && (DATA_FIELD_NAMES.contains(fieldName) || fieldName.startsWith("x-"))) {
                    continue;
                }
                children.add(new SchemaWalkNode(field.getValue(),
                        !current.schemaMap() && SCHEMA_MAP_FIELD_NAMES.contains(fieldName)));
            }
            for (int index = children.size() - 1; index >= 0; index--) {
                pending.push(children.get(index));
            }
            if (definition != null) {
                pending.push(new SchemaWalkNode(definition, false));
            }
        }
        return result;
    }

    // A reference to an external document, a URL, or a local definition stays as written.
    private static boolean isComponentRef(JsonNode ref) {
        return ref != null && (ref.asText().startsWith(SCHEMAS_PREFIX) || ref.asText().startsWith(MESSAGES_PREFIX));
    }

    private String getNewRef(String currentRef) {
        String result;
        if (currentRef.contains(SCHEMAS_PREFIX)) {
            result = currentRef.replace(SCHEMAS_PREFIX, DEFINITIONS_PREFIX);
            return result;
        }
        if (currentRef.contains(MESSAGES_PREFIX)) {
            result = currentRef.replace(MESSAGES_PREFIX, DEFINITIONS_PREFIX);
            return result;
        }
        return currentRef;
    }
}
