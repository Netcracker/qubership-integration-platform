package org.qubership.integration.platform.engine.configuration.camel.quartz;

import org.junit.jupiter.api.Test;
import org.quartz.impl.StdSchedulerFactory;
import org.qubership.integration.platform.engine.configuration.ServerConfiguration;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Properties;
import javax.sql.DataSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CamelQuartzConfigurationTest {

    @Test
    void configuresStandbyAwareJobStore() {
        ServerConfiguration serverConfiguration = mock(ServerConfiguration.class);
        when(serverConfiguration.getDomain()).thenReturn("default");
        CamelQuartzConfiguration configuration = new CamelQuartzConfiguration(
                serverConfiguration,
                mock(DataSource.class),
                "engine");
        ReflectionTestUtils.setField(configuration, "threadPoolCount", "10");

        Properties properties = configuration.camelQuartzProperties(props -> { });

        assertEquals(
                StandbyAwareJobStore.class.getName(),
                properties.getProperty(StdSchedulerFactory.PROP_JOB_STORE_CLASS));
    }
}
