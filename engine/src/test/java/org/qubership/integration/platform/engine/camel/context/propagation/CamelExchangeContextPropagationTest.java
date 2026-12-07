package org.qubership.integration.platform.engine.camel.context.propagation;

import com.netcracker.cloud.framework.contexts.xchannelrequestid.HeaderPropagationConfiguration;
import com.netcracker.cloud.framework.contexts.xchannelrequestid.XChannelRequestIdContextObject;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.impl.DefaultCamelContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.MockedStatic;

import java.net.InetSocketAddress;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static com.netcracker.cloud.framework.contexts.xchannelrequestid.XChannelRequestIdContextObject.X_CHANNEL_REQUEST_ID;
import static com.netcracker.cloud.framework.contexts.xrequestid.XRequestIdContextObject.X_REQUEST_ID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mockStatic;

class CamelExchangeContextPropagationTest {

    private final CamelExchangeContextPropagation propagation =
            new CamelExchangeContextPropagation(new ContextPropsProvider());

    @AfterEach
    void clearRequestContext() {
        propagation.clear();
    }

    @Test
    void preservesRestrictedChannelIdWhenPreparingExchangeHeaders() {
        Map<String, Object> headers = new HashMap<>(Map.of(
                "x-CHANNEL-request-id", "caller-channel-id",
                X_REQUEST_ID, "caller-request-id",
                "X-Custom-Header", "custom-value"));

        try (MockedStatic<HeaderPropagationConfiguration> config = mockStatic(HeaderPropagationConfiguration.class)) {
            config.when(() -> HeaderPropagationConfiguration.isRestricted(X_CHANNEL_REQUEST_ID)).thenReturn(true);
            propagation.initRequestContext(headers);
            propagation.removeContextHeaders(headers);

            assertThat(headers).containsOnlyKeys("X-Custom-Header", "x-CHANNEL-request-id");

            propagation.propagateExchangeHeaders(headers);

            assertThat(headers).containsEntry(X_REQUEST_ID, "caller-request-id")
                    .containsEntry("x-CHANNEL-request-id", "caller-channel-id")
                    .doesNotContainKey(X_CHANNEL_REQUEST_ID);
        }
    }

    @ParameterizedTest
    @CsvSource({
        "false, 204, true, caller-channel-id",
        "true, 204, true, caller-channel-id",
        "false, 500, true, caller-channel-id",
        "true, 204, false, caller-channel-id",
        "false, 204, true,"
    })
    void filtersChannelIdAtHttpSend(
            boolean propagateContext, int status, boolean restricted, String incomingChannelId) throws Exception {
        AtomicReference<Headers> sentHeaders = new AtomicReference<>();
        AtomicReference<String> chainChannelId = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", request -> {
            sentHeaders.set(request.getRequestHeaders());
            request.sendResponseHeaders(status, -1);
            request.close();
        });
        server.start();

        try (DefaultCamelContext camel = new DefaultCamelContext();
             MockedStatic<HeaderPropagationConfiguration> config = mockStatic(HeaderPropagationConfiguration.class)) {
            config.when(() -> HeaderPropagationConfiguration.isRestricted(X_CHANNEL_REQUEST_ID)).thenReturn(restricted);
            camel.getCamelContextExtension().addInterceptStrategy(new ChannelRequestIdSendInterceptor());
            camel.addRoutes(new RouteBuilder() {
                @Override
                public void configure() {
                    from("direct:start")
                            .process(exchange -> {
                                Map<String, Object> headers = exchange.getMessage().getHeaders();
                                propagation.initRequestContext(headers);
                                propagation.removeContextHeaders(headers);
                            })
                            .to("direct:read-channel-id")
                            .process(exchange -> {
                                if (propagateContext) {
                                    propagation.propagateExchangeHeaders(exchange.getMessage().getHeaders());
                                }
                            })
                            .toD("http://127.0.0.1:" + server.getAddress().getPort() + "/");
                    from("direct:read-channel-id").process(exchange ->
                            chainChannelId.set(exchange.getMessage().getHeader(X_CHANNEL_REQUEST_ID, String.class)));
                }
            });
            camel.start();
            try (var producer = camel.createProducerTemplate()) {
                var result = producer.request("direct:start", exchange ->
                        exchange.getMessage().setHeader("x-CHANNEL-request-id", incomingChannelId));

                assertThat(result.isFailed()).isEqualTo(status == 500);
                assertThat(chainChannelId.get()).isEqualTo(restricted ? incomingChannelId : null);
                assertThat(sentHeaders.get().getFirst(X_CHANNEL_REQUEST_ID)).isEqualTo(restricted ? null : incomingChannelId);
                assertThat(result.getMessage().getHeader(X_CHANNEL_REQUEST_ID)).isEqualTo(incomingChannelId);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void preservesRestrictedChannelIdWhenOverridingRequestId() {
        try (MockedStatic<HeaderPropagationConfiguration> config = mockStatic(HeaderPropagationConfiguration.class)) {
            config.when(() -> HeaderPropagationConfiguration.isRestricted(X_CHANNEL_REQUEST_ID)).thenReturn(true);
            propagation.initRequestContext(Map.of(X_CHANNEL_REQUEST_ID, "caller-channel-id", X_REQUEST_ID, "caller-request-id"));

            propagation.overrideHeadersForCurrentContext(Map.of(X_REQUEST_ID, "sender-request-id"));

            assertThat(propagation.getSafeContext(X_CHANNEL_REQUEST_ID, XChannelRequestIdContextObject::getChannelRequestId))
                    .isEqualTo("caller-channel-id");
            assertThat(propagation.getHeadersForCurrentContext()).containsEntry(X_REQUEST_ID, "sender-request-id")
                    .doesNotContainKey(X_CHANNEL_REQUEST_ID);
        }
    }

    @Test
    void sendsExplicitChannelIdOverrideWhenPropagationIsEnabled() {
        try (MockedStatic<HeaderPropagationConfiguration> config = mockStatic(HeaderPropagationConfiguration.class)) {
            config.when(() -> HeaderPropagationConfiguration.isRestricted(X_CHANNEL_REQUEST_ID)).thenReturn(false);
            propagation.initRequestContext(Map.of(X_CHANNEL_REQUEST_ID, "caller-channel-id"));

            propagation.overrideHeadersForCurrentContext(Map.of("x-CHANNEL-request-id", "sender-channel-id"));
            Map<String, Object> headers = new HashMap<>();
            propagation.propagateExchangeHeaders(headers);

            assertThat(headers).containsEntry(X_CHANNEL_REQUEST_ID, "sender-channel-id");
        }
    }
}
