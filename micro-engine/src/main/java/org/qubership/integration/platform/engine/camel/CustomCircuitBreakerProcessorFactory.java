package org.qubership.integration.platform.engine.camel;

import org.apache.camel.CamelContext;
import org.apache.camel.NamedNode;
import org.apache.camel.Processor;
import org.apache.camel.Route;
import org.apache.camel.model.CircuitBreakerDefinition;
import org.apache.camel.processor.DefaultProcessorFactory;
import org.apache.camel.spi.BootstrapCloseable;
import org.apache.camel.spi.ProcessorFactory;
import org.qubership.integration.platform.engine.camel.reifiers.CustomResilienceReifierFactory;

import java.io.IOException;

public final class CustomCircuitBreakerProcessorFactory implements ProcessorFactory, BootstrapCloseable {

    private final ProcessorFactory delegate;
    private final ProcessorFactory circuitBreakerFactory;

    public static void install(CamelContext camelContext) {
        var camelContextExtension = camelContext.getCamelContextExtension();
        ProcessorFactory currentFactory = camelContextExtension.getContextPlugin(ProcessorFactory.class);
        if (currentFactory instanceof CustomCircuitBreakerProcessorFactory) {
            return;
        }

        ProcessorFactory delegate = currentFactory == null ? new DefaultProcessorFactory() : currentFactory;
        camelContextExtension.addContextPlugin(
                ProcessorFactory.class,
                new CustomCircuitBreakerProcessorFactory(delegate, new CustomResilienceReifierFactory())
        );
    }

    CustomCircuitBreakerProcessorFactory(ProcessorFactory delegate, ProcessorFactory circuitBreakerFactory) {
        this.delegate = delegate;
        this.circuitBreakerFactory = circuitBreakerFactory;
    }

    @Override
    public Processor createChildProcessor(Route route, NamedNode definition, boolean forceNoLazy) throws Exception {
        return factoryFor(definition).createChildProcessor(route, definition, forceNoLazy);
    }

    @Override
    public Processor createProcessor(Route route, NamedNode definition) throws Exception {
        return factoryFor(definition).createProcessor(route, definition);
    }

    @Override
    public Processor createProcessor(CamelContext camelContext, String type, Object[] arguments) throws Exception {
        return delegate.createProcessor(camelContext, type, arguments);
    }

    @Override
    public void close() throws IOException {
        if (delegate instanceof BootstrapCloseable bootstrapCloseable) {
            bootstrapCloseable.close();
        }
        if (circuitBreakerFactory instanceof BootstrapCloseable bootstrapCloseable) {
            bootstrapCloseable.close();
        }
    }

    private ProcessorFactory factoryFor(NamedNode definition) {
        return definition instanceof CircuitBreakerDefinition ? circuitBreakerFactory : delegate;
    }
}
