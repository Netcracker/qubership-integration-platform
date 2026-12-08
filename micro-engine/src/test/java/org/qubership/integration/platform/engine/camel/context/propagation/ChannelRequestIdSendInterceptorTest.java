package org.qubership.integration.platform.engine.camel.context.propagation;

import com.netcracker.cloud.framework.contexts.xchannelrequestid.HeaderPropagationConfiguration;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;
import org.apache.camel.AsyncCallback;
import org.apache.camel.AsyncProcessor;
import org.apache.camel.Exchange;
import org.apache.camel.Processor;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.model.ProcessDefinition;
import org.apache.camel.model.ProcessorDefinition;
import org.apache.camel.model.ToDefinition;
import org.apache.camel.model.ToDynamicDefinition;
import org.apache.camel.support.DefaultMessage;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.MockedStatic;
import org.qubership.integration.platform.engine.testutils.DisplayNameUtils;
import org.qubership.integration.platform.engine.testutils.MockExchanges;

import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicReference;

import static com.netcracker.cloud.framework.contexts.xchannelrequestid.XChannelRequestIdContextObject.X_CHANNEL_REQUEST_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@DisplayNameGeneration(DisplayNameUtils.ReplaceCamelCase.class)
class ChannelRequestIdSendInterceptorTest {
    private static final String CHANNEL_REQUEST_ID = "channel-123";
    private final ChannelRequestIdSendInterceptor interceptor = new ChannelRequestIdSendInterceptor();

