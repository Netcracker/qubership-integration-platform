package org.qubership.integration.platform.engine.service.debugger.logging;

import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.engine.configuration.MapperConfiguration;
import org.qubership.integration.platform.engine.service.debugger.tracing.TracingService;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsonChainLoggerContextTest {

    @Test
    void createsJsonLoggerWhenFormatIsMissing() {
        try (AnnotationConfigApplicationContext context = createContext(null)) {
            assertInstanceOf(JsonChainLogger.class, context.getBean(JsonChainLogger.class));
        }
    }

    @Test
    void createsJsonLoggerWhenFormatIsJson() {
        try (AnnotationConfigApplicationContext context = createContext("json")) {
            assertInstanceOf(JsonChainLogger.class, context.getBean(JsonChainLogger.class));
        }
    }

    @Test
    void doesNotCreateJsonLoggerWhenFormatIsText() {
        try (AnnotationConfigApplicationContext context = createContext("text")) {
            assertFalse(context.containsBean("jsonChainLogger"));
            assertTrue(context.getBeansOfType(JsonChainLogger.class).isEmpty());
        }
    }

    private AnnotationConfigApplicationContext createContext(String format) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        if (format != null) {
            context.getEnvironment().getSystemProperties().put("cip.logging.format", format);
        }
        context.registerBean(TracingService.class, () -> (TracingService) java.lang.reflect.Proxy.newProxyInstance(
                TracingService.class.getClassLoader(), new Class<?>[] {TracingService.class},
                (proxy, method, args) -> null));
        context.register(MapperConfiguration.class, LogExchangeMarkers.class, JsonChainLogger.class);
        context.refresh();
        return context;
    }
}
