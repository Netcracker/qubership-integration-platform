package org.qubership.integration.platform.engine.camel.listeners.actions.routes.started;

import org.apache.camel.Route;
import org.apache.camel.spi.CamelEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.engine.camel.listeners.helpers.SdsSchedulerJobsRegistrationHelper;
import org.qubership.integration.platform.engine.camel.listeners.qualifiers.OnRouteAdded;
import org.qubership.integration.platform.engine.camel.listeners.qualifiers.OnRouteStarted;
import org.qubership.integration.platform.engine.errorhandling.DeploymentRetriableException;
import org.qubership.integration.platform.engine.metadata.ChainInfo;
import org.qubership.integration.platform.engine.metadata.DeploymentInfo;
import org.qubership.integration.platform.engine.metadata.ElementInfo;
import org.qubership.integration.platform.engine.metadata.util.BeanNotFoundException;
import org.qubership.integration.platform.engine.metadata.util.MetadataUtil;
import org.qubership.integration.platform.engine.model.ChainElementType;
import org.qubership.integration.platform.engine.service.SdsService;
import org.qubership.integration.platform.engine.testutils.DisplayNameUtils;

import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayNameGeneration(DisplayNameUtils.ReplaceCamelCase.class)
class RegisterSdsSchedulerJobsActionTest {

    private static final String SDS_TRIGGER_TYPE = "sds-trigger";
    private static final String NON_SDS_TRIGGER_TYPE = "http-trigger";

    @Mock
    private SdsService sdsService;

    @Mock
    private SdsSchedulerJobsRegistrationHelper sdsSchedulerJobsRegistrationHelper;

    @Mock
    private CamelEvent.RouteStartedEvent event;

    @Mock
    private Route route;

    @Mock
    private DeploymentInfo deploymentInfo;

    @Mock
    private ChainInfo chainInfo;

    @Mock
    private ElementInfo elementInfo;

    @Mock
    private ElementInfo anotherElementInfo;

    private RegisterSdsSchedulerJobsAction action;

    @BeforeEach
    void setUp() {
        action = new RegisterSdsSchedulerJobsAction();
        action.sdsService = sdsService;
        action.sdsSchedulerJobsRegistrationHelper = sdsSchedulerJobsRegistrationHelper;

        lenient().when(event.getRoute()).thenReturn(route);
    }

    @Test
    void shouldBeSubscribedToRouteStartedEvents() {
        assertTrue(RegisterSdsSchedulerJobsAction.class.isAnnotationPresent(OnRouteStarted.class));
        assertFalse(RegisterSdsSchedulerJobsAction.class.isAnnotationPresent(OnRouteAdded.class));
    }

    @Test
    void shouldRegisterSchedulerJobAndMarkElementRegisteredWhenElementIsSdsTrigger() throws Exception {
        when(elementInfo.getType()).thenReturn(SDS_TRIGGER_TYPE);

        try (MockedStatic<MetadataUtil> metadataUtil = mockStatic(MetadataUtil.class);
             MockedStatic<ChainElementType> chainElementType = mockStatic(ChainElementType.class)) {
            metadataUtil.when(() -> MetadataUtil.getBean(route, DeploymentInfo.class)).thenReturn(deploymentInfo);
            metadataUtil.when(() -> MetadataUtil.getElementsInfo(route)).thenReturn(Stream.of(elementInfo));

            chainElementType.when(() -> ChainElementType.fromString(SDS_TRIGGER_TYPE)).thenReturn(null);
            chainElementType.when(() -> ChainElementType.isSdsTriggerElement(null)).thenReturn(true);

            action.process(event);

            verify(sdsService).registerSchedulerJobs(deploymentInfo, elementInfo);
            verify(sdsSchedulerJobsRegistrationHelper).markRegistered(deploymentInfo, elementInfo);
        }
    }

