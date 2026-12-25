/*
 * Copyright 2026 NetCracker Technology Corporation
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

package org.qubership.integration.platform.runtime.catalog.service.ddsgenerator.elements;

import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.runtime.catalog.model.dds.TemplateSchema;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class JsonSchemaParserTest {

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final JsonSchemaParser parser = new JsonSchemaParser(mapper);

    @Test
    void parsesNullablePropertyType() throws Exception {
        TemplateSchema schema = parser.toProperties(mapper.readTree("""
                {"type":"object","properties":{"value":{"type":["string","null"]}}}
                """));

        assertEquals("[string,null]", property(schema).get("type"));
    }

    @Test
    void parsesNullableArrayItemType() throws Exception {
        TemplateSchema schema = parser.toProperties(mapper.readTree("""
                {"type":"object","properties":{"value":{"type":"array","items":{"type":["string","null"]}}}}
                """));

        assertEquals("array of [string,null]", property(schema).get("type"));
    }

    @Test
    void parsesScalarType() throws Exception {
        TemplateSchema schema = parser.toProperties(mapper.readTree("""
                {"type":"object","properties":{"value":{"type":"string"}}}
                """));

        assertEquals("string", property(schema).get("type"));
    }

    private Map<String, String> property(TemplateSchema schema) {
        return schema.getProperties().getFirst();
    }
}
