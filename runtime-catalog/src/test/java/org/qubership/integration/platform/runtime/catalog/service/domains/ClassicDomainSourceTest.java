package org.qubership.integration.platform.runtime.catalog.service.domains;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.kubernetes.KubeApiException;
import org.qubership.integration.platform.runtime.catalog.kubernetes.KubeOperator;
import org.qubership.integration.platform.runtime.catalog.model.kubernetes.operator.KubeDeployment;
import org.qubership.integration.platform.runtime.catalog.util.EngineDomainUtils;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ClassicDomainSourceTest {
    @Mock
    private KubeOperator operator;
    @Mock
    private EngineDomainUtils domainUtils;

    private ClassicDomainSource source;

    @BeforeEach
    void setUp() {
        source = new ClassicDomainSource(operator, domainUtils);
        ReflectionTestUtils.setField(source, "engineAppCheckLabel", "engine");
    }

    @Test
    void identifiesDomainDiscoveryFailures() {
        KubeApiException failure = new KubeApiException("internal");
        when(operator.getDeploymentsByLabel("engine", "true")).thenThrow(failure);

        KubeApiException error = assertThrows(KubeApiException.class, source::getDomains);

        assertEquals("Failed to discover classic domains.", error.getMessage());
        assertSame(failure, error.getOriginalException());
    }

    @Test
    void distinguishesDeploymentLookupFromPodListing() {
        when(operator.getDeploymentsByLabel("engine", "true")).thenThrow(new KubeApiException("internal"));

        KubeApiException error = assertThrows(KubeApiException.class, () -> source.getDomainPods("orders"));

        assertEquals("Failed to find the deployment for classic domain 'orders'.", error.getMessage());
        verify(operator, never()).getPodsByLabel(anyString(), anyString());
    }

    @Test
    void returnsNoPodsWhenTheDomainHasNoDeployment() {
        when(operator.getDeploymentsByLabel("engine", "true")).thenReturn(List.of());

        assertTrue(source.getDomainPods("orders").isEmpty());
        verify(operator, never()).getPodsByLabel(anyString(), anyString());
    }

    @Test
    void identifiesPodListingFailures() {
        KubeDeployment deployment = KubeDeployment.builder().name("internal-deployment").build();
        when(operator.getDeploymentsByLabel("engine", "true")).thenReturn(List.of(deployment));
        when(domainUtils.getDomainName(deployment)).thenReturn("orders");
        when(operator.getPodsByLabel("name", "internal-deployment")).thenThrow(new KubeApiException("internal"));

        KubeApiException error = assertThrows(KubeApiException.class, () -> source.getDomainPods("orders"));

        assertEquals("Failed to list engine pods for classic domain 'orders'.", error.getMessage());
    }
}
