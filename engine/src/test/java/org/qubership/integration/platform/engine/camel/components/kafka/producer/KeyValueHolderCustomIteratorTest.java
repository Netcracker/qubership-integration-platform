package org.qubership.integration.platform.engine.camel.components.kafka.producer;

import org.apache.camel.Exchange;
import org.apache.camel.component.kafka.KafkaConstants;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.support.DefaultExchange;
import org.apache.camel.util.KeyValueHolder;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.utils.Bytes;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.engine.camel.components.kafka.configuration.KafkaCustomConfiguration;

import java.nio.ByteBuffer;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class KeyValueHolderCustomIteratorTest {

    @Test
    void shouldUseLegacyKeyWhenBothKeyHeadersDiffer() {
        Exchange exchange = new DefaultExchange(new DefaultCamelContext());
        exchange.getMessage().setHeader("kafka.KEY", "legacy-key");
        exchange.getMessage().setHeader(KafkaConstants.KEY, "current-key");
        exchange.getMessage().setHeader("kafka.OVERRIDE_TIMESTAMP", 123456L);
        exchange.getMessage().setBody("payload");

        KafkaCustomConfiguration configuration = new KafkaCustomConfiguration();
        configuration.setLegacyHeaderNames(List.of("kafka.KEY", "kafka.OVERRIDE_TIMESTAMP"));
        KeyValueHolderCustomIterator iterator = new KeyValueHolderCustomIterator(
            List.<Object>of(exchange.getMessage()).iterator(), exchange, configuration, "endpoint-topic", List.of());

        KeyValueHolder<Object, ProducerRecord<Object, Object>> record = iterator.next();

        assertEquals("legacy-key", record.getValue().key());
        assertEquals(123456L, record.getValue().timestamp());
        assertNull(exchange.getMessage().getHeader("kafka.OVERRIDE_TIMESTAMP"));
        assertNull(exchange.getMessage().getHeader(KafkaConstants.OVERRIDE_TIMESTAMP));
    }

    @Test
    void shouldUseRemainingBytesForPositionedKeyAndValueWithBytesSerializer() {
        Exchange exchange = new DefaultExchange(new DefaultCamelContext());
        ByteBuffer key = ByteBuffer.wrap(new byte[] {0, 1, (byte) 0xff, 2}).position(1).limit(3);
        ByteBuffer body = ByteBuffer.wrap(new byte[] {0, 1, (byte) 0xff, 2}).position(1).limit(3);
        exchange.getMessage().setHeader(org.apache.camel.component.kafka.KafkaConstants.KEY, key);
        exchange.getMessage().setBody(body);

        KafkaCustomConfiguration configuration = new KafkaCustomConfiguration();
        configuration.setKeySerializer("org.apache.kafka.common.serialization.BytesSerializer");
        configuration.setValueSerializer("org.apache.kafka.common.serialization.BytesSerializer");
        KeyValueHolderCustomIterator iterator = new KeyValueHolderCustomIterator(
            List.<Object>of(exchange.getMessage()).iterator(), exchange, configuration, "endpoint-topic", List.of());

        ProducerRecord<Object, Object> record = iterator.next().getValue();

        assertArrayEquals(new byte[] {1, (byte) 0xff}, ((Bytes) record.key()).get());
        assertArrayEquals(new byte[] {1, (byte) 0xff}, ((Bytes) record.value()).get());
        assertEquals(1, key.position());
        assertEquals(3, key.limit());
        assertEquals(1, body.position());
        assertEquals(3, body.limit());
    }

    @Test
    void shouldUseRemainingBytesFromPositionedByteBufferWhenUsingByteArraySerializer() {
        Exchange exchange = new DefaultExchange(new DefaultCamelContext());
        ByteBuffer body = ByteBuffer.wrap(new byte[] {0, 1, (byte) 0xff}).position(1);
        exchange.getMessage().setBody(body);

        KafkaCustomConfiguration configuration = new KafkaCustomConfiguration();
        configuration.setValueSerializer("org.apache.kafka.common.serialization.ByteArraySerializer");
        KeyValueHolderCustomIterator iterator = new KeyValueHolderCustomIterator(
            List.<Object>of(exchange.getMessage()).iterator(), exchange, configuration, "endpoint-topic", List.of());

        KeyValueHolder<Object, ProducerRecord<Object, Object>> record = iterator.next();

        assertArrayEquals(new byte[] {1, (byte) 0xff}, (byte[]) record.getValue().value());
        assertEquals(1, body.position());
    }
}
