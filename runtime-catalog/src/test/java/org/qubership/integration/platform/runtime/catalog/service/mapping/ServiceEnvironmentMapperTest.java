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

package org.qubership.integration.platform.runtime.catalog.service.mapping;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ServiceEnvironmentMapperTest {

    private ServiceEnvironmentMapperImpl mapper;

    @BeforeEach
    void setUp() {
        mapper = new ServiceEnvironmentMapperImpl();
        mapper.objectMapper = new ObjectMapper();
    }

    @Test
    void shouldMapNullPropertiesToEmptyMutableMap() {
        Map<String, Object> properties = mapper.jsonNodeToMap(null);

        assertThat(properties).isEmpty();
        properties.put("groupId", "group-1");
        assertThat(properties).containsEntry("groupId", "group-1");
    }

    @Test
    void shouldMapPropertiesToMap() {
        JsonNode node = JsonNodeFactory.instance.objectNode().put("timeout", 42);

        assertThat(mapper.jsonNodeToMap(node)).containsEntry("timeout", 42);
    }
}
