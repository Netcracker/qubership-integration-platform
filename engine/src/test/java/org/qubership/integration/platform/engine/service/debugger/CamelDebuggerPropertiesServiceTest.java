package org.qubership.integration.platform.engine.service.debugger;

import org.apache.camel.Exchange;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.support.DefaultExchange;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.engine.model.deployment.properties.CamelDebuggerProperties;
import org.qubership.integration.platform.engine.model.deployment.update.DeploymentInfo;
import org.qubership.integration.platform.engine.model.logging.ChainRuntimeConfiguration;
import org.qubership.integration.platform.engine.model.logging.SessionsLoggingLevel;
import org.qubership.integration.platform.engine.service.runtimecfg.ChainRuntimeConfigurationService;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CamelDebuggerPropertiesServiceTest {

    private static final String CHAIN_ID = "chain";
    private static final String DEPLOYMENT_ID = "deployment";

    private final ChainRuntimeConfigurationService runtimeConfigurationService = mock(ChainRuntimeConfigurationService.class);
    private final CamelDebuggerPropertiesService service = new CamelDebuggerPropertiesService(runtimeConfigurationService);

    @BeforeEach
    void registerDeployment() {
        service.putDeployProperties(CamelDebuggerProperties.builder()
            .deploymentInfo(DeploymentInfo.builder().chainId(CHAIN_ID).deploymentId(DEPLOYMENT_ID).build())
            .build());
    }

    @Test
    void keepsTheOriginalConfigurationOnAnInFlightExchange() {
        ChainRuntimeConfiguration original = ChainRuntimeConfiguration.builder()
            .sessionsLoggingLevel(SessionsLoggingLevel.DEBUG)
            .build();
        ChainRuntimeConfiguration updated = ChainRuntimeConfiguration.builder()
            .sessionsLoggingLevel(SessionsLoggingLevel.INFO)
            .build();
        DefaultCamelContext context = new DefaultCamelContext();
        Exchange inFlight = new DefaultExchange(context);
        Exchange newExchange = new DefaultExchange(context);

        when(runtimeConfigurationService.getEffectiveRuntimeConfiguration(CHAIN_ID)).thenReturn(original);
        assertSame(original, service.getProperties(inFlight, DEPLOYMENT_ID).getRuntimeProperties(inFlight));

        when(runtimeConfigurationService.getEffectiveRuntimeConfiguration(CHAIN_ID)).thenReturn(updated);
        assertSame(updated, service.getProperties(newExchange, DEPLOYMENT_ID).getRuntimeProperties(newExchange));
        assertSame(original, service.getProperties(inFlight, DEPLOYMENT_ID).getRuntimeProperties(inFlight));
    }
}