    @Test
    void shouldSkipElementWhenElementIsNotSdsTrigger() throws Exception {
        when(elementInfo.getType()).thenReturn(NON_SDS_TRIGGER_TYPE);

        try (MockedStatic<MetadataUtil> metadataUtil = mockStatic(MetadataUtil.class);
             MockedStatic<ChainElementType> chainElementType = mockStatic(ChainElementType.class)) {
            metadataUtil.when(() -> MetadataUtil.getBean(route, DeploymentInfo.class)).thenReturn(deploymentInfo);
            metadataUtil.when(() -> MetadataUtil.getElementsInfo(route)).thenReturn(Stream.of(elementInfo));

            chainElementType.when(() -> ChainElementType.fromString(NON_SDS_TRIGGER_TYPE)).thenReturn(null);
            chainElementType.when(() -> ChainElementType.isSdsTriggerElement(null)).thenReturn(false);

            action.process(event);

            verifyNoInteractions(sdsService, sdsSchedulerJobsRegistrationHelper);
        }
    }

    @Test
    void shouldSkipElementWhenElementWasAlreadyRegistered() throws Exception {
        when(elementInfo.getType()).thenReturn(SDS_TRIGGER_TYPE);
        when(sdsSchedulerJobsRegistrationHelper.registered(deploymentInfo, elementInfo)).thenReturn(true);

        try (MockedStatic<MetadataUtil> metadataUtil = mockStatic(MetadataUtil.class);
             MockedStatic<ChainElementType> chainElementType = mockStatic(ChainElementType.class)) {
            metadataUtil.when(() -> MetadataUtil.getBean(route, DeploymentInfo.class)).thenReturn(deploymentInfo);
            metadataUtil.when(() -> MetadataUtil.getElementsInfo(route)).thenReturn(Stream.of(elementInfo));

            chainElementType.when(() -> ChainElementType.fromString(SDS_TRIGGER_TYPE)).thenReturn(null);
            chainElementType.when(() -> ChainElementType.isSdsTriggerElement(null)).thenReturn(true);

            action.process(event);

            verifyNoInteractions(sdsService);
            verify(sdsSchedulerJobsRegistrationHelper, never()).markRegistered(deploymentInfo, elementInfo);
        }
    }

    @Test
    void shouldNotRegisterElementAgainWhenRouteStartsSecondTime() throws Exception {
        action.sdsSchedulerJobsRegistrationHelper = new SdsSchedulerJobsRegistrationHelper();
        when(deploymentInfo.getChain()).thenReturn(chainInfo);
        when(chainInfo.getId()).thenReturn("chain-1");
        when(elementInfo.getId()).thenReturn("element-1");
        when(elementInfo.getType()).thenReturn(SDS_TRIGGER_TYPE);

        try (MockedStatic<MetadataUtil> metadataUtil = mockStatic(MetadataUtil.class);
             MockedStatic<ChainElementType> chainElementType = mockStatic(ChainElementType.class)) {
            metadataUtil.when(() -> MetadataUtil.getBean(route, DeploymentInfo.class)).thenReturn(deploymentInfo);
            metadataUtil.when(() -> MetadataUtil.getElementsInfo(route))
                .thenAnswer(invocation -> Stream.of(elementInfo));

            chainElementType.when(() -> ChainElementType.fromString(SDS_TRIGGER_TYPE)).thenReturn(null);
            chainElementType.when(() -> ChainElementType.isSdsTriggerElement(null)).thenReturn(true);

            action.process(event);
            action.process(event);

            verify(sdsService).registerSchedulerJobs(deploymentInfo, elementInfo);
        }
    }

