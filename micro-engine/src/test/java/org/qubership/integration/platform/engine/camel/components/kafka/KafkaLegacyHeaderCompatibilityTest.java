package org.qubership.integration.platform.engine.camel.components.kafka;

import org.apache.camel.Exchange;
import org.apache.camel.component.kafka.KafkaConstants;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.engine.camel.components.kafka.configuration.KafkaCustomConfiguration;
import org.qubership.integration.platform.engine.testutils.MockExchanges;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class KafkaLegacyHeaderCompatibilityTest {

    @Test
    void shouldExposeCurrentKafkaHeadersUnderConfiguredLegacyNames() {
        Exchange exchange = MockExchanges.defaultExchange();
        exchange.getMessage().setHeader(KafkaConstants.KEY, "key");
        exchange.getMessage().setHeader(KafkaConstants.TOPIC, "topic");
        exchange.getMessage().setHeader(KafkaConstants.HEADERS, "headers");
        exchange.getMessage().setHeader(KafkaConstants.PARTITION_KEY, 3);
        exchange.getMessage().setHeader(KafkaConstants.PARTITION, 4);
        exchange.getMessage().setHeader(KafkaConstants.OVERRIDE_TOPIC, "override-topic");
        exchange.getMessage().setHeader(KafkaConstants.OFFSET, 5L);
        exchange.getMessage().setHeader(KafkaConstants.TIMESTAMP, 6L);
        exchange.getMessage().setHeader(KafkaConstants.KAFKA_RECORD_META, List.of("record-metadata"));

        compatibility(
                "kafka.KEY", "kafka.TOPIC", "kafka.HEADERS", "kafka.PARTITION_KEY", "kafka.PARTITION",
                "kafka.OVERRIDE_TOPIC", "kafka.OFFSET", "kafka.TIMESTAMP", "kafka.RECORD_META")
                .apply(exchange.getMessage());

        assertEquals("key", exchange.getMessage().getHeader("kafka.KEY"));
        assertEquals("topic", exchange.getMessage().getHeader("kafka.TOPIC"));
        assertEquals("headers", exchange.getMessage().getHeader("kafka.HEADERS"));
        assertEquals(3, exchange.getMessage().getHeader("kafka.PARTITION_KEY"));
        assertEquals(4, exchange.getMessage().getHeader("kafka.PARTITION"));
        assertEquals("override-topic", exchange.getMessage().getHeader("kafka.OVERRIDE_TOPIC"));
        assertEquals(5L, exchange.getMessage().getHeader("kafka.OFFSET"));
        assertEquals(6L, exchange.getMessage().getHeader("kafka.TIMESTAMP"));
        assertEquals(List.of("record-metadata"), exchange.getMessage().getHeader("kafka.RECORD_META"));
    }

    @Test
    void shouldUseLegacyValuesWhenCurrentKafkaHeadersAreMissing() {
        Exchange exchange = MockExchanges.defaultExchange();
        exchange.getMessage().setHeader("kafka.KEY", "legacy-key");
        exchange.getMessage().setHeader("kafka.TOPIC", "legacy-topic");
        exchange.getMessage().setHeader("kafka.OVERRIDE_TIMESTAMP", 123456L);

        compatibility("kafka.KEY", "kafka.TOPIC", "kafka.OVERRIDE_TIMESTAMP").applyLegacyOverrides(exchange.getMessage());

        assertEquals("legacy-key", exchange.getMessage().getHeader(KafkaConstants.KEY));
        assertEquals("legacy-topic", exchange.getMessage().getHeader(KafkaConstants.TOPIC));
        assertEquals(123456L, exchange.getMessage().getHeader(KafkaConstants.OVERRIDE_TIMESTAMP));
    }

    @Test
    void shouldUseLegacyKafkaValuesWhenBothNamesAreSet() {
        Exchange exchange = MockExchanges.defaultExchange();
        exchange.getMessage().setHeader(KafkaConstants.KEY, "current-key");
        exchange.getMessage().setHeader("kafka.KEY", "legacy-key");

        compatibility("kafka.KEY").applyLegacyOverrides(exchange.getMessage());

        assertEquals("legacy-key", exchange.getMessage().getHeader(KafkaConstants.KEY));
    }

    @Test
    void shouldIgnoreUnconfiguredLegacyNames() {
        Exchange exchange = MockExchanges.defaultExchange();
        exchange.getMessage().setHeader(KafkaConstants.KEY, "key");

        compatibility("kafka.TOPIC").apply(exchange.getMessage());

        assertNull(exchange.getMessage().getHeader("kafka.KEY"));
    }

    @Test
    void shouldTrimConfiguredNamesAndKeepThemCaseSensitive() {
        KafkaCustomConfiguration configuration = new KafkaCustomConfiguration();
        configuration.setLegacyHeaderNames(List.of("kafka.KEY", " kafka.OVERRIDE_TOPIC ", " Kafka.PARTITION_KEY "));
        Exchange exchange = MockExchanges.defaultExchange();
        exchange.getMessage().setHeader("kafka.OVERRIDE_TOPIC", "other-topic");
        exchange.getMessage().setHeader("kafka.PARTITION_KEY", 3);

        new KafkaLegacyHeaderCompatibility(configuration.getLegacyHeaderNames()).applyLegacyOverrides(exchange.getMessage());

        assertEquals("other-topic", exchange.getMessage().getHeader(KafkaConstants.OVERRIDE_TOPIC));
        assertNull(exchange.getMessage().getHeader(KafkaConstants.PARTITION_KEY));
    }

    private static KafkaLegacyHeaderCompatibility compatibility(String... names) {
        return new KafkaLegacyHeaderCompatibility(List.of(names));
    }
}
