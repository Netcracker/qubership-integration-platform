package org.qubership.integration.platform.engine.camel.context.propagation;

import com.netcracker.cloud.framework.contexts.xchannelrequestid.HeaderPropagationConfiguration;
import org.apache.camel.AsyncCallback;
import org.apache.camel.CamelContext;
import org.apache.camel.Exchange;
import org.apache.camel.Message;
import org.apache.camel.NamedNode;
import org.apache.camel.Processor;
import org.apache.camel.model.ToDefinition;
import org.apache.camel.model.ToDynamicDefinition;
import org.apache.camel.spi.InterceptStrategy;
import org.apache.camel.support.processor.DelegateAsyncProcessor;

import java.util.regex.Pattern;

import static com.netcracker.cloud.framework.contexts.xchannelrequestid.XChannelRequestIdContextObject.X_CHANNEL_REQUEST_ID;
import static org.qubership.integration.platform.engine.model.constants.CamelConstants.INTERNAL_PROPERTY_PREFIX;

public class ChannelRequestIdSendInterceptor implements InterceptStrategy {
    private static final String PREPARED_CHANNEL_ID = INTERNAL_PROPERTY_PREFIX + "preparedChannelRequestId";
    private static final Pattern SENDER_URI = Pattern.compile(
            "^(https?|graphql-custom|kafka(-custom)?|rabbitmq-custom|jms(-[^:]+)?|google-pubsub|grpc|smtps?):");

    public static void prepare(Exchange exchange, Object channelId) {
        if (channelId == null) {
            clear(exchange);
        } else {
            exchange.setProperty(PREPARED_CHANNEL_ID, new PreparedChannelId(channelId, null));
        }
    }

    public static void clear(Exchange exchange) {
        exchange.removeProperty(PREPARED_CHANNEL_ID);
    }

    @Override
    public Processor wrapProcessorInInterceptors(
            CamelContext context, NamedNode definition, Processor target, Processor nextTarget) {
        String uri = switch (definition) {
            case ToDefinition to -> to.getEndpointUri();
            case ToDynamicDefinition to -> to.getUri();
            default -> null;
        };
        if (uri == null || !SENDER_URI.matcher(uri).find()) {
            return target;
        }

        return new DelegateAsyncProcessor(target) {
            @Override
            public boolean process(Exchange exchange, AsyncCallback callback) {
                Message request = exchange.getMessage();
                Object channelId = request.removeHeader(X_CHANNEL_REQUEST_ID);
                Object outbound = getPreparedValue(exchange, this);
                if (outbound != null) {
                    request.setHeader(X_CHANNEL_REQUEST_ID, outbound);
                }
                if (channelId == null && outbound == null) {
                    return super.process(exchange, callback);
                }
                return super.process(exchange, doneSync -> {
                    Message response = exchange.getMessage();
                    Object responseChannelId = response.getHeader(X_CHANNEL_REQUEST_ID);
                    // Camel can copy the outbound header object into the response.
                    if (responseChannelId == null || responseChannelId == outbound) {
                        if (channelId == null) {
                            response.removeHeader(X_CHANNEL_REQUEST_ID);
                        } else {
                            response.setHeader(X_CHANNEL_REQUEST_ID, channelId);
                        }
                    }
                    callback.done(doneSync);
                });
            }
        };
    }

    private static Object getPreparedValue(Exchange exchange, Processor owner) {
        PreparedChannelId prepared = exchange.getProperty(PREPARED_CHANNEL_ID, PreparedChannelId.class);
        if (prepared == null) {
            return null;
        }
        if ((prepared.owner() != null && prepared.owner() != owner)
                || HeaderPropagationConfiguration.isRestricted(X_CHANNEL_REQUEST_ID)) {
            clear(exchange);
            return null;
        }
        if (prepared.owner() == null) {
            // Service Call prepares context once for all attempts at the same sender.
            exchange.setProperty(PREPARED_CHANNEL_ID, new PreparedChannelId(prepared.value(), owner));
        }
        return prepared.value();
    }

    private record PreparedChannelId(Object value, Processor owner) {
    }
}
