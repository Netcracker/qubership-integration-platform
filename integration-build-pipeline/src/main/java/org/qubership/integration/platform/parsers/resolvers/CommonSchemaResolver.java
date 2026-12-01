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
    private static final String ITEMS_FIELD_NAME = "items";
    private static final String PAYLOAD_FIELD_NAME = "payload";
    private static final String HEADERS_FIELD_NAME = "headers";
    private static final String EMPTY_STRING_REPLACEMENT = "";
    private static final String EMPTY_REF = "#/";
    private static final String ADDITIONAL_PROPERTIES_FIELD_NAME = "additionalProperties";
    private static final String DEPENDENCIES_FIELD_NAME = "dependencies";
    private static final List<String> OPENAPI_SUBSCHEMAS = List.of("if", "then", "else", "not", "contains", "propertyNames");
    private static final List<String> SUBSCHEMAS_NEXT_TO_ITEMS = List.of(
            "additionalItems", "contains", "if", "then", "else", "not", "propertyNames", "unevaluatedItems", "unevaluatedProperties");


    @Override
    public abstract String resolveRef(String schemaRef, JsonNode componentsNode);

    protected ObjectNode getSchemaNode(String schemaRef, JsonNode componentsJsonNode) {
        ObjectNode resolvedSchema = OBJECT_MAPPER.createObjectNode();

        JsonNode componentNode = componentsJsonNode.at(schemaRef.replace(COMPONENTS_PREFIX, EMPTY_STRING_REPLACEMENT));
        if (!componentNode.isMissingNode()) {
            resolvedSchema = (ObjectNode) componentNode;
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
        Map<String, JsonNode> result = new TreeMap<>();
        if (refList.isEmpty()) {
            refList = new LinkedList<>();
        }

        // OpenAPI 3.1 allows omitting `type` when the shape is implied by other keywords
        // (e.g. a schema with `properties` is an object). Recurse by structure rather than
        // gating on the explicit `type` field so those schemas still get their refs inlined.
        boolean hasObjectShape = schemaNode.has(PROPERTIES_FIELD_NAME)
                || schemaNode.has(ADDITIONAL_PROPERTIES_FIELD_NAME)
                || schemaNode.has(ALL_OF)
                || schemaNode.has(ANY_OF)
                || schemaNode.has(ONE_OF);

        if (hasObjectShape) {
            getSchemaNodeProperties(componentsNode, result, schemaNode.get(PROPERTIES_FIELD_NAME), modelType, refList);
            getSchemaNodeProperties(componentsNode, result, schemaNode.get(ADDITIONAL_PROPERTIES_FIELD_NAME), modelType, refList);
            // Resolves a $ref that is the map's value schema itself.
            if (schemaNode.get(ADDITIONAL_PROPERTIES_FIELD_NAME) instanceof ObjectNode additionalProperties) {
                getSchemaNodeProperties(componentsNode, result, OBJECT_MAPPER.createArrayNode().add(additionalProperties), modelType, refList);
            }
            getSchemaNodeProperties(componentsNode, result, schemaNode.get(ALL_OF), modelType, refList);
            getSchemaNodeProperties(componentsNode, result, schemaNode.get(ANY_OF), modelType, refList);
            getSchemaNodeProperties(componentsNode, result, schemaNode.get(ONE_OF), modelType, refList);
        } else if (schemaNode.get(ITEMS_FIELD_NAME) instanceof ObjectNode items) {
            addNestedRefs(result, getRefs(items, componentsNode, modelType), componentsNode, modelType, refList);
        } else if (schemaNode.has(REF_FIELD_NAME)) {
            // Resolve the component the reference names, the same way a property's reference is resolved.
            getSchemaNodeProperties(componentsNode, result, OBJECT_MAPPER.createArrayNode().add(schemaNode), modelType, refList);
        }
        List<String> subschemas = schemaNode.has(ITEMS_FIELD_NAME) ? SUBSCHEMAS_NEXT_TO_ITEMS : openApiSubschemas(modelType);
        addNestedRefs(result, getSubschemaRefs(schemaNode, componentsNode, modelType, subschemas), componentsNode, modelType, refList);
        // Property dependencies apply next to any shape above, so they are walked whichever branch ran.
        getSchemaNodeProperties(componentsNode, result, schemaNode.get(DEPENDENCIES_FIELD_NAME), modelType, refList);
        return result;
    }

    private void getSchemaNodeProperties(JsonNode componentsNode, Map<String, JsonNode> result, JsonNode additionalPropertiesNode, String modelType, List<String> refList) {
        if (additionalPropertiesNode != null) {
            if (additionalPropertiesNode.elements() != null) {
                additionalPropertiesNode.elements().forEachRemaining(property -> {
                    if (property.isObject()) {
                        addNestedRefs(result, getRefs((ObjectNode) property, componentsNode, modelType), componentsNode, modelType, refList);
                    }
                });
            }
        }
    }

    private void addNestedRefs(Map<String, JsonNode> result, Map<String, ObjectNode> references,
                               JsonNode componentsNode, String modelType, List<String> refList) {
        references.forEach((ref, schema) -> {
            if (!refList.contains(ref)) {
                refList.add(ref);
                result.put(ref, schema);
                result.putAll(getNestedRefs(schema, componentsNode, modelType, refList));
            }
        });
    }

    private static List<String> openApiSubschemas(String modelType) {
        return "swagger".equals(modelType) ? OPENAPI_SUBSCHEMAS : List.of();
    }

    private Map<String, ObjectNode> getSubschemaRefs(
            ObjectNode schema, JsonNode componentsNode, String modelType, List<String> keywords) {
        Map<String, ObjectNode> references = new TreeMap<>();
        for (String keyword : keywords) {
            if (schema.get(keyword) instanceof ObjectNode subschema) {
                references.putAll(getRefs(subschema, componentsNode, modelType));
            }
        }
        return references;
    }

    private Map<String, ObjectNode> getRefs(ObjectNode property, JsonNode componentsNode, String modelType) {
        // JSON Schema 2020-12 (OpenAPI 3.1) allows boolean schemas such as `items: false`;
        // they carry no $ref, so treat non-object positions as having nothing to resolve.
        ObjectNode iterableProperties = property.has(ITEMS_FIELD_NAME) && property.get(ITEMS_FIELD_NAME).isObject()
                ? (ObjectNode) property.get(ITEMS_FIELD_NAME) : property;
        List<String> subschemas = openApiSubschemas(modelType);
        Map<String, ObjectNode> result = getSubschemaRefs(property, componentsNode, modelType, subschemas);
        if (iterableProperties != property) {
            result.putAll(getSubschemaRefs(iterableProperties, componentsNode, modelType, subschemas));
        }
        // A map's value schema can reference components too.
        if (iterableProperties.get(ADDITIONAL_PROPERTIES_FIELD_NAME) instanceof ObjectNode mapValue) {
            result.putAll(getRefs(mapValue, componentsNode, modelType));
        }
        Map<String, ObjectNode> iterablePropertiesRefs = getIterablePropertyRefs(iterableProperties, componentsNode, modelType);
        if (iterablePropertiesRefs != null) {
            iterablePropertiesRefs.putAll(result);
            return iterablePropertiesRefs;
        }

        String refKey = EMPTY_REF;
        String refKeyNew = EMPTY_REF;
        if (isComponentRef(property.get(REF_FIELD_NAME))) {
            refKey = property.get(REF_FIELD_NAME).asText();
            refKey = refKey.replace(COMPONENTS_PREFIX, EMPTY_STRING_REPLACEMENT);
            refKeyNew = getNewRef(property.get(REF_FIELD_NAME).asText());
            JsonNode newRefNode = new TextNode(refKeyNew);
            property.replace(REF_FIELD_NAME, newRefNode);
        }
        if (property.has(ITEMS_FIELD_NAME) && property.get(ITEMS_FIELD_NAME).isObject()) {
            ObjectNode items = (ObjectNode) property.get(ITEMS_FIELD_NAME);
            if (isComponentRef(items.get(REF_FIELD_NAME))) {
                refKey = items.get(REF_FIELD_NAME).asText();
                refKey = refKey.replace(COMPONENTS_PREFIX, EMPTY_STRING_REPLACEMENT);
                refKeyNew = getNewRef(items.get(REF_FIELD_NAME).asText());
                JsonNode newRefNode = new TextNode(refKeyNew);
                items.replace(REF_FIELD_NAME, newRefNode);
                property.replace(ITEMS_FIELD_NAME, items);
            }
        }
        if (!refKey.equals(refKeyNew)) {
            JsonNode componentJsonNode = componentsNode.at(refKey);
            if (!componentJsonNode.isObject()) {
                componentJsonNode = OBJECT_MAPPER.createObjectNode();
            }
            ObjectNode componentNode = (ObjectNode) componentJsonNode;

            if ("asyncapi".equals(modelType)) {
                convertPayloadToSchemaNode(componentNode);
                // An $id would make the references inside the component resolve against it instead of the root.
                componentNode.remove(SCHEMA_ID_NODE_NAME);
            }

            result.put(refKeyNew.replace(DEFINITIONS_PREFIX, EMPTY_STRING_REPLACEMENT), componentNode);
        }
        return result;
    }

    private Map<String, ObjectNode> getIterablePropertyRefs(ObjectNode property, JsonNode componentsNode, String modelType) {
        Map<String, ObjectNode> result = new TreeMap<>();
        String fieldName = "";
        if (property.has(PROPERTIES_FIELD_NAME)) {
            fieldName = PROPERTIES_FIELD_NAME;
        }
        if (property.has(ALL_OF)) {
            fieldName = ALL_OF;
        }
        if (property.has(ANY_OF)) {
            fieldName = ANY_OF;
        }
        if (property.has(ONE_OF)) {
            fieldName = ONE_OF;
        }
        if (!fieldName.isEmpty()) {
            JsonNode nestedProperties = property.get(fieldName);
            Iterator<JsonNode> propertiesIterator = nestedProperties.elements();
            while (propertiesIterator.hasNext()) {
                JsonNode nestedProperty = propertiesIterator.next();
                if (nestedProperty.isObject()) {
                    result.putAll(getRefs((ObjectNode) nestedProperty, componentsNode, modelType));
                }
            }
            return result;
        }
        return null;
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
