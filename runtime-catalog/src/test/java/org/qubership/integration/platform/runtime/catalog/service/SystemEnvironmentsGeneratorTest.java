package org.qubership.integration.platform.runtime.catalog.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.io.model.exportimport.system.ServiceEnvironment;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.IntegrationSystem;
import org.qubership.integration.platform.runtime.catalog.service.mapping.ServiceEnvironmentMapper;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SystemEnvironmentsGeneratorTest {

    private static final String SYSTEM_ID = "sys-1";

    @Mock
    private SystemService systemService;
    @Mock
    private ServiceEnvironmentMapper serviceEnvironmentMapper;

    @Test
    void placeholderForSystemWithoutEnvironmentsHasMutableEmptyProperties() {
        when(systemService.getByIdOrNull(SYSTEM_ID))
                .thenReturn(IntegrationSystem.builder().id(SYSTEM_ID).build());

        List<ServiceEnvironment> result = new SystemEnvironmentsGenerator(systemService, serviceEnvironmentMapper)
                .generateSystemEnvironments(Set.of(SYSTEM_ID));

        assertThat(result).hasSize(1);
        ServiceEnvironment environment = result.getFirst();
        assertThat(environment.isNotActivated()).isTrue();
        assertThat(environment.getProperties()).isEmpty();
        environment.getProperties().put("key", "value");
        assertThat(environment.getProperties()).containsEntry("key", "value");
    }
}
