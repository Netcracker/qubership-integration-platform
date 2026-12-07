package org.qubership.integration.platform.engine.camel.context.propagation;

import com.netcracker.cloud.framework.contexts.xchannelrequestid.HeaderPropagationConfiguration;
import com.netcracker.cloud.framework.contexts.xchannelrequestid.XChannelRequestIdContextObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.HashMap;
import java.util.Map;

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
    void removesRestrictedChannelIdBeforeSendingHeaders() {
        Map<String, Object> headers = new HashMap<>(Map.of(
                "x-CHANNEL-request-id", "caller-channel-id",
                X_REQUEST_ID, "caller-request-id",
                "X-Custom-Header", "custom-value"));

        try (MockedStatic<HeaderPropagationConfiguration> config = mockStatic(HeaderPropagationConfiguration.class)) {
            config.when(() -> HeaderPropagationConfiguration.isRestricted(X_CHANNEL_REQUEST_ID)).thenReturn(true);
            propagation.initRequestContext(headers);
            propagation.removeContextHeaders(headers);

            assertThat(headers).containsOnlyKeys("X-Custom-Header");

            propagation.propagateExchangeHeaders(headers);

            assertThat(headers).containsEntry(X_REQUEST_ID, "caller-request-id")
                    .doesNotContainKey(X_CHANNEL_REQUEST_ID);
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
