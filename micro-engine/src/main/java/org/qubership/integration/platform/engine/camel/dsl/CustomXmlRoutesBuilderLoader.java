package org.qubership.integration.platform.engine.camel.dsl;

import jakarta.enterprise.inject.spi.CDI;
import lombok.extern.slf4j.Slf4j;
import org.apache.camel.CamelContext;
import org.apache.camel.api.management.ManagedResource;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.builder.RouteBuilderLifecycleStrategy;
import org.apache.camel.dsl.xml.io.XmlModelParser;
import org.apache.camel.dsl.xml.io.XmlRoutesBuilderLoader;
import org.apache.camel.model.BeanFactoryDefinition;
import org.apache.camel.model.app.BeansDefinition;
import org.apache.camel.spi.Resource;
import org.apache.camel.spi.annotations.RoutesLoader;
import org.apache.camel.xml.io.util.XmlStreamDetector;
import org.qubership.integration.platform.engine.camel.components.rabbitmq.RabbitMqSnapshotRetryCompatibility;
import org.qubership.integration.platform.engine.camel.dsl.errorhandling.ErrorHandler;
import org.qubership.integration.platform.engine.camel.dsl.errorhandling.ErrorHandlerFactory;
import org.qubership.integration.platform.engine.camel.dsl.notification.SourceProcessingNotifier;
import org.qubership.integration.platform.engine.camel.dsl.preprocess.ResourceContentPreprocessingService;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static java.util.Objects.isNull;

// Can't make this class an application scoped bean because
// in that case Camel will fail to inject context in it.
// So it has to be managed by Camel itself via resource
// META-INF/services/org/apache/camel/routes-loader/xml.
// The downfall is that CDI has to be used explicitly to
// inject dependencies.

@Slf4j
@ManagedResource(description = "Managed XML RoutesBuilderLoader")
@RoutesLoader(XmlRoutesBuilderLoader.EXTENSION)
public class CustomXmlRoutesBuilderLoader extends XmlRoutesBuilderLoader {

    /**
     * {@link XmlRoutesBuilderLoader} parses the whole {@code <camel>} document (beans and routes) during
     * {@link #preParseRoute} and caches it by source location in this private field; {@code doLoadRouteBuilder}
     * then reuses that cached definition to build routes. We evict the entry so routes are re-parsed from the
     * fully preprocessed resource.
     * Keep in sync with the Camel source when upgrading Camel.
     */
    static final Field CAMEL_APP_CACHE_FIELD = resolveCamelField("camelAppCache");

    // Camel consumes builder properties before build() and retains failed definitions for a later attempt.
    // Keep this private-field access in sync with Camel when upgrading it.
    private static final Field CAMEL_DELAYED_REGISTRATIONS_FIELD = resolveCamelField("delayedRegistrations");

    private ResourceContentPreprocessingService preprocessingService;
    private ErrorHandlerFactory errorHandlerFactory;
    private SourceProcessingNotifier sourceProcessingNotifier;

    @Override
    public void preParseRoute(Resource resource) throws Exception {
        try {
            getSourceProcessingNotifier().notifySourceProcessingStarted(resource);
            Resource preprocessed = preprocessForBeans(resource);
            super.preParseRoute(preprocessed);
            restoreDeferredBuilderProperties(preprocessed);
        } catch (Exception e) {
            handleError(resource, e);
        }
    }

    private void restoreDeferredBuilderProperties(Resource resource) throws Exception {
        Map<?, ?> cache = (Map<?, ?>) CAMEL_APP_CACHE_FIELD.get(this);
        BeansDefinition cached = (BeansDefinition) cache.get(resource.getLocation());
        if (cached == null) {
            return;
        }
        List<?> deferred = (List<?>) CAMEL_DELAYED_REGISTRATIONS_FIELD.get(this);
        if (cached.getBeans().stream().noneMatch(bean -> bean.getBuilderClass() != null && deferred.contains(bean))) {
            return;
        }

        String namespace;
        try (InputStream input = resource.getInputStream()) {
            namespace = new XmlStreamDetector(input).information().getRootElementNamespace();
        }
        BeansDefinition original = new XmlModelParser(resource, namespace).parseBeansDefinition().orElseThrow();
        for (int index = 0; index < cached.getBeans().size(); index++) {
            BeanFactoryDefinition<?> bean = cached.getBeans().get(index);
            if (bean.getBuilderClass() != null && deferred.contains(bean)) {
                BeanFactoryDefinition<?> source = original.getBeans().get(index);
                Map<String, Object> properties = source.getProperties();
                bean.setProperties(properties == null ? null : new LinkedHashMap<>(properties));
            }
        }
    }

    @Override
    public RouteBuilder doLoadRouteBuilder(Resource input) throws Exception {
        try {
            Resource preprocessedInput = preprocessInput(input);
            evictParentAppCache(input.getLocation());
            return wrapRouteBuilder(input, super.doLoadRouteBuilder(preprocessedInput));
        } catch (Exception e) {
            handleError(input, e);
            return null;
        }
    }