    @ParameterizedTest
    @CsvSource({
        "true, , , caller-channel-id",
        "true, , response-channel-id, caller-channel-id",
        "false, , , caller-channel-id",
        "false, sender-channel-id, , caller-channel-id",
        "false, sender-channel-id, sender-channel-id, caller-channel-id",
        "false, -, ,"
    })
    void shouldKeepChannelIdVisibleWhenSenderFiltersRequestHeaders(
            boolean restricted, String preparedId, String responseId, String incomingId) throws Exception {
        AtomicReference<Headers> sentHeaders = new AtomicReference<>();
        String expectedAfterSend = responseId == null ? incomingId : responseId;
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", request -> {
            sentHeaders.set(request.getRequestHeaders());
            if (responseId != null) {
                request.getResponseHeaders().set("x-channel-request-id", responseId);
            }
            request.sendResponseHeaders(204, -1);
            request.close();
        });
        server.start();
        try (DefaultCamelContext context = new DefaultCamelContext();
             MockedStatic<HeaderPropagationConfiguration> config = mockStatic(HeaderPropagationConfiguration.class)) {
            config.when(() -> HeaderPropagationConfiguration.isRestricted(X_CHANNEL_REQUEST_ID)).thenReturn(restricted);
            context.getCamelContextExtension().addInterceptStrategy(interceptor);
            context.addRoutes(new RouteBuilder() {
                @Override
                public void configure() {
                    from("direct:start")
                            .process(exchange -> assertEquals(incomingId, exchange.getMessage().getHeader(X_CHANNEL_REQUEST_ID)))
                            .process(exchange -> {
                                if (preparedId != null) {
                                    ChannelRequestIdSendInterceptor.prepare(exchange, preparedId);
                                }
                            })
                            .toD("http://127.0.0.1:" + server.getAddress().getPort() + "/${body}")
                            .process(exchange -> {
                                assertEquals(expectedAfterSend, exchange.getMessage().getHeader(X_CHANNEL_REQUEST_ID));
                                assertEquals(expectedAfterSend != null, exchange.getMessage().getHeaders().containsKey(X_CHANNEL_REQUEST_ID));
                            });
                }
            });
            context.start();

            try (var producer = context.createProducerTemplate()) {
                Exchange result = producer.request("direct:start", exchange -> {
                    exchange.getMessage().setBody("sender");
                    if (incomingId != null) {
                        exchange.getMessage().setHeader("x-channel-request-id", incomingId);
                    }
                });
                assertNull(result.getException());
            }
            assertEquals(preparedId, sentHeaders.get().getFirst(X_CHANNEL_REQUEST_ID));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void shouldRestoreRestrictedHeaderOnAsyncResponseMessage() {
        Exchange exchange = exchangeWithChannelId();
        AsyncCallback completion = mock(AsyncCallback.class);
        AsyncProcessor target = mock(AsyncProcessor.class);
        AtomicReference<AsyncCallback> pending = new AtomicReference<>();
        when(target.process(eq(exchange), any(AsyncCallback.class))).thenAnswer(invocation -> {
            assertNull(exchange.getMessage().getHeader(X_CHANNEL_REQUEST_ID));
            pending.set(invocation.getArgument(1));
            return false;
        });

        try (MockedStatic<HeaderPropagationConfiguration> config = mockStatic(HeaderPropagationConfiguration.class)) {
            config.when(() -> HeaderPropagationConfiguration.isRestricted(X_CHANNEL_REQUEST_ID)).thenReturn(true);
            AsyncProcessor wrapped = wrap(new ToDynamicDefinition("kafka-custom:topic"), target);
            assertFalse(wrapped.process(exchange, completion));
            verifyNoInteractions(completion);

            exchange.setMessage(new DefaultMessage(exchange.getContext()));
            pending.get().done(false);

            assertEquals(CHANNEL_REQUEST_ID, exchange.getMessage().getHeader(X_CHANNEL_REQUEST_ID));
            verify(completion).done(false);
        }
    }

    @Test
    void shouldRestoreRestrictedHeaderWhenSenderFails() {
        Exchange exchange = exchangeWithChannelId();
        AsyncCallback completion = mock(AsyncCallback.class);
        AsyncProcessor target = mock(AsyncProcessor.class);
        IllegalStateException failure = new IllegalStateException("Send failed");
        when(target.process(eq(exchange), any(AsyncCallback.class))).thenAnswer(invocation -> {
            assertNull(exchange.getMessage().getHeader(X_CHANNEL_REQUEST_ID));
            exchange.setException(failure);
            invocation.<AsyncCallback>getArgument(1).done(true);
            return true;
        });

        try (MockedStatic<HeaderPropagationConfiguration> config = mockStatic(HeaderPropagationConfiguration.class)) {
            config.when(() -> HeaderPropagationConfiguration.isRestricted(X_CHANNEL_REQUEST_ID)).thenReturn(true);
            AsyncProcessor wrapped = wrap(new ToDefinition("jms-test:queue:destination"), target);
            wrapped.process(exchange, completion);

            assertEquals(CHANNEL_REQUEST_ID, exchange.getMessage().getHeader(X_CHANNEL_REQUEST_ID));
            assertSame(failure, exchange.getException());
            verify(completion).done(true);
        }
    }

    @Test
    void shouldReusePreparedChannelIdWhenSameSenderRetries() {
        Exchange exchange = exchangeWithChannelId();
        AsyncCallback completion = mock(AsyncCallback.class);
        AsyncProcessor target = mock(AsyncProcessor.class);
        String preparedId = "serialized-channel-id";
        when(target.process(eq(exchange), any(AsyncCallback.class))).thenAnswer(invocation -> {
            assertEquals(preparedId, exchange.getMessage().removeHeader(X_CHANNEL_REQUEST_ID));
            invocation.<AsyncCallback>getArgument(1).done(true);
            return true;
        });
        AsyncProcessor otherTarget = mock(AsyncProcessor.class);
        when(otherTarget.process(eq(exchange), any(AsyncCallback.class))).thenAnswer(invocation -> {
            assertNull(exchange.getMessage().getHeader(X_CHANNEL_REQUEST_ID));
            invocation.<AsyncCallback>getArgument(1).done(true);
            return true;
        });

        try (MockedStatic<HeaderPropagationConfiguration> config = mockStatic(HeaderPropagationConfiguration.class)) {
            config.when(() -> HeaderPropagationConfiguration.isRestricted(X_CHANNEL_REQUEST_ID)).thenReturn(false);
            ChannelRequestIdSendInterceptor.prepare(exchange, preparedId);
            AsyncProcessor sender = wrap(new ToDefinition("https:sender"), target);
            sender.process(exchange, completion);
            sender.process(exchange, completion);
            wrap(new ToDefinition("https:next-sender"), otherTarget).process(exchange, completion);
        }

        assertEquals(CHANNEL_REQUEST_ID, exchange.getMessage().getHeader(X_CHANNEL_REQUEST_ID));
    }

    @Test
    void shouldKeepChainCallsUnwrapped() {
        Processor target = mock(Processor.class);

        assertSame(target, interceptor.wrapProcessorInInterceptors(null, new ToDefinition("cip-chain:target"), target, null));
    }

    @Test
    void shouldKeepInternalProcessorsUnwrapped() {
        Processor target = mock(Processor.class);

        assertSame(target, interceptor.wrapProcessorInInterceptors(null, new ProcessDefinition(), target, null));
    }

    @Test
    void shouldPassThroughWhenRestrictedHeaderIsAbsent() {
        Exchange exchange = MockExchanges.defaultExchange();
        AsyncCallback completion = mock(AsyncCallback.class);
        AsyncProcessor target = mock(AsyncProcessor.class);

        try (MockedStatic<HeaderPropagationConfiguration> config = mockStatic(HeaderPropagationConfiguration.class)) {
            config.when(() -> HeaderPropagationConfiguration.isRestricted(X_CHANNEL_REQUEST_ID)).thenReturn(true);
            wrap(new ToDefinition("http:sender"), target).process(exchange, completion);
        }

        verify(target).process(exchange, completion);
        assertNull(exchange.getMessage().getHeader(X_CHANNEL_REQUEST_ID));
    }

    private static Exchange exchangeWithChannelId() {
        Exchange exchange = MockExchanges.defaultExchange();
        exchange.getMessage().setHeader(X_CHANNEL_REQUEST_ID, CHANNEL_REQUEST_ID);
        return exchange;
    }

    private AsyncProcessor wrap(ProcessorDefinition<?> definition, Processor target) {
        return assertInstanceOf(AsyncProcessor.class, interceptor.wrapProcessorInInterceptors(null, definition, target, null));
    }
}
