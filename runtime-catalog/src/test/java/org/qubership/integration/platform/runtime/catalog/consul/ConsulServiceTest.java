package org.qubership.integration.platform.runtime.catalog.consul;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.runtime.catalog.configuration.ConsulAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class ConsulServiceTest {
    @Test
    void usesSeparateConfiguredKeysForLegacyAndCurrentVariables() {
        ConsulClient client = mock(ConsulClient.class);
        new ApplicationContextRunner()
                .withUserConfiguration(ConsulAutoConfiguration.class, ConsulService.class)
                .withBean("primaryObjectMapper", ObjectMapper.class, ObjectMapper::new)
                .withBean(ConsulClient.class, () -> client)
                .withPropertyValues(
                        "consul.keys.prefix=/config/test",
                        "consul.keys.engine-config-root=/engine",
                        "consul.keys.common-variables-v1=/legacy",
                        "consul.keys.common-variables-v2=/current")
                .run(context -> {
                    ConsulService service = context.getBean(ConsulService.class);
                    service.deleteLegacyVariablesKV();
                    service.updateCommonVariable("region", "west");

                    verify(client).deleteKV("/config/test/engine/legacy", true);
                    verify(client).createOrUpdateKV("/config/test/engine/current/region", "west");
                });
    }
}