    @Test
    void shouldRegisterSchedulerJobsForAllSdsTriggerElements() throws Exception {
        when(elementInfo.getType()).thenReturn(SDS_TRIGGER_TYPE);
        when(anotherElementInfo.getType()).thenReturn(SDS_TRIGGER_TYPE);

        try (MockedStatic<MetadataUtil> metadataUtil = mockStatic(MetadataUtil.class);
             MockedStatic<ChainElementType> chainElementType = mockStatic(ChainElementType.class)) {
            metadataUtil.when(() -> MetadataUtil.getBean(route, DeploymentInfo.class)).thenReturn(deploymentInfo);
            metadataUtil.when(() -> MetadataUtil.getElementsInfo(route))
                .thenReturn(Stream.of(elementInfo, anotherElementInfo));

            chainElementType.when(() -> ChainElementType.fromString(SDS_TRIGGER_TYPE)).thenReturn(null);
            chainElementType.when(() -> ChainElementType.isSdsTriggerElement(null)).thenReturn(true);

            action.process(event);

            verify(sdsService).registerSchedulerJobs(deploymentInfo, elementInfo);
            verify(sdsService).registerSchedulerJobs(deploymentInfo, anotherElementInfo);
            verify(sdsSchedulerJobsRegistrationHelper).markRegistered(deploymentInfo, elementInfo);
            verify(sdsSchedulerJobsRegistrationHelper).markRegistered(deploymentInfo, anotherElementInfo);
        }
    }

    @Test
    void shouldRegisterOnlySdsTriggerElementsWhenRouteContainsMixedElements() throws Exception {
        when(elementInfo.getType()).thenReturn(SDS_TRIGGER_TYPE);
        when(anotherElementInfo.getType()).thenReturn(NON_SDS_TRIGGER_TYPE);

        try (MockedStatic<MetadataUtil> metadataUtil = mockStatic(MetadataUtil.class);
             MockedStatic<ChainElementType> chainElementType = mockStatic(ChainElementType.class)) {
            metadataUtil.when(() -> MetadataUtil.getBean(route, DeploymentInfo.class)).thenReturn(deploymentInfo);
            metadataUtil.when(() -> MetadataUtil.getElementsInfo(route))
                .thenReturn(Stream.of(elementInfo, anotherElementInfo));

            chainElementType.when(() -> ChainElementType.fromString(SDS_TRIGGER_TYPE)).thenReturn(null);
            chainElementType.when(() -> ChainElementType.fromString(NON_SDS_TRIGGER_TYPE)).thenReturn(null);
            chainElementType.when(() -> ChainElementType.isSdsTriggerElement(null))
                .thenReturn(true, false);

            action.process(event);

            verify(sdsService).registerSchedulerJobs(deploymentInfo, elementInfo);
            verify(sdsService, never()).registerSchedulerJobs(deploymentInfo, anotherElementInfo);
            verify(sdsSchedulerJobsRegistrationHelper).markRegistered(deploymentInfo, elementInfo);
            verify(sdsSchedulerJobsRegistrationHelper, never()).markRegistered(deploymentInfo, anotherElementInfo);
        }
    }

    @Test
    void shouldNotRegisterAnythingWhenRouteDoesNotContainElements() throws Exception {
        try (MockedStatic<MetadataUtil> metadataUtil = mockStatic(MetadataUtil.class)) {
            metadataUtil.when(() -> MetadataUtil.getBean(route, DeploymentInfo.class)).thenReturn(deploymentInfo);
            metadataUtil.when(() -> MetadataUtil.getElementsInfo(route)).thenReturn(Stream.empty());

            action.process(event);

            verifyNoInteractions(sdsService, sdsSchedulerJobsRegistrationHelper);
        }
    }

