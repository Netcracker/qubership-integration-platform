package org.qubership.integration.platform.engine.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.engine.configuration.NamespaceProvider;
import org.qubership.integration.platform.engine.errorhandling.DeploymentRetriableException;
import org.qubership.integration.platform.engine.kubernetes.KubeOperator;
import org.springframework.context.ApplicationEventPublisher;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class VariablesServiceTest {

    private static final String DEFAULT_SECRET_NAME = "default-secret";
    private static final String SECRETS_ROLE_NAME = "cip-secured-variables-reader";

    @Mock
    private ApplicationEventPublisher applicationEventPublisher;
    @Mock
    private KubeOperator operator;
    @Mock
    private NamespaceProvider namespaceProvider;

    @Test
    void shouldKeepVariableSyntaxLiteralInsideVariableValue() {
        VariablesService service = service();
        when(namespaceProvider.getNamespace()).thenReturn("namespace-a");
        service.updateCommonVariables(new HashMap<>(Map.of(
                "A", "value",
                "B", "some-#{A}",
                "C", "some-#{nonexistent}")));

        assertEquals(
                "exchange.getMessage().setBody(\"some-#{A}\")",
                service.injectVariables("exchange.getMessage().setBody(\"#{B}\")"));
        assertEquals(
                "exchange.getMessage().setBody(&quot;some-#{A}&quot;)",
                service.injectVariables("exchange.getMessage().setBody(&quot;#{B}&quot;)", true));
        assertEquals("some-#{nonexistent}", service.injectVariables("#{C}"));
    }

    @Test
    void shouldThrowForMissingPlaceholderAlongsideLiteralVariableReference() {
        VariablesService service = service();
        when(namespaceProvider.getNamespace()).thenReturn("namespace-a");
        service.updateCommonVariables(new HashMap<>(Map.of(
                "A", "value",
                "B", "some-#{A}")));

        DeploymentRetriableException exception = assertThrows(
                DeploymentRetriableException.class,
                () -> service.injectVariables("#{B} #{missing}"));

        assertEquals("Couldn't resolve variables. #{missing} variable doesn't exist", exception.getMessage());
    }

    @Test
    void shouldResolveCommonVariablesAndEscapeXmlWhenRequested() {
        VariablesService service = service();
        when(namespaceProvider.getNamespace()).thenReturn("namespace-a");
        service.updateCommonVariables(new HashMap<>(Map.of(
                "host", "example.org",
                "payload", "<tag&>",
                "empty", "")));

        assertEquals("https://example.org/namespace-a", service.injectVariables("https://#{host}/#{namespace}"));
        assertEquals("body=&lt;tag&amp;&gt;", service.injectVariables("body=#{payload}", true));
        assertEquals("host=example.org", service.injectVariables("host=#{host}&amp;empty=#{empty}"));
        assertNull(service.injectVariables(null));
    }

    private VariablesService service() {
        return new VariablesService(
                applicationEventPublisher,
                operator,
                namespaceProvider,
                DEFAULT_SECRET_NAME,
                SECRETS_ROLE_NAME,
                false);
    }
}
