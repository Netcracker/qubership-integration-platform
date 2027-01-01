package org.qubership.integration.platform.engine.service;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.engine.camel.dsl.preprocess.preprocessors.VariablesInjectorPreprocessor;
import org.qubership.integration.platform.engine.configuration.ApplicationConfiguration;
import org.qubership.integration.platform.engine.configuration.camel.StartupErrorHandlingConfiguration;
import org.qubership.integration.platform.engine.consul.KVNotFoundException;
import org.qubership.integration.platform.engine.consul.updates.UpdateGetterHelper;
import org.qubership.integration.platform.engine.controlplane.ControlPlaneService;
import org.qubership.integration.platform.engine.errorhandling.DeploymentRetriableException;
import org.qubership.integration.platform.engine.errorhandling.KubeApiException;
import org.qubership.integration.platform.engine.kubernetes.KubeOperator;
import org.qubership.integration.platform.engine.metadata.RouteRegistrationInfo;
import org.qubership.integration.platform.engine.metadata.RouteType;
import org.qubership.integration.platform.engine.model.constants.CamelConstants;
import org.qubership.integration.platform.engine.testutils.DisplayNameUtils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayNameGeneration(DisplayNameUtils.ReplaceCamelCase.class)
class VariablesServiceTest {

    private static final String SECRETS_ROLE_NAME = "cip-secured-variables-reader";
    private static final String DEFAULT_SECRET_NAME = "default-secret";

    @Mock
    private KubeOperator operator;
    @Mock
    private ApplicationConfiguration applicationConfiguration;
    @Mock
    private UpdateGetterHelper<Map<String, String>> commonVariablesUpdateGetter;
    @Mock
    private StartupErrorHandlingConfiguration startupErrorHandlingConfiguration;

    @Test
    void shouldInjectCommonVariablesAndNamespaceWhenCommonVariablesRefreshes() {
        VariablesService service = service(false);
        when(applicationConfiguration.getNamespace()).thenReturn("namespace-a");
        stubCommonVariables(Map.of("host", "example.org"));

        service.refreshCommonVariables();

        assertEquals("https://example.org/namespace-a", service.injectVariables("https://#{host}/#{namespace}"));
    }

    @Test
    void shouldEscapeCommonVariablesWhenRequested() {
        VariablesService service = service(false);
        when(applicationConfiguration.getNamespace()).thenReturn("namespace-a");
        stubCommonVariables(Map.of("payload", "<tag&>"));

        service.refreshCommonVariables();

        assertEquals("body=&lt;tag&amp;&gt;", service.injectVariables("body=#{payload}", true));
    }

    @Test
    void shouldRemoveEmptyQueryPropertyBeforeInjectingVariables() {
        VariablesService service = service(false);
        when(applicationConfiguration.getNamespace()).thenReturn("namespace-a");
        stubCommonVariables(Map.of("host", "example.org", "empty", ""));

        service.refreshCommonVariables();

        assertEquals("host=example.org", service.injectVariables("host=#{host}&amp;empty=#{empty}"));
    }

    @Test
    void shouldUseOnlyNamespaceWhenCommonVariablesAreMissing() {
        VariablesService service = service(false);
        when(applicationConfiguration.getNamespace()).thenReturn("namespace-a");
        doThrow(new KVNotFoundException("missing"))
                .when(commonVariablesUpdateGetter)
                .checkForUpdates(any());

        service.refreshCommonVariables();

        assertEquals("namespace-a", service.injectVariables("#{namespace}"));
    }

    @Test
    void shouldInjectSecuredVariablesAndSkipDefaultSecretWhenDisabled() {
        VariablesService service = service(false);
        when(operator.getSecretsFromRole(SECRETS_ROLE_NAME)).thenReturn(Map.of(
                DEFAULT_SECRET_NAME, Map.of("password", "default-password"),
                "custom-secret", Map.of("token", "secret-token")
        ));

        service.refreshSecuredVariables();

        assertEquals("secret-token", service.injectVariables("#{custom-secret:token}"));
        assertThrows(DeploymentRetriableException.class, () -> service.injectVariables("#{password}"));
    }

    @Test
    void shouldInjectDefaultSecretVariablesWhenEnabled() {
        VariablesService service = service(true);
        when(operator.getSecretsFromRole(SECRETS_ROLE_NAME)).thenReturn(Map.of(
                DEFAULT_SECRET_NAME, Map.of("password", "default-password")
        ));

        service.refreshSecuredVariables();

        assertEquals("default-password", service.injectVariables("#{password}"));
    }

    @Test
    void shouldInjectVariablesToExchangeProperties() {
        VariablesService service = service(false);
        when(applicationConfiguration.getNamespace()).thenReturn("namespace-a");
        stubCommonVariables(Map.of("host", "example.org"));
        Map<String, Object> properties = new HashMap<>();

        service.refreshCommonVariables();
        service.injectVariablesToExchangeProperties(properties);

        assertInstanceOf(MergedVariablesMap.class, properties.get(CamelConstants.Properties.VARIABLES_PROPERTY_MAP_NAME));
        @SuppressWarnings("unchecked")
        Map<String, Object> variables = (Map<String, Object>) properties.get(CamelConstants.Properties.VARIABLES_PROPERTY_MAP_NAME);
        assertEquals("example.org", variables.get("host"));
        assertEquals("namespace-a", variables.get("namespace"));
    }

    @Test
    void shouldDetectVariableReferences() {
        VariablesService service = service(false);

        assertTrue(service.hasVariableReferences("host=#{host}"));
        assertFalse(service.hasVariableReferences("host=${host}"));
    }

