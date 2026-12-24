package org.qubership.integration.platform.engine.camel;

import org.apache.camel.CamelContext;
import org.apache.camel.support.LifecycleStrategySupport;

public final class CustomCircuitBreakerProcessorFactoryLifecycleStrategy extends LifecycleStrategySupport {

    @Override
    public void onContextStarting(CamelContext camelContext) {
        CustomCircuitBreakerProcessorFactory.install(camelContext);
    }
}
