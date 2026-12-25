package org.qubership.integration.platform.runtime.catalog.service.domains;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.kubernetes.KubeApiException;
import org.qubership.integration.platform.runtime.catalog.kubernetes.KubeOperator;
import org.qubership.integration.platform.runtime.catalog.util.EngineDomainUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;
import static org.qubership.integration.platform.camelk.k8s.CamelKConstants.CAMEL_K_INTEGRATION_LABEL;

@ExtendWith(MockitoExtension.class)
class MicroDomainSourceTest {
    @Mock
    private KubeOperator operator;
    @Mock
    private EngineDomainUtils domainUtils;

    private MicroDomainSource source;

    @BeforeEach
    void setUp() {
        source = new MicroDomainSource(operator, domainUtils);
    }

    @Test
    void identifiesDomainDiscoveryFailures() {
        KubeApiException failure = new KubeApiException("internal");
        when(operator.getDeploymentsByLabel(CAMEL_K_INTEGRATION_LABEL)).thenThrow(failure);

        KubeApiException error = assertThrows(KubeApiException.class, source::getDomains);

        assertEquals("Failed to discover micro-domains.", error.getMessage());
        assertSame(failure, error.getOriginalException());
    }

    @Test
    void identifiesPodListingFailures() {
        when(domainUtils.getDomainLabel()).thenReturn("cip-domain");
        when(operator.getPodsByLabel("cip-domain", "orders")).thenThrow(new KubeApiException("internal"));

        KubeApiException error = assertThrows(KubeApiException.class, () -> source.getDomainPods("orders"));

        assertEquals("Failed to list engine pods for micro-domain 'orders'.", error.getMessage());
    }
}
