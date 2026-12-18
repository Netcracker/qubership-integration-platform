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
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import lombok.extern.slf4j.Slf4j;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.qubership.integration.platform.parsers.schemas.SchemasConstants.*;


@Slf4j
public abstract class CommonSchemaResolver implements SchemaResolver {
    private static final String COMPONENTS_POINTER_PREFIX = "/components";
    private static final String DEFINITIONS_POINTER_PREFIX = "/definitions/";
    private static final String SCHEMAS_POINTER_PREFIX = "/components/schemas/";
    private static final String MESSAGES_POINTER_PREFIX = "/components/messages/";
    protected static final String SCHEMAS_PREFIX = "#" + SCHEMAS_POINTER_PREFIX;
    protected static final String MESSAGES_PREFIX = "#" + MESSAGES_POINTER_PREFIX;
    protected static final String COMPONENTS_REF_PREFIX = "#/components/";
    protected static final String SCHEMA_ID_VALUE_DOMAIN = "http://system.catalog/schemas/";
    private static final String DEFAULT_SCHEMA_VALUE = "{\"$schema\": \"http://json-schema.org/draft-07/schema#\"}";

    protected static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final String REF_FIELD_NAME = "$ref";
    private static final String ITEMS_FIELD_NAME = "items";
    private static final String PAYLOAD_FIELD_NAME = "payload";
    private static final String HEADERS_FIELD_NAME = "headers";
    private static final String EMPTY_STRING_REPLACEMENT = "";
    private static final List<String> SCHEMA_VALUES = List.of(
            "additionalProperties", "additionalItems", "contains", "if", "then", "else", "not",
            "propertyNames", "unevaluatedItems", "unevaluatedProperties", ITEMS_FIELD_NAME);
    private static final List<String> SCHEMA_MAPS = List.of(
            PROPERTIES_FIELD_NAME, "patternProperties", "dependencies", DEFINITIONS_NODE_NAME, "$defs");
    private static final List<String> SCHEMA_ARRAYS = List.of(ALL_OF, ANY_OF, ONE_OF, ITEMS_FIELD_NAME);


    @Override
    public abstract String resolveRef(String schemaRef, JsonNode componentsNode);

