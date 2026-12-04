package org.qubership.integration.platform.engine.camel.dsl;

import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.spi.CDI;
import org.apache.camel.CamelContext;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.builder.RouteBuilderLifecycleStrategy;
import org.apache.camel.dsl.xml.io.XmlRoutesBuilderLoader;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.model.ProcessDefinition;
import org.apache.camel.model.RouteDefinition;
import org.apache.camel.model.RoutesDefinition;
import org.apache.camel.model.StepDefinition;
import org.apache.camel.model.app.BeansDefinition;
import org.apache.camel.spi.Resource;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.apache.commons.lang3.reflect.FieldUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.engine.camel.dsl.errorhandling.ErrorHandler;
import org.qubership.integration.platform.engine.camel.dsl.errorhandling.ErrorHandlerFactory;
import org.qubership.integration.platform.engine.camel.dsl.notification.SourceProcessingNotifier;
import org.qubership.integration.platform.engine.camel.dsl.preprocess.ResourceContentPreprocessingService;
import org.qubership.integration.platform.engine.testutils.DisplayNameUtils;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayNameGeneration(DisplayNameUtils.ReplaceCamelCase.class)
class CustomXmlRoutesBuilderLoaderTest {

    private static final String VALID_XML_ROUTES = """
        <routes xmlns="http://camel.apache.org/schema/spring">
            <route id="test-route">
                <from uri="direct:start"/>
                <to uri="mock:result"/>
            </route>
        </routes>
        """;

    @Mock
    private ResourceContentPreprocessingService preprocessingService;

    @Mock
    private ErrorHandlerFactory errorHandlerFactory;

    @Mock
    private ErrorHandler errorHandler;

    @Mock
    private SourceProcessingNotifier sourceProcessingNotifier;

    @Mock
    private Resource resource;

    @Mock
    private RouteBuilder delegateRouteBuilder;

    @Mock
    private CamelContext camelContext;

    @Mock
    private RouteBuilderLifecycleStrategy lifecycleStrategy;

    private CustomXmlRoutesBuilderLoader loader;

    @BeforeEach
    void setUp() throws Exception {
        loader = new CustomXmlRoutesBuilderLoader();
        FieldUtils.writeField(loader, "preprocessingService", preprocessingService, true);
        FieldUtils.writeField(loader, "errorHandlerFactory", errorHandlerFactory, true);
        FieldUtils.writeField(loader, "sourceProcessingNotifier", sourceProcessingNotifier, true);
    }

