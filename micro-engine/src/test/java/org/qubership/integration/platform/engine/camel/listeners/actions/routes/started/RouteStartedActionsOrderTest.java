package org.qubership.integration.platform.engine.camel.listeners.actions.routes.started;

import io.quarkus.arc.All;
import io.quarkus.test.InjectMock;
import io.quarkus.test.component.QuarkusComponentTest;
import io.quarkus.test.component.TestConfigProperty;
import jakarta.inject.Inject;
import org.apache.camel.Route;
import org.apache.camel.spi.CamelEvent;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.qubership.integration.platform.engine.camel.listeners.EventProcessingAction;
import org.qubership.integration.platform.engine.camel.listeners.RouteEventListener;
import org.qubership.integration.platform.engine.camel.listeners.helpers.SdsSchedulerJobsRegistrationHelper;
import org.qubership.integration.platform.engine.camel.listeners.qualifiers.OnRouteStarted;
import org.qubership.integration.platform.engine.errorhandling.DeploymentRetriableException;
import org.qubership.integration.platform.engine.metadata.DeploymentInfo;
import org.qubership.integration.platform.engine.metadata.ElementInfo;
import org.qubership.integration.platform.engine.metadata.util.MetadataUtil;
import org.qubership.integration.platform.engine.model.ChainElementType;
import org.qubership.integration.platform.engine.service.QuartzSchedulerService;
import org.qubership.integration.platform.engine.service.SdsService;
import org.qubership.integration.platform.engine.testutils.DisplayNameUtils;

import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@QuarkusComponentTest(value = {CommitSchedulerJobsAction.class, RegisterSdsSchedulerJobsAction.class})
@DisplayNameGeneration(DisplayNameUtils.ReplaceCamelCase.class)
@TestConfigProperty(key = "cip.sds.enabled", value = "true")
class RouteStartedActionsOrderTest {

    @Inject
    @All
    @OnRouteStarted
    List<EventProcessingAction<CamelEvent.RouteStartedEvent>> actions;

    @Inject
    RouteEventListener listener;

    @InjectMock
    QuartzSchedulerService quartzSchedulerService;

    @InjectMock
    SdsService sdsService;

    @InjectMock
    SdsSchedulerJobsRegistrationHelper sdsSchedulerJobsRegistrationHelper;

    @Test
    void shouldResolveCommitActionBeforeSdsRegistrationAction() {
        assertEquals(2, actions.size());
        assertInstanceOf(CommitSchedulerJobsAction.class, actions.get(0));
        assertInstanceOf(RegisterSdsSchedulerJobsAction.class, actions.get(1));
    }

    @Test
    void shouldCommitScheduledJobsWhenSdsRegistrationFails() throws Exception {
        CamelEvent.RouteStartedEvent event = mock(CamelEvent.RouteStartedEvent.class);
        Route route = mock(Route.class);
        DeploymentInfo deploymentInfo = mock(DeploymentInfo.class);
        ElementInfo elementInfo = mock(ElementInfo.class);
        when(event.getRoute()).thenReturn(route);
        when(elementInfo.getType()).thenReturn("sds-trigger");
        when(sdsSchedulerJobsRegistrationHelper.registered(deploymentInfo, elementInfo)).thenReturn(false);
        doThrow(new DeploymentRetriableException("SDS unavailable"))
            .when(sdsService)
            .registerSchedulerJobs(deploymentInfo, elementInfo);

        try (MockedStatic<MetadataUtil> metadataUtil = mockStatic(MetadataUtil.class);
             MockedStatic<ChainElementType> chainElementType = mockStatic(ChainElementType.class)) {
            metadataUtil.when(() -> MetadataUtil.getBean(route, DeploymentInfo.class)).thenReturn(deploymentInfo);
            metadataUtil.when(() -> MetadataUtil.getElementsInfo(route)).thenReturn(Stream.of(elementInfo));
            chainElementType.when(() -> ChainElementType.fromString("sds-trigger")).thenReturn(null);
            chainElementType.when(() -> ChainElementType.isSdsTriggerElement(null)).thenReturn(true);

            assertThrows(DeploymentRetriableException.class, () -> listener.notify(event));
        }

        verify(quartzSchedulerService).commitScheduledJobs();
        verify(sdsService).registerSchedulerJobs(deploymentInfo, elementInfo);
        verify(sdsSchedulerJobsRegistrationHelper, never()).markRegistered(deploymentInfo, elementInfo);
    }
}
