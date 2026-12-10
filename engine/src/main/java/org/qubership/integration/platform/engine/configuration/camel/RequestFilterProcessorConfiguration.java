package org.qubership.integration.platform.engine.configuration.camel;

import org.qubership.integration.platform.engine.camel.processors.RequestFilterProcessor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RequestFilterProcessorConfiguration {

    @Bean("requestFilterProcessor")
    @ConditionalOnMissingBean(name = "requestFilterProcessor")
    public RequestFilterProcessor requestFilterProcessor() {
        return new RequestFilterProcessor();
    }
}