    @ParameterizedTest
    @MethodSource("registrationExceptions")
    void shouldNotMarkElementRegisteredWhenSchedulerJobRegistrationFails(RuntimeException exception) {
        when(elementInfo.getType()).thenReturn(SDS_TRIGGER_TYPE);
        doThrow(exception)
            .when(sdsService)
            .registerSchedulerJobs(deploymentInfo, elementInfo);

        try (MockedStatic<MetadataUtil> metadataUtil = mockStatic(MetadataUtil.class);
             MockedStatic<ChainElementType> chainElementType = mockStatic(ChainElementType.class)) {
            metadataUtil.when(() -> MetadataUtil.getBean(route, DeploymentInfo.class)).thenReturn(deploymentInfo);
            metadataUtil.when(() -> MetadataUtil.getElementsInfo(route)).thenReturn(Stream.of(elementInfo));

            chainElementType.when(() -> ChainElementType.fromString(SDS_TRIGGER_TYPE)).thenReturn(null);
            chainElementType.when(() -> ChainElementType.isSdsTriggerElement(null)).thenReturn(true);

            RuntimeException result = assertThrows(RuntimeException.class, () -> action.process(event));

            assertSame(exception, result);
            verify(sdsService).registerSchedulerJobs(deploymentInfo, elementInfo);
            verify(sdsSchedulerJobsRegistrationHelper, never()).markRegistered(deploymentInfo, elementInfo);
        }
    }

    @Test
    void shouldNotDuplicateFirstJobWhenSecondJobRegistrationFailsAndRouteStartsAgain() throws Exception {
        action.sdsSchedulerJobsRegistrationHelper = new SdsSchedulerJobsRegistrationHelper();
        when(deploymentInfo.getChain()).thenReturn(chainInfo);
        when(chainInfo.getId()).thenReturn("chain-1");
        when(elementInfo.getId()).thenReturn("element-1");
        when(anotherElementInfo.getId()).thenReturn("element-2");
        when(elementInfo.getType()).thenReturn(SDS_TRIGGER_TYPE);
        when(anotherElementInfo.getType()).thenReturn(SDS_TRIGGER_TYPE);

        RuntimeException exception = new DeploymentRetriableException("SDS unavailable");
        doNothing().when(sdsService).registerSchedulerJobs(deploymentInfo, elementInfo);
        doThrow(exception)
            .doNothing()
            .when(sdsService)
            .registerSchedulerJobs(deploymentInfo, anotherElementInfo);

        try (MockedStatic<MetadataUtil> metadataUtil = mockStatic(MetadataUtil.class);
             MockedStatic<ChainElementType> chainElementType = mockStatic(ChainElementType.class)) {
            metadataUtil.when(() -> MetadataUtil.getBean(route, DeploymentInfo.class)).thenReturn(deploymentInfo);
            metadataUtil.when(() -> MetadataUtil.getElementsInfo(route))
                .thenAnswer(invocation -> Stream.of(elementInfo, anotherElementInfo));

            chainElementType.when(() -> ChainElementType.fromString(SDS_TRIGGER_TYPE)).thenReturn(null);
            chainElementType.when(() -> ChainElementType.isSdsTriggerElement(null)).thenReturn(true);

            RuntimeException result = assertThrows(RuntimeException.class, () -> action.process(event));

            assertSame(exception, result);
            assertTrue(action.sdsSchedulerJobsRegistrationHelper.registered(deploymentInfo, elementInfo));
            assertFalse(action.sdsSchedulerJobsRegistrationHelper.registered(deploymentInfo, anotherElementInfo));

            action.process(event);

            verify(sdsService, times(1)).registerSchedulerJobs(deploymentInfo, elementInfo);
            verify(sdsService, times(2)).registerSchedulerJobs(deploymentInfo, anotherElementInfo);
            assertTrue(action.sdsSchedulerJobsRegistrationHelper.registered(deploymentInfo, elementInfo));
            assertTrue(action.sdsSchedulerJobsRegistrationHelper.registered(deploymentInfo, anotherElementInfo));
        }
    }

    private static Stream<RuntimeException> registrationExceptions() {
        return Stream.of(
            new BeanNotFoundException("SdsTriggerInfo-snapshot-element-1"),
            new DeploymentRetriableException("Unable to register jobs to scheduling-service (SDS)"));
    }
}
