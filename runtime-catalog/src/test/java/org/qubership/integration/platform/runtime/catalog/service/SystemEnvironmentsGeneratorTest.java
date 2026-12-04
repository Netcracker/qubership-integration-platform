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

package org.qubership.integration.platform.runtime.catalog.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.io.model.exportimport.system.ServiceEnvironment;
import org.qubership.integration.platform.runtime.catalog.model.system.IntegrationSystemType;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.IntegrationSystem;
import org.qubership.integration.platform.runtime.catalog.service.mapping.ServiceEnvironmentMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SystemEnvironmentsGeneratorTest {

    @Mock
    private SystemService systemService;
    @Mock
    private ServiceEnvironmentMapper serviceEnvironmentMapper;
    @InjectMocks
    private SystemEnvironmentsGenerator generator;

    @Test
    void shouldCreateNotActivatedPlaceholderWithEmptyMutablePropertiesWhenSystemHasNoActiveEnvironment() {
        IntegrationSystem system = IntegrationSystem.builder()
                .id("sys-1")
                .integrationSystemType(IntegrationSystemType.EXTERNAL)
                .build();
        when(systemService.getByIdOrNull("sys-1")).thenReturn(system);

        List<ServiceEnvironment> result = generator.generateSystemEnvironments(List.of("sys-1"));

        assertThat(result).hasSize(1);
        ServiceEnvironment placeholder = result.get(0);
        assertThat(placeholder.getSystemId()).isEqualTo("sys-1");
        assertThat(placeholder.isNotActivated()).isTrue();
        assertThat(placeholder.getProperties()).isNotNull().isEmpty();

        placeholder.getProperties().put("groupId", "group-1");
        assertThat(placeholder.getProperties()).containsEntry("groupId", "group-1");
    }
}
