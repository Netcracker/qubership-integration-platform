package org.qubership.integration.platform.engine.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.engine.configuration.ApplicationAutoConfiguration;
import org.qubership.integration.platform.engine.configuration.NamespaceProvider;
import org.qubership.integration.platform.engine.controlplane.ChainRouteRegistry;
import org.qubership.integration.platform.engine.controlplane.ControlPlaneService;
import org.qubership.integration.platform.engine.errorhandling.DeploymentRetriableException;
import org.qubership.integration.platform.engine.kubernetes.KubeOperator;
import org.qubership.integration.platform.engine.model.deployment.update.DeploymentConfiguration;
import org.qubership.integration.platform.engine.model.deployment.update.DeploymentInfo;
import org.qubership.integration.platform.engine.model.deployment.update.DeploymentRouteUpdate;
import org.qubership.integration.platform.engine.model.deployment.update.RouteType;
import org.qubership.integration.platform.engine.service.deployment.processing.actions.context.before.RegisterRoutesInControlPlaneAction;
import org.springframework.context.ApplicationEventPublisher;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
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
    void shouldKeepVariableSyntaxLiteralInScript() {
        VariablesService service = serviceWithVariables();

        assertEquals(
                "exchange.getMessage().setBody(\"some-#{A}\")",
                service.injectVariables("exchange.getMessage().setBody(\"#{B}\")"));
    }

    @Test
    void shouldKeepVariableSyntaxLiteralInXml() {
        VariablesService service = serviceWithVariables();

        assertEquals(
                "exchange.getMessage().setBody(&quot;some-#{A}&quot;)",
                service.injectVariables("exchange.getMessage().setBody(&quot;#{B}&quot;)", true));
    }

    @Test
    void shouldKeepUnknownReferenceInsideVariableValue() {
        assertEquals("some-#{nonexistent}", serviceWithVariables().injectVariables("#{C}"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void shouldPreferVariableValueOverDefault(boolean escapeXml) {
        assertEquals("value", serviceWithVariables().injectVariables("#{A:-fallback}", escapeXml));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void shouldUseDefaultForMissingVariable(boolean escapeXml) {
        assertEquals("fallback", serviceWithVariables().injectVariables("#{missing:-fallback}", escapeXml));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void shouldThrowForMissingPlaceholderAlongsideLiteralVariableReference(boolean escapeXml) {
        VariablesService service = serviceWithVariables();

        DeploymentRetriableException exception = assertThrows(
                DeploymentRetriableException.class,
                () -> service.injectVariables("#{B} #{missing}", escapeXml));

        assertEquals("Couldn't resolve variables. #{missing} variable doesn't exist", exception.getMessage());
    }

    @Test
    void shouldResolveCommonVariableAndNamespace() {
        assertEquals("https://example.org/namespace-a",
                serviceWithVariables().injectVariables("https://#{host}/#{namespace}"));
    }

    @Test
    void shouldEscapeXmlWhenRequested() {
        assertEquals("body=&lt;tag&amp;&gt;", serviceWithVariables().injectVariables("body=#{payload}", true));
    }

    @Test
    void shouldRemoveEmptyQueryProperty() {
        assertEquals("host=example.org", serviceWithVariables().injectVariables("host=#{host}&amp;empty=#{empty}"));
    }

    @Test
    void shouldReturnNullForNullInput() {
        assertNull(service().injectVariables(null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"B", "C"})
    void shouldPreserveLiteralReferencesWhenRegisteringRoutes(String name) {
        VariablesService variables = serviceWithVariables();
        ControlPlaneService controlPlane = mock(ControlPlaneService.class);
        String path = "http://backend/#{" + name + "}";
        DeploymentRouteUpdate route = DeploymentRouteUpdate.builder()
                .type(RouteType.EXTERNAL_SENDER).variableName("prefix").path(path).build();
        DeploymentConfiguration configuration = DeploymentConfiguration.builder().routes(List.of(route)).build();
        variables.resolveVariablesInRoutes(configuration);
        String resolved = route.getPath();
        ChainRouteRegistry registry = new ChainRouteRegistry();
        RegisterRoutesInControlPlaneAction registration = new RegisterRoutesInControlPlaneAction(
                controlPlane, mock(ApplicationAutoConfiguration.class), registry);

        registration.execute(null, DeploymentInfo.builder().chainId("chain").deploymentId("id").build(), configuration);

        assertEquals(resolved, registry.getUnsharedRoutes("chain", "id").getFirst().getPath());
    }

    private VariablesService serviceWithVariables() {
        VariablesService service = service();
        when(namespaceProvider.getNamespace()).thenReturn("namespace-a");
        service.updateCommonVariables(new HashMap<>(Map.of(
                "A", "value",
                "B", "some-#{A}",
                "C", "some-#{nonexistent}",
                "host", "example.org",
                "payload", "<tag&>",
                "empty", "")));
        return service;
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
