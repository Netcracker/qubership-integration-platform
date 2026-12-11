package org.qubership.integration.platform.engine.camel.processors.context.propagation;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import lombok.extern.slf4j.Slf4j;
import org.apache.camel.Exchange;
import org.apache.camel.Processor;
import org.apache.camel.util.CaseInsensitiveMap;
import org.apache.hc.core5.http.HttpHeaders;
import org.qubership.integration.platform.engine.camel.context.propagation.CamelExchangeContextPropagation;
import org.qubership.integration.platform.engine.camel.context.propagation.ChannelRequestIdSendInterceptor;

import java.util.Map;

import static com.netcracker.cloud.framework.contexts.xchannelrequestid.XChannelRequestIdContextObject.X_CHANNEL_REQUEST_ID;
import static java.util.Objects.nonNull;
import static org.qubership.integration.platform.engine.model.constants.CamelConstants.Properties.OVERRIDE_CONTEXT_PARAMS;

@Slf4j
@ApplicationScoped
@Named("contextPropagationProcessor")
public class ContextPropagationProcessor implements Processor {
    private final CamelExchangeContextPropagation camelExchangeContextPropagation;

    @Inject
    public ContextPropagationProcessor(
        CamelExchangeContextPropagation camelExchangeContextPropagation
    ) {
        this.camelExchangeContextPropagation = camelExchangeContextPropagation;
    }

    @Override
    public void process(Exchange exchange) throws Exception {
        ChannelRequestIdSendInterceptor.clear(exchange);
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> overrideMap = exchange.getProperty(OVERRIDE_CONTEXT_PARAMS, Map.class); // convert JSON string to map
            if (nonNull(overrideMap)) {
                camelExchangeContextPropagation.overrideHeadersForCurrentContext(overrideMap);
            }

            Map<String, Object> exchangeHeaders = exchange.getMessage().getHeaders();
            Object authorizationHeader = exchange.getMessage().getHeader(HttpHeaders.AUTHORIZATION);
            camelExchangeContextPropagation.removeContextHeaders(exchangeHeaders);
            Map<String, Object> propagatedHeaders = new CaseInsensitiveMap();
            camelExchangeContextPropagation.propagateExchangeHeaders(propagatedHeaders);
            ChannelRequestIdSendInterceptor.prepare(exchange, propagatedHeaders.remove(X_CHANNEL_REQUEST_ID));
            exchangeHeaders.putAll(propagatedHeaders);
            if (nonNull(authorizationHeader)) {
                exchangeHeaders.put(HttpHeaders.AUTHORIZATION, authorizationHeader);
            }
        } catch (Exception e) {
            log.error("Failed to propagate context before sending message", e);
        }
    }
}