    private Resource preprocessInput(Resource input) throws Exception {
        String content = new String(input.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        content = getPreprocessingService().preprocess(content);
        return preprocessedResource(input, content);
    }

    // Resolves only registry-independent placeholders (#{...}) so beans are instantiated with resolved values.
    private Resource preprocessForBeans(Resource input) throws Exception {
        String content = new String(input.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        content = getPreprocessingService().preprocessForPreParse(content);
        return preprocessedResource(input, content);
    }

    private Resource preprocessedResource(Resource input, String content) {
        return new SimpleResource(
                input.getScheme(),
                input.getLocation(),
                content.getBytes(StandardCharsets.UTF_8)
        );
    }

    /**
     *  Drop the cached Resource entry so routes are parsed from the fully preprocessed resource rather than the bean-only preprocessed(done in preParseRoute).
     *  Keep in sync with the Camel source when upgrading Camel
     */
    private void evictParentAppCache(String location) {
        try {
            Object cache = CAMEL_APP_CACHE_FIELD.get(this);
            if (cache instanceof Map<?, ?> map) {
                map.remove(location);
            }
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Cannot access XmlRoutesBuilderLoader.camelAppCache", e);
        }
    }

    private static Field resolveCamelField(String name) {
        try {
            Field field = XmlRoutesBuilderLoader.class.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        } catch (NoSuchFieldException e) {
            throw new IllegalStateException(
                    "Field XmlRoutesBuilderLoader." + name + " not found; route preprocessing relies on it. "
                            + "Check compatibility when upgrading Camel.", e);
        }
    }

    private synchronized ResourceContentPreprocessingService getPreprocessingService() {
        if (isNull(preprocessingService)) {
            preprocessingService = CDI.current()
                    .select(ResourceContentPreprocessingService.class).get();
        }
        return preprocessingService;
    }

    private RouteBuilder wrapRouteBuilder(Resource resource, RouteBuilder builder) {
        return new RouteBuilder() {
            @Override
            public void configure() throws Exception {
                builder.configure();
            }

            @Override
            public void addRoutesToCamelContext(CamelContext context) throws Exception {
                try {
                    applyRabbitMqSnapshotRetryCompatibility(builder, context);
                    builder.addRoutesToCamelContext(context);
                    getSourceProcessingNotifier().notifySourceLoaded(resource);
                } catch (Exception e) {
                    handleError(context, resource, e);
                }
            }

            @Override
            public void addTemplatedRoutesToCamelContext(CamelContext context) throws Exception {
                try {
                    builder.addTemplatedRoutesToCamelContext(context);
                    getSourceProcessingNotifier().notifySourceLoaded(resource);
                } catch (Exception e) {
                    handleError(context, resource, e);
                }
            }

            @Override
            public Set<String> updateRoutesToCamelContext(CamelContext context) throws Exception {
                try {
                    applyRabbitMqSnapshotRetryCompatibility(builder, context);
                    Set<String> identifiers = builder.updateRoutesToCamelContext(context);
                    getSourceProcessingNotifier().notifySourceLoaded(resource);
                    return identifiers;
                } catch (Exception e) {
                    handleError(context, resource, e);
                    return Collections.emptySet();
                }
            }

            @Override
            public void addLifecycleInterceptor(RouteBuilderLifecycleStrategy interceptor) {
                builder.addLifecycleInterceptor(interceptor);
            }

            // The wrapped builder creates the route definitions, and each takes its resource from it.
            @Override
            public void setResource(Resource resource) {
                super.setResource(resource);
                builder.setResource(resource);
            }
        };
    }

    private void applyRabbitMqSnapshotRetryCompatibility(RouteBuilder builder, CamelContext context) throws Exception {
        if (builder.getRouteCollection() == null) {
            return;
        }
        RabbitMqSnapshotRetryCompatibility.apply(builder.configureRoutes(context).getRoutes());
    }

    private ErrorHandler getErrorHandler(Resource resource) {
        return getErrorHandlerFactory().getErrorHandler(resource);
    }

    private synchronized ErrorHandlerFactory getErrorHandlerFactory() {
        if (isNull(errorHandlerFactory)) {
            errorHandlerFactory = CDI.current().select(ErrorHandlerFactory.class).get();
        }
        return errorHandlerFactory;
    }

    private SourceProcessingNotifier getSourceProcessingNotifier() {
        if (isNull(sourceProcessingNotifier)) {
            sourceProcessingNotifier = CDI.current().select(SourceProcessingNotifier.class).get();
        }
        return sourceProcessingNotifier;
    }

    private void handleError(Resource resource, Exception exception) throws Exception {
        handleError(getCamelContext(), resource, exception);
    }

    private void handleError(CamelContext context, Resource resource, Exception exception) throws Exception {
        getSourceProcessingNotifier().notifySourceLoadFailed(resource, exception);
        getErrorHandler(resource).handleError(context, exception);
    }
}