    @Test
    void shouldThrowWhenVariableCannotBeResolved() {
        VariablesService service = service(false);

        DeploymentRetriableException exception = assertThrows(
                DeploymentRetriableException.class,
                () -> service.injectVariables("host=#{missing}"));

        assertEquals("Couldn't resolve variables. #{missing} variable doesn't exist", exception.getMessage());
    }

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
    void shouldIgnoreInitializationErrorsWhenConfigured() {
        VariablesService service = service(false);
        KubeApiException exception = new KubeApiException("kube is unavailable");
        when(operator.getSecretsFromRole(SECRETS_ROLE_NAME)).thenThrow(exception);
        when(operator.isDevmode()).thenReturn(false);
        when(startupErrorHandlingConfiguration.ignoreVariablesErrors()).thenReturn(true);

        assertDoesNotThrow(service::initialize);
    }

    @Test
    void shouldPropagateInitializationErrorsWhenNotIgnored() {
        VariablesService service = service(false);
        KubeApiException exception = new KubeApiException("kube is unavailable");
        when(operator.getSecretsFromRole(SECRETS_ROLE_NAME)).thenThrow(exception);
        when(operator.isDevmode()).thenReturn(false);
        when(startupErrorHandlingConfiguration.ignoreVariablesErrors()).thenReturn(false);

        assertSame(exception, assertThrows(KubeApiException.class, service::initialize));
    }

    @ParameterizedTest
    @ValueSource(strings = {"B", "C"})
    void shouldPreserveLiteralReferencesWhenRegisteringRoutes(String name) throws Exception {
        VariablesService variables = serviceWithVariables();
        ControlPlaneService controlPlane = mock(ControlPlaneService.class);
        String path = "http://backend/#{" + name + "}";
        String resolved = new VariablesInjectorPreprocessor(variables).apply(path);
        RouteRegistrationInfo route = RouteRegistrationInfo.builder()
                .type(RouteType.EXTERNAL_SENDER).variableName("prefix").path(resolved).build();
        RouteRegistrationService registration = new RouteRegistrationService(
                controlPlane, applicationConfiguration);

        registration.registerRoutes(List.of(route));

        verify(controlPlane).postEgressGatewayRoutes(argThat(posted -> resolved.equals(posted.getPath())));
    }

    @Test
    void shouldNotBlockVariablesUpdateWhileInjectionIsRunning() throws Exception {
        VariablesService service = service(false);
        when(applicationConfiguration.getNamespace()).thenReturn("namespace-a");
        Map<String, String> variables = new HashMap<>();
        for (int i = 0; i < 100; i++) {
            variables.put("empty" + i, "");
        }
        stubCommonVariables(variables);
        service.refreshCommonVariables();
        String text = "lorem ipsum dolor sit amet ".repeat(10_000);

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch readerStarted = new CountDownLatch(1);
            Future<String> reader = executor.submit(() -> {
                readerStarted.countDown();
                return service.injectVariables(text);
            });
            readerStarted.await();
            Thread.sleep(50);

            stubCommonVariables(Map.of("host", "example.org"));
            executor.submit(service::refreshCommonVariables).get(10, TimeUnit.SECONDS);

            assertFalse(reader.isDone());
            reader.get(60, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void shouldInjectConsistentVariablesWhileVariablesAreUpdated() throws Exception {
        VariablesService service = service(false);
        when(applicationConfiguration.getNamespace()).thenReturn("namespace-a");
        AtomicBoolean stop = new AtomicBoolean();
        int[] version = {0};
        doAnswer(invocation -> {
            Consumer<Map<String, String>> consumer = invocation.getArgument(0);
            String value = "v" + version[0];
            consumer.accept(new HashMap<>(Map.of("X", value, "Y", value)));
            return null;
        }).when(commonVariablesUpdateGetter).checkForUpdates(any());
        service.refreshCommonVariables();

        ExecutorService executor = Executors.newFixedThreadPool(5);
        try {
            List<Future<Integer>> readers = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                readers.add(executor.submit(() -> {
                    int reads = 0;
                    while (!stop.get()) {
                        String[] parts = service.injectVariables("#{X}-#{Y}").split("-");
                        assertEquals(parts[0], parts[1]);
                        reads++;
                    }
                    return reads;
                }));
            }
            executor.submit(() -> {
                for (int i = 1; i <= 2000; i++) {
                    version[0] = i;
                    service.refreshCommonVariables();
                }
            }).get(60, TimeUnit.SECONDS);
            stop.set(true);

            for (Future<Integer> reader : readers) {
                assertTrue(reader.get(10, TimeUnit.SECONDS) > 0);
            }
            assertEquals("v2000-v2000", service.injectVariables("#{X}-#{Y}"));
        } finally {
            executor.shutdownNow();
        }
    }

    private VariablesService serviceWithVariables() {
        VariablesService service = service(false);
        when(applicationConfiguration.getNamespace()).thenReturn("namespace-a");
        stubCommonVariables(Map.of("A", "value", "B", "some-#{A}", "C", "some-#{nonexistent}"));
        service.refreshCommonVariables();
        return service;
    }

    private VariablesService service(boolean defaultSecretEnabled) {
        return new VariablesService(
                operator,
                applicationConfiguration,
                commonVariablesUpdateGetter,
                SECRETS_ROLE_NAME,
                DEFAULT_SECRET_NAME,
                defaultSecretEnabled,
                startupErrorHandlingConfiguration);
    }

    private void stubCommonVariables(Map<String, String> variables) {
        doAnswer(invocation -> {
            Consumer<Map<String, String>> consumer = invocation.getArgument(0);
            consumer.accept(new HashMap<>(variables));
            return null;
        }).when(commonVariablesUpdateGetter).checkForUpdates(any());
    }
}
