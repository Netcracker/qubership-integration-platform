package org.qubership.integration.platform.engine.service.deployment.processing.actions.context.routesloaded;

import org.apache.camel.spring.SpringCamelContext;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.engine.model.ChainElementType;
import org.qubership.integration.platform.engine.model.constants.CamelConstants.ChainProperties;
import org.qubership.integration.platform.engine.model.deployment.update.DeploymentConfiguration;
import org.qubership.integration.platform.engine.model.deployment.update.DeploymentInfo;
import org.qubership.integration.platform.engine.model.deployment.update.ElementProperties;
import org.qubership.integration.platform.engine.service.SdsService;

import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class SdsSchedulerJobsRegistrarTest {

    @Test
    void registersSdsSchedulerJobsOnlyForSdsTriggerElements() {
        SdsService sdsService = mock(SdsService.class);
        SdsSchedulerJobsRegistrar registrar = new SdsSchedulerJobsRegistrar(sdsService);
        SpringCamelContext context = mock(SpringCamelContext.class);
        DeploymentInfo deploymentInfo = DeploymentInfo.builder().deploymentId("d1").chainId("c1").build();
        Map<String, String> sdsTrigger = Map.of(
                ChainProperties.ELEMENT_TYPE, ChainElementType.SDS_TRIGGER.getText(),
                ChainProperties.SDS_JOB_ID, "job1");
        DeploymentConfiguration configuration = DeploymentConfiguration.builder()
                .properties(List.of(
                        ElementProperties.builder().properties(sdsTrigger).build(),
                        ElementProperties.builder().properties(Map.of(
                                ChainProperties.ELEMENT_TYPE, ChainElementType.HTTP_TRIGGER.getText()
                        )).build()))
                .build();

        registrar.execute(context, deploymentInfo, configuration);

        verify(sdsService).registerSchedulerJobs(context, deploymentInfo, List.of(sdsTrigger));
    }
}