    protected ObjectNode getSchemaNode(String schemaRef, JsonNode componentsJsonNode) {
        JsonNode component = componentsJsonNode.at(componentPointer(schemaRef));
        return component instanceof ObjectNode object ? object : OBJECT_MAPPER.createObjectNode();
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
            resolvedSchema.set(DEFINITIONS_NODE_NAME, definitions);
            resolvedSchema.set(SCHEMA_ID_NODE_NAME, new TextNode(schemaId(schemaRef)));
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

    protected static String schemaId(String schemaRef) {
        return SCHEMA_ID_VALUE_DOMAIN.concat(schemaRef.replace(MESSAGES_PREFIX, EMPTY_STRING_REPLACEMENT));
    }

    protected Map<String, JsonNode> getNestedRefs(ObjectNode schemaNode, JsonNode componentsNode, String modelType, List<String> refList) {
        return getNestedRefs(schemaNode, componentsNode, modelType, refList, null);
    }

    private record ScopedSchema(ObjectNode schema, boolean nestedResource, boolean draft7) {}

    protected Map<String, JsonNode> getNestedRefs(ObjectNode schemaNode, JsonNode componentsNode, String modelType,
                                                  List<String> refList, Supplier<String> rootResource) {
        Map<String, JsonNode> result = new TreeMap<>();
        Set<String> visited = new HashSet<>();
        JsonNode localDefinitions = schemaNode.path(DEFINITIONS_NODE_NAME);
        Deque<ScopedSchema> pending = new ArrayDeque<>();
        boolean asyncApi = "asyncapi".equals(modelType);
        boolean rootDraft7 = usesDraft7(schemaNode, true);
        pending.add(new ScopedSchema(schemaNode, false, rootDraft7));
        while (!pending.isEmpty()) {
            ScopedSchema entry = pending.removeFirst();
            ObjectNode schema = entry.schema();
            boolean nested = entry.nestedResource()
                    || schema != schemaNode && schema.path(SCHEMA_ID_NODE_NAME).isTextual();
            if (!asyncApi && entry.draft7() && schema.path("prefixItems").isArray()) {
                // Draft 7 uses items for tuple positions and additionalItems for the rest.
                JsonNode tail = schema.replace(ITEMS_FIELD_NAME, schema.remove("prefixItems"));
                schema.set("additionalItems", tail == null ? BooleanNode.TRUE : tail);
            }
            enqueueSubschemas(schema, child -> pending.add(new ScopedSchema(child, nested,
                    usesDraft7(child, entry.draft7()))), asyncApi);
            String ref = schema.path(REF_FIELD_NAME).textValue();
            if (ref == null || !(ref.startsWith(SCHEMAS_PREFIX) || ref.startsWith(MESSAGES_PREFIX))) {
                continue;
            }

            String definitionName = availableName(definitionKey(ref), localDefinitions, componentsNode);
            String newRef = definitionRef(definitionName);
            schema.put(REF_FIELD_NAME, nested && rootResource != null ? rootResource.get() + newRef : newRef);
            // Visit both components even when they share an output key. Each can reference other schemas.
            String pointer = componentPointer(ref);
            if (!visited.add(pointer)) {
                continue;
            }
            if (!refList.isEmpty() && !result.containsKey(definitionName)) {
                if (refList.contains(definitionName)) {
                    continue;
                }
                refList.add(definitionName);
            }

            JsonNode component = componentsNode.at(pointer);
            ObjectNode definition = component instanceof ObjectNode object ? object.deepCopy() : OBJECT_MAPPER.createObjectNode();
            if (asyncApi) {
                convertPayloadToSchemaNode(definition);
                // Keep rewritten references relative to the extracted schema's root.
                definition.remove(SCHEMA_ID_NODE_NAME);
            }
            if (ref.startsWith(SCHEMAS_PREFIX) || !result.containsKey(definitionName)) {
                result.put(definitionName, definition);
            }
            pending.add(new ScopedSchema(definition, false, usesDraft7(definition, rootDraft7)));
        }
        return result;
    }

    private static boolean usesDraft7(ObjectNode schema, boolean inherited) {
        JsonNode dialect = schema.get(SCHEMA_HEADER_NODE_NAME);
        return dialect == null ? inherited : SCHEMA_HEADER_VALUE.equals(dialect);
    }

    private static void enqueueSubschemas(ObjectNode schema, Consumer<ObjectNode> pending, boolean asyncApi) {
        for (String keyword : SCHEMA_MAPS) {
            enqueueSchemaMap(schema.get(keyword), pending);
        }
        for (String keyword : SCHEMA_ARRAYS) {
            enqueueSchemaArray(schema.get(keyword), pending);
        }
        for (String keyword : SCHEMA_VALUES) {
            enqueueSchema(schema.get(keyword), pending);
        }
        if (!asyncApi) {
            enqueueSchemaMap(schema.get("dependentSchemas"), pending);
            enqueueSchemaArray(schema.get("prefixItems"), pending);
            enqueueSchema(schema.get("contentSchema"), pending);
        }
    }

    private static void enqueueSchemaMap(JsonNode node, Consumer<ObjectNode> pending) {
        if (node instanceof ObjectNode map) {
            map.forEach(child -> enqueueSchema(child, pending));
        }
    }

    private static void enqueueSchemaArray(JsonNode node, Consumer<ObjectNode> pending) {
        if (node != null && node.isArray()) {
            node.forEach(child -> enqueueSchema(child, pending));
        }
    }

    private static void enqueueSchema(JsonNode node, Consumer<ObjectNode> pending) {
        if (node instanceof ObjectNode schema) {
            pending.accept(schema);
        }
    }

    private static String componentPointer(String ref) {
        String fragment = decodeFragment(ref);
        return fragment.startsWith(COMPONENTS_POINTER_PREFIX)
                ? fragment.substring(COMPONENTS_POINTER_PREFIX.length()) : fragment;
    }

    private static String definitionKey(String currentRef) {
        String fragment = decodeFragment(currentRef);
        if (fragment.startsWith(SCHEMAS_POINTER_PREFIX)) {
            return fragment.substring(SCHEMAS_POINTER_PREFIX.length());
        }
        if (fragment.startsWith(MESSAGES_POINTER_PREFIX)) {
            return fragment.substring(MESSAGES_POINTER_PREFIX.length());
        }
        return currentRef;
    }

    private static String availableName(String name, JsonNode localDefinitions, JsonNode components) {
        if (!localDefinitions.has(name)) {
            return name;
        }
        int suffix = 1;
        String candidate;
        do {
            candidate = name + "_" + suffix++;
        } while (localDefinitions.has(candidate) || !components.at("/schemas/" + candidate).isMissingNode()
                || !components.at("/messages/" + candidate).isMissingNode());
        return candidate;
    }

    private static String definitionRef(String definitionName) {
        String pointer = DEFINITIONS_POINTER_PREFIX + escapeJsonPointerToken(definitionName);
        try {
            return new URI(null, null, "", pointer).toASCIIString();
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Invalid definition reference '" + definitionName + "'", e);
        }
    }

    private static String decodeFragment(String ref) {
        try {
            String fragment = URI.create(ref).getFragment();
            if (fragment != null) {
                return fragment;
            }
        } catch (IllegalArgumentException ignored) {
            // Fall back to the raw fragment when ref contains unencoded characters.
        }
        return ref.startsWith("#") ? ref.substring(1) : ref;
    }

    private static String escapeJsonPointerToken(String token) {
        return token.replace("~", "~0").replace("/", "~1");
    }
}