    @Test
    void shouldPreprocessInputAndKeepOriginalLocation() throws Exception {
        when(resource.getInputStream()).thenReturn(new ByteArrayInputStream("original content".getBytes()));
        when(resource.getScheme()).thenReturn("classpath");
        when(resource.getLocation()).thenReturn("routes/test.xml");
        when(preprocessingService.preprocess("original content")).thenReturn("processed content");

        Resource result = preprocessInput(resource);

        assertEquals("classpath", result.getScheme());
        assertEquals("routes/test.xml", result.getLocation());
        assertEquals("processed content", new String(result.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
    }

    @Test
    void shouldPreprocessBeansUsingPreParsePipelineAndKeepOriginalLocation() throws Exception {
        when(resource.getInputStream()).thenReturn(new ByteArrayInputStream("original content".getBytes()));
        when(resource.getScheme()).thenReturn("classpath");
        when(resource.getLocation()).thenReturn("routes/test.xml");
        when(preprocessingService.preprocessForPreParse("original content")).thenReturn("beans content");

        Resource result = preprocessForBeans(resource);

        assertEquals("classpath", result.getScheme());
        assertEquals("routes/test.xml", result.getLocation());
        assertEquals("beans content", new String(result.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
        verify(preprocessingService, never()).preprocess(anyString());
    }

    @Test
    void shouldExposeCamelAppCacheFieldForEviction() throws Exception {
        Field field = XmlRoutesBuilderLoader.class.getDeclaredField("camelAppCache");

        assertNotNull(field);
    }

    @Test
    void shouldDelegateConfigureToWrappedRouteBuilder() throws Exception {
        RouteBuilder wrappedRouteBuilder = wrapRouteBuilder(delegateRouteBuilder);

        wrappedRouteBuilder.configure();

        verify(delegateRouteBuilder).configure();
    }

    @Test
    void shouldDelegateLifecycleInterceptorToWrappedRouteBuilder() throws Exception {
        RouteBuilder wrappedRouteBuilder = wrapRouteBuilder(delegateRouteBuilder);

        wrappedRouteBuilder.addLifecycleInterceptor(lifecycleStrategy);

        verify(delegateRouteBuilder).addLifecycleInterceptor(lifecycleStrategy);
    }

    @Test
    void shouldDelegateResourceToWrappedRouteBuilder() throws Exception {
        RouteBuilder wrappedRouteBuilder = wrapRouteBuilder(delegateRouteBuilder);

        wrappedRouteBuilder.setResource(resource);

        verify(delegateRouteBuilder).setResource(resource);
    }

    @Test
    void shouldAddRoutesToCamelContextAndNotifySourceLoaded() throws Exception {
        RouteBuilder wrappedRouteBuilder = wrapRouteBuilder(delegateRouteBuilder);

        wrappedRouteBuilder.addRoutesToCamelContext(camelContext);

        verify(delegateRouteBuilder).addRoutesToCamelContext(camelContext);
        verify(sourceProcessingNotifier).notifySourceLoaded(resource);
    }

    @Test
    void shouldHandleErrorWhenAddRoutesToCamelContextFails() throws Exception {
        Exception exception = new Exception("Failed to add routes");

        doThrow(exception).when(delegateRouteBuilder).addRoutesToCamelContext(camelContext);
        when(errorHandlerFactory.getErrorHandler(resource)).thenReturn(errorHandler);

        RouteBuilder wrappedRouteBuilder = wrapRouteBuilder(delegateRouteBuilder);

        wrappedRouteBuilder.addRoutesToCamelContext(camelContext);

        verify(delegateRouteBuilder).addRoutesToCamelContext(camelContext);
        verify(sourceProcessingNotifier).notifySourceLoadFailed(resource, exception);
        verify(errorHandler).handleError(camelContext, exception);
    }

    @Test
    void shouldAddTemplatedRoutesToCamelContextAndNotifySourceLoaded() throws Exception {
        RouteBuilder wrappedRouteBuilder = wrapRouteBuilder(delegateRouteBuilder);

        wrappedRouteBuilder.addTemplatedRoutesToCamelContext(camelContext);

        verify(delegateRouteBuilder).addTemplatedRoutesToCamelContext(camelContext);
        verify(sourceProcessingNotifier).notifySourceLoaded(resource);
    }

    @Test
    void shouldHandleErrorWhenAddTemplatedRoutesToCamelContextFails() throws Exception {
        Exception exception = new Exception("Failed to add templated routes");

        doThrow(exception).when(delegateRouteBuilder).addTemplatedRoutesToCamelContext(camelContext);
        when(errorHandlerFactory.getErrorHandler(resource)).thenReturn(errorHandler);

        RouteBuilder wrappedRouteBuilder = wrapRouteBuilder(delegateRouteBuilder);

        wrappedRouteBuilder.addTemplatedRoutesToCamelContext(camelContext);

        verify(delegateRouteBuilder).addTemplatedRoutesToCamelContext(camelContext);
        verify(sourceProcessingNotifier).notifySourceLoadFailed(resource, exception);
        verify(errorHandler).handleError(camelContext, exception);
    }

    @Test
    void shouldUpdateRoutesToCamelContextNotifySourceLoadedAndReturnIdentifiers() throws Exception {
        Set<String> routeIds = Set.of("first-route", "second-route");

        when(delegateRouteBuilder.updateRoutesToCamelContext(camelContext)).thenReturn(routeIds);

        RouteBuilder wrappedRouteBuilder = wrapRouteBuilder(delegateRouteBuilder);

        Set<String> result = wrappedRouteBuilder.updateRoutesToCamelContext(camelContext);

        assertEquals(routeIds, result);
        verify(delegateRouteBuilder).updateRoutesToCamelContext(camelContext);
        verify(sourceProcessingNotifier).notifySourceLoaded(resource);
    }

    @Test
    void shouldRewriteLegacyRabbitRetryBeforeUpdatingRoutes() throws Exception {
        RouteDefinition route = new RouteDefinition();
        route.routeId("rabbit-route").from("rabbitmq-custom:orders?maximumRetryAttempts=1");
        StepDefinition triggerStep = new StepDefinition();
        ProcessDefinition triggerProcessor = new ProcessDefinition();
        triggerProcessor.setRef("rabbitMqTriggerProcessor");
        triggerStep.getOutputs().add(triggerProcessor);
        route.getOutputs().add(triggerStep);
        RoutesDefinition routeCollection = new RoutesDefinition();
        routeCollection.getRoutes().add(route);

        when(delegateRouteBuilder.getRouteCollection()).thenReturn(routeCollection);
        when(delegateRouteBuilder.configureRoutes(camelContext)).thenReturn(routeCollection);
        when(delegateRouteBuilder.updateRoutesToCamelContext(camelContext)).thenAnswer(invocation -> {
            assertEquals("rabbitmq-custom:orders?maximumRetryAttempts=0", route.getInput().getUri());
            return Set.of("rabbit-route");
        });
        RouteBuilder wrappedRouteBuilder = wrapRouteBuilder(delegateRouteBuilder);

        assertEquals(Set.of("rabbit-route"), wrappedRouteBuilder.updateRoutesToCamelContext(camelContext));
    }

    @Test
    void shouldHandleErrorAndReturnEmptySetWhenUpdateRoutesToCamelContextFails() throws Exception {
        Exception exception = new Exception("Failed to update routes");

        when(delegateRouteBuilder.updateRoutesToCamelContext(camelContext)).thenThrow(exception);
        when(errorHandlerFactory.getErrorHandler(resource)).thenReturn(errorHandler);

        RouteBuilder wrappedRouteBuilder = wrapRouteBuilder(delegateRouteBuilder);

        Set<String> result = wrappedRouteBuilder.updateRoutesToCamelContext(camelContext);

        assertTrue(result.isEmpty());
        verify(delegateRouteBuilder).updateRoutesToCamelContext(camelContext);
        verify(sourceProcessingNotifier).notifySourceLoadFailed(resource, exception);
        verify(errorHandler).handleError(camelContext, exception);
    }

    @Test
    void shouldHandleErrorWhenPreParseRouteFails() throws Exception {
        RuntimeException exception = new RuntimeException("Failed to pre-parse route");

        doThrow(exception).when(sourceProcessingNotifier).notifySourceProcessingStarted(resource);
        when(errorHandlerFactory.getErrorHandler(resource)).thenReturn(errorHandler);

        loader.preParseRoute(resource);

        verify(sourceProcessingNotifier).notifySourceProcessingStarted(resource);
        verify(sourceProcessingNotifier).notifySourceLoadFailed(resource, exception);
        verify(errorHandler).handleError(isNull(), eq(exception));
    }

    @Test
    void shouldHandleErrorAndReturnNullWhenDoLoadRouteBuilderFails() throws Exception {
        Exception exception = new Exception("Failed to preprocess content");

        when(resource.getInputStream()).thenReturn(new ByteArrayInputStream("original content".getBytes()));
        when(preprocessingService.preprocess("original content")).thenThrow(exception);
        when(errorHandlerFactory.getErrorHandler(resource)).thenReturn(errorHandler);

        RouteBuilder result = loader.doLoadRouteBuilder(resource);

        assertNull(result);
        verify(sourceProcessingNotifier).notifySourceLoadFailed(resource, exception);
        verify(errorHandler).handleError(isNull(), eq(exception));
    }

    @Test
    void shouldGetPreprocessingServiceFromCdiWhenItIsNotInitialized() throws Exception {
        CustomXmlRoutesBuilderLoader loaderWithoutDependencies = new CustomXmlRoutesBuilderLoader();

        try (MockedStatic<CDI> cdiStatic = mockStatic(CDI.class)) {
            CDI<Object> cdi = mock(CDI.class);
            Instance<ResourceContentPreprocessingService> instance = mock(Instance.class);

            cdiStatic.when(CDI::current).thenReturn(cdi);
            when(cdi.select(ResourceContentPreprocessingService.class)).thenReturn(instance);
            when(instance.get()).thenReturn(preprocessingService);

            ResourceContentPreprocessingService result = getPreprocessingService(loaderWithoutDependencies);

            assertSame(preprocessingService, result);
        }
    }

    @Test
    void shouldGetErrorHandlerFactoryFromCdiWhenItIsNotInitialized() throws Exception {
        CustomXmlRoutesBuilderLoader loaderWithoutDependencies = new CustomXmlRoutesBuilderLoader();

        try (MockedStatic<CDI> cdiStatic = mockStatic(CDI.class)) {
            CDI<Object> cdi = mock(CDI.class);
            Instance<ErrorHandlerFactory> instance = mock(Instance.class);

            cdiStatic.when(CDI::current).thenReturn(cdi);
            when(cdi.select(ErrorHandlerFactory.class)).thenReturn(instance);
            when(instance.get()).thenReturn(errorHandlerFactory);

            ErrorHandlerFactory result = getErrorHandlerFactory(loaderWithoutDependencies);

            assertSame(errorHandlerFactory, result);
        }
    }

    @Test
    void shouldGetSourceProcessingNotifierFromCdiWhenItIsNotInitialized() throws Exception {
        CustomXmlRoutesBuilderLoader loaderWithoutDependencies = new CustomXmlRoutesBuilderLoader();

        try (MockedStatic<CDI> cdiStatic = mockStatic(CDI.class)) {
            CDI<Object> cdi = mock(CDI.class);
            Instance<SourceProcessingNotifier> instance = mock(Instance.class);

            cdiStatic.when(CDI::current).thenReturn(cdi);
            when(cdi.select(SourceProcessingNotifier.class)).thenReturn(instance);
            when(instance.get()).thenReturn(sourceProcessingNotifier);

            SourceProcessingNotifier result = getSourceProcessingNotifier(loaderWithoutDependencies);

            assertSame(sourceProcessingNotifier, result);
        }
    }

    @Test
    void shouldNotifySourceProcessingStartedWhenPreParseRouteSucceeds() throws Exception {
        try (DefaultCamelContext defaultCamelContext = new DefaultCamelContext()) {
            loader.setCamelContext(defaultCamelContext);
            Resource xmlResource = xmlResource();
            when(preprocessingService.preprocessForPreParse(VALID_XML_ROUTES)).thenReturn(VALID_XML_ROUTES);

            loader.preParseRoute(xmlResource);

            verify(sourceProcessingNotifier).notifySourceProcessingStarted(xmlResource);
        }
    }

    @Test
    void shouldEvictParentAppCacheForLocationWhenDoLoadRouteBuilder() throws Exception {
        try (DefaultCamelContext defaultCamelContext = new DefaultCamelContext()) {
            loader.setCamelContext(defaultCamelContext);
            Resource xmlResource = xmlResource();
            when(preprocessingService.preprocess(VALID_XML_ROUTES)).thenReturn(VALID_XML_ROUTES);

            Map<String, Object> appCache = camelAppCache(loader);
            appCache.put(xmlResource.getLocation(), new BeansDefinition());

            loader.doLoadRouteBuilder(xmlResource);

            assertFalse(appCache.containsKey(xmlResource.getLocation()));
        }
    }

    @Test
    void shouldLoadPreprocessedRouteBuilderWhenInputIsValid() throws Exception {
        try (DefaultCamelContext defaultCamelContext = new DefaultCamelContext()) {
            loader.setCamelContext(defaultCamelContext);
            Resource xmlResource = xmlResource();

            when(preprocessingService.preprocess(VALID_XML_ROUTES)).thenReturn(VALID_XML_ROUTES);

            RouteBuilder result = loader.doLoadRouteBuilder(xmlResource);

            assertNotNull(result);
        }
    }

    @Test
    void shouldLoadPreprocessedRouteBuilderAndNotifySourceLoadedWhenRoutesAreAdded() throws Exception {
        try (DefaultCamelContext defaultCamelContext = new DefaultCamelContext()) {
            loader.setCamelContext(defaultCamelContext);
            Resource xmlResource = xmlResource();

            when(preprocessingService.preprocess(VALID_XML_ROUTES)).thenReturn(VALID_XML_ROUTES);

            RouteBuilder result = loader.doLoadRouteBuilder(xmlResource);
            result.addRoutesToCamelContext(defaultCamelContext);

            assertNotNull(result);
            verify(sourceProcessingNotifier).notifySourceLoaded(xmlResource);
        }
    }

    @Test
    void shouldPreserveConfiguredFailureWhenBuilderRegistrationIsRetried() throws Exception {
        try (DefaultCamelContext context = new DefaultCamelContext()) {
            AtomicInteger attempts = new AtomicInteger();
            context.getRegistry().bind("buildAttempts", attempts);
            loader.setCamelContext(context);
            Resource input = builderResource("configured-value", Integer.MAX_VALUE);
            when(errorHandlerFactory.getErrorHandler(input)).thenReturn(errorHandler);
            doAnswer(invocation -> {
                throw invocation.getArgument(1, Exception.class);
            }).when(errorHandler).handleError(eq(context), any(Exception.class));

            loader.preParseRoute(input);
            assertEquals(1, attempts.get());
            var builder = loader.loadRoutesBuilder(input);
            Exception failure = assertThrows(Exception.class, () -> builder.addRoutesToCamelContext(context));

            Throwable cause = ExceptionUtils.getRootCause(failure);
            assertInstanceOf(IllegalArgumentException.class, cause);
            assertEquals("Rejected configured-value", cause.getMessage());
            assertEquals(2, attempts.get());
            verify(sourceProcessingNotifier).notifySourceLoadFailed(input, failure);
        }
    }

    @Test
    void shouldRegisterConfiguredBeanWhenDeferredBuilderSucceeds() throws Exception {
        try (DefaultCamelContext context = new DefaultCamelContext()) {
            AtomicInteger attempts = new AtomicInteger();
            context.getRegistry().bind("buildAttempts", attempts);
            loader.setCamelContext(context);
            Resource input = builderResource("configured-value", 1);

            loader.preParseRoute(input);
            assertEquals(1, attempts.get());
            assertNull(context.getRegistry().lookupByName("configuredBean"));
            loader.loadRoutesBuilder(input).addRoutesToCamelContext(context);

            ConfiguredBean bean = context.getRegistry().lookupByNameAndType("configuredBean", ConfiguredBean.class);
            assertNotNull(bean);
            assertEquals("configured-value", bean.value());
            assertEquals(2, attempts.get());
            verify(sourceProcessingNotifier).notifySourceLoaded(input);
        }
    }

    @Test
    void shouldBuildBeanOnceWhenInitialRegistrationSucceeds() throws Exception {
        try (DefaultCamelContext context = new DefaultCamelContext()) {
            AtomicInteger attempts = new AtomicInteger();
            context.getRegistry().bind("buildAttempts", attempts);
            loader.setCamelContext(context);
            Resource input = builderResource("configured-value", 0);

            loader.preParseRoute(input);
            ConfiguredBean initial = context.getRegistry().lookupByNameAndType("configuredBean", ConfiguredBean.class);
            loader.loadRoutesBuilder(input).addRoutesToCamelContext(context);

            assertNotNull(initial);
            assertEquals("configured-value", initial.value());
            assertSame(initial, context.getRegistry().lookupByName("configuredBean"));
            assertEquals(1, attempts.get());
        }
    }

    private Resource builderResource(String value, int failures) throws Exception {
        String xml = """
                <camel xmlns="https://camel.apache.org/schema/xml-io">
                    <bean name="configuredBean" type="%s" builderClass="%s" builderMethod="build">
                        <properties>
                            <property key="value" value="%s"/>
                            <property key="failures" value="%d"/>
                            <property key="attempts" value="#bean:buildAttempts"/>
                        </properties>
                    </bean>
                </camel>
                """.formatted(ConfiguredBean.class.getName(), ConfiguredBeanBuilder.class.getName(), value, failures);
        when(preprocessingService.preprocessForPreParse(xml)).thenReturn(xml);
        when(preprocessingService.preprocess(xml)).thenReturn(xml);
        return new SimpleResource("classpath", "routes/builder.xml", xml.getBytes(StandardCharsets.UTF_8));
    }

    public record ConfiguredBean(String value) {
    }

    public static class ConfiguredBeanBuilder {
        private String value;
        private int failures;
        private AtomicInteger attempts;

        public ConfiguredBeanBuilder value(String value) {
            this.value = value;
            return this;
        }

        public ConfiguredBeanBuilder failures(int failures) {
            this.failures = failures;
            return this;
        }

        public ConfiguredBeanBuilder attempts(AtomicInteger attempts) {
            this.attempts = attempts;
            return this;
        }

        public ConfiguredBean build() {
            if (attempts.incrementAndGet() <= failures) {
                throw new IllegalArgumentException("Rejected " + value);
            }
            return new ConfiguredBean(value);
        }
    }

    private Resource preprocessInput(Resource input) throws Exception {
        Method method = CustomXmlRoutesBuilderLoader.class.getDeclaredMethod("preprocessInput", Resource.class);
        method.setAccessible(true);
        return (Resource) method.invoke(loader, input);
    }

    private Resource preprocessForBeans(Resource input) throws Exception {
        Method method = CustomXmlRoutesBuilderLoader.class.getDeclaredMethod("preprocessForBeans", Resource.class);
        method.setAccessible(true);
        return (Resource) method.invoke(loader, input);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> camelAppCache(CustomXmlRoutesBuilderLoader loader) throws Exception {
        Field field = XmlRoutesBuilderLoader.class.getDeclaredField("camelAppCache");
        field.setAccessible(true);
        return (Map<String, Object>) field.get(loader);
    }

    private RouteBuilder wrapRouteBuilder(RouteBuilder builder) throws Exception {
        Method method = CustomXmlRoutesBuilderLoader.class.getDeclaredMethod(
            "wrapRouteBuilder",
            Resource.class,
            RouteBuilder.class
        );
        method.setAccessible(true);
        return (RouteBuilder) method.invoke(loader, resource, builder);
    }

    private static ResourceContentPreprocessingService getPreprocessingService(
        CustomXmlRoutesBuilderLoader loader
    ) throws Exception {
        Method method = CustomXmlRoutesBuilderLoader.class.getDeclaredMethod("getPreprocessingService");
        method.setAccessible(true);
        return (ResourceContentPreprocessingService) method.invoke(loader);
    }

    private static ErrorHandlerFactory getErrorHandlerFactory(CustomXmlRoutesBuilderLoader loader) throws Exception {
        Method method = CustomXmlRoutesBuilderLoader.class.getDeclaredMethod("getErrorHandlerFactory");
        method.setAccessible(true);
        return (ErrorHandlerFactory) method.invoke(loader);
    }

    private static SourceProcessingNotifier getSourceProcessingNotifier(CustomXmlRoutesBuilderLoader loader)
        throws Exception {
        Method method = CustomXmlRoutesBuilderLoader.class.getDeclaredMethod("getSourceProcessingNotifier");
        method.setAccessible(true);
        return (SourceProcessingNotifier) method.invoke(loader);
    }

    private static Resource xmlResource() {
        return new SimpleResource(
            "classpath",
            "routes/test-route.xml",
            CustomXmlRoutesBuilderLoaderTest.VALID_XML_ROUTES.getBytes(StandardCharsets.UTF_8)
        );
    }
}
