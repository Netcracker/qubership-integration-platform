package org.qubership.integration.platform.engine.camel.listeners.actions.routes.started;

import io.quarkus.arc.properties.IfBuildProperty;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import lombok.extern.slf4j.Slf4j;
import org.apache.camel.spi.CamelEvent;
import org.qubership.integration.platform.engine.camel.listeners.EventProcessingAction;
import org.qubership.integration.platform.engine.camel.listeners.helpers.SdsSchedulerJobsRegistrationHelper;
import org.qubership.integration.platform.engine.camel.listeners.qualifiers.OnRouteStarted;
import org.qubership.integration.platform.engine.metadata.DeploymentInfo;
import org.qubership.integration.platform.engine.metadata.ElementInfo;
import org.qubership.integration.platform.engine.metadata.util.MetadataUtil;
import org.qubership.integration.platform.engine.model.ChainElementType;
import org.qubership.integration.platform.engine.service.SdsService;

import java.util.List;

@Slf4j
// Runs after CommitSchedulerJobsAction so an SDS failure cannot skip scheduled Quartz jobs.
@Priority(-100)
@OnRouteStarted
@ApplicationScoped
@IfBuildProperty(name = "cip.sds.enabled", stringValue = "true")
public class RegisterSdsSchedulerJobsAction implements EventProcessingAction<CamelEvent.RouteStartedEvent> {
    @Inject
    SdsService sdsService;

    @Inject
    SdsSchedulerJobsRegistrationHelper sdsSchedulerJobsRegistrationHelper;

    @Override
    public void process(CamelEvent.RouteStartedEvent event) throws Exception {
        DeploymentInfo deploymentInfo = MetadataUtil.getBean(event.getRoute(), DeploymentInfo.class);
        List<ElementInfo> sdsTriggerElements = MetadataUtil.getElementsInfo(event.getRoute())
                .filter(RegisterSdsSchedulerJobsAction::isSdsTrigger)
                .toList();
        for (ElementInfo elementInfo : sdsTriggerElements) {
            if (sdsSchedulerJobsRegistrationHelper.registered(deploymentInfo, elementInfo)) {
                continue;
            }
            sdsService.registerSchedulerJobs(deploymentInfo, elementInfo);
            sdsSchedulerJobsRegistrationHelper.markRegistered(deploymentInfo, elementInfo);
        }
    }

    private static boolean isSdsTrigger(ElementInfo elementInfo) {
        ChainElementType elementType = ChainElementType.fromString(elementInfo.getType());
        return ChainElementType.isSdsTriggerElement(elementType);
    }
}
