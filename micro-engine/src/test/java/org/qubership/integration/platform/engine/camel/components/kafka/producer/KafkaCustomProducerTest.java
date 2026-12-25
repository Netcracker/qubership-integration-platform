package org.qubership.integration.platform.engine.camel.components.kafka.producer;

import org.apache.camel.CamelContext;
import org.apache.camel.Exchange;
import org.apache.camel.ExchangePattern;
import org.apache.camel.Message;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.support.DefaultMessage;
import org.apache.camel.support.ExchangeHelper;
import org.apache.kafka.clients.producer.Callback;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.utils.Bytes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.engine.camel.components.kafka.KafkaCustomComponent;
import org.qubership.integration.platform.engine.camel.components.kafka.KafkaCustomEndpoint;
import org.qubership.integration.platform.engine.camel.components.kafka.configuration.KafkaCustomConfiguration;
import org.qubership.integration.platform.engine.testutils.DisplayNameUtils;
import org.qubership.integration.platform.engine.testutils.MockExchanges;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;

import static org.apache.camel.component.kafka.KafkaConstants.KAFKA_RECORD_META;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayNameGeneration(DisplayNameUtils.ReplaceCamelCase.class)
class KafkaCustomProducerTest {
    private KafkaCustomProducer producer;

    @Mock
    private Producer<Object, Object> kafkaProducer;
    @Mock
    private ExecutorService workerPool;
    @Captor
    private ArgumentCaptor<Callback> callbacks;

    private DefaultCamelContext camelContext;
    private KafkaCustomConfiguration configuration;
    private KafkaCustomEndpoint endpoint;
    private CompletionState completion;

    @Test
    void shouldApplyLegacyKeyAndTopicOverridesToSingleRecord() {
        configureLegacyHeaders(List.of("kafka.KEY", "kafka.OVERRIDE_TOPIC", "kafka.OVERRIDE_TIMESTAMP"));
        Exchange exchange = exchange("body");
        exchange.getMessage().setHeader("kafka.KEY", "legacy-key");
        exchange.getMessage().setHeader("kafka.OVERRIDE_TOPIC", "legacy-topic");
        exchange.getMessage().setHeader("kafka.OVERRIDE_TIMESTAMP", 123456L);

        ProducerRecord<Object, Object> record = producer.createRecord(exchange, exchange.getMessage());

        assertEquals("legacy-topic", record.topic());
        assertEquals("legacy-key", record.key());
        assertEquals(123456L, record.timestamp());
        assertNull(exchange.getMessage().getHeader("kafka.OVERRIDE_TIMESTAMP"));
        assertNull(exchange.getMessage().getHeader(org.apache.camel.component.kafka.KafkaConstants.OVERRIDE_TIMESTAMP));
    }

    @Test
    void shouldUseLegacyKeyWhenBothKafkaHeaderNamesAreSet() {
        configureLegacyHeaders(List.of("kafka.KEY"));
        Exchange exchange = exchange("body");
        exchange.getMessage().setHeader("kafka.KEY", "legacy-key");
        exchange.getMessage().setHeader(org.apache.camel.component.kafka.KafkaConstants.KEY, "current-key");

        ProducerRecord<Object, Object> record = producer.createRecord(exchange, exchange.getMessage());

        assertEquals("legacy-key", record.key());
    }

    @Test
    void shouldApplyLegacyOverridesToBatchRecords() {
        configureLegacyHeaders(List.of("kafka.KEY", "kafka.OVERRIDE_TOPIC", "kafka.OVERRIDE_TIMESTAMP"));
        Exchange item = exchange("batch-body");
        item.getMessage().setHeader("kafka.KEY", "batch-key");
        item.getMessage().setHeader("kafka.OVERRIDE_TOPIC", "batch-topic");
        item.getMessage().setHeader("kafka.OVERRIDE_TIMESTAMP", 123456L);
        Exchange batch = exchange(List.of(item));

        Iterator<org.apache.camel.util.KeyValueHolder<Object, ProducerRecord<Object, Object>>> records =
                producer.createRecordIterable(batch, batch.getMessage());
        ProducerRecord<Object, Object> record = records.next().getValue();

        assertEquals("batch-topic", record.topic());
        assertEquals("batch-key", record.key());
        assertEquals("batch-body", record.value());
        assertEquals(123456L, record.timestamp());
        assertNull(item.getMessage().getHeader("kafka.OVERRIDE_TIMESTAMP"));
        assertNull(item.getMessage().getHeader(org.apache.camel.component.kafka.KafkaConstants.OVERRIDE_TIMESTAMP));
        assertNull(item.getMessage().getHeader("kafka.OVERRIDE_TOPIC"));
    }

    @Test
    void shouldUseRemainingBytesForPositionedKeyAndValueWithBytesSerializer() {
        configuration.setKeySerializer("org.apache.kafka.common.serialization.BytesSerializer");
        configuration.setValueSerializer("org.apache.kafka.common.serialization.BytesSerializer");
        ByteBuffer key = ByteBuffer.wrap(new byte[] {0, 1, (byte) 0xff, 2}).position(1).limit(3);
        ByteBuffer body = ByteBuffer.wrap(new byte[] {0, 1, (byte) 0xff, 2}).position(1).limit(3);
        Exchange exchange = exchange(body);
        exchange.getMessage().setHeader(org.apache.camel.component.kafka.KafkaConstants.KEY, key);

        ProducerRecord<Object, Object> record = producer.createRecord(exchange, exchange.getMessage());

        assertArrayEquals(new byte[] {1, (byte) 0xff}, ((Bytes) record.key()).get());
        assertArrayEquals(new byte[] {1, (byte) 0xff}, ((Bytes) record.value()).get());
        assertEquals(1, key.position());
        assertEquals(3, key.limit());
        assertEquals(1, body.position());
        assertEquals(3, body.limit());
    }

    @Test
    void shouldUseRemainingBytesFromPositionedByteBufferWhenUsingByteArraySerializer() {
        configuration.setValueSerializer("org.apache.kafka.common.serialization.ByteArraySerializer");
        ByteBuffer body = ByteBuffer.wrap(new byte[] {0, 1, (byte) 0xff}).position(1);
        Exchange exchange = exchange(body);

        ProducerRecord<Object, Object> record = producer.createRecord(exchange, exchange.getMessage());

        assertArrayEquals(new byte[] {1, (byte) 0xff}, (byte[]) record.value());
        assertEquals(1, body.position());
    }

    @Test
    void shouldAcceptEmptySynchronousBatchWithoutSendingRecords() throws Exception {
        configureLegacyHeaders(List.of("kafka.KEY", "kafka.TOPIC", "kafka.HEADERS", "kafka.PARTITION_KEY",
                "kafka.PARTITION", "kafka.OVERRIDE_TOPIC", "kafka.OFFSET", "kafka.TIMESTAMP",
                "kafka.OVERRIDE_TIMESTAMP"));
        producer.setKafkaProducer(kafkaProducer);
        producer.setWorkerPool(workerPool);
        Exchange batch = exchange(List.of());
        batch.getMessage().setHeader("kafka.PARTITION_KEY", 0);

        producer.process(batch);

        verifyNoInteractions(kafkaProducer);
        assertEquals(List.of(), batch.getMessage().getHeader(KAFKA_RECORD_META));
        assertEquals(List.of(), batch.getMessage().getBody());
    }

    @Test
    void shouldUseLegacyHeaderWhenBothKafkaHeaderNamesAreSetInBatch() {
        configureLegacyHeaders(List.of("kafka.KEY"));
        Exchange item = exchange("batch-body");
        item.getMessage().setHeader("kafka.KEY", "legacy-key");
        item.getMessage().setHeader(org.apache.camel.component.kafka.KafkaConstants.KEY, "current-key");
        Exchange batch = exchange(List.of(item));

        Iterator<org.apache.camel.util.KeyValueHolder<Object, ProducerRecord<Object, Object>>> records =
                producer.createRecordIterable(batch, batch.getMessage());

        assertEquals("legacy-key", records.next().getValue().key());
    }

    @BeforeEach
    void setUp() {
        camelContext = new DefaultCamelContext();
        configuration = new KafkaCustomConfiguration();
        configuration.setTopic("test-topic");
        KafkaCustomComponent component = new KafkaCustomComponent();
        component.setCamelContext(camelContext);
        endpoint = new KafkaCustomEndpoint("kafka-custom:test-topic", component);
        endpoint.setConfiguration(configuration);
        producer = new KafkaCustomProducer(endpoint);
        producer.setKafkaProducer(kafkaProducer);
        producer.setWorkerPool(workerPool);
        completion = new CompletionState();
    }

    @AfterEach
    void tearDown() throws Exception {
        camelContext.close();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void shouldPreserveReturnedHeadersWithoutLateMetadataWritesWhenScalarSendCompletes(boolean recordMetadata) {
        stubWorkerPool();
        configuration.setRecordMetadata(recordMetadata);
        Exchange exchange = exchange("Accepted after reset");
        Exchange returned = MockExchanges.defaultExchange(camelContext, ExchangePattern.InOut);
        RecordMetadata metadata = metadata(8);
        List<Boolean> completions = new ArrayList<>();

        assertFalse(producer.process(exchange, synchronous -> {
            completion.resumed = true;
            ExchangeHelper.copyResults(exchange, exchange);
            ExchangeHelper.copyResults(returned, exchange);
            completions.add(synchronous);
        }));
        verify(kafkaProducer).send(any(), callbacks.capture());
        assertTrue(completions.isEmpty());

        callbacks.getValue().onCompletion(metadata, null);

        assertEquals(List.of(false), completions);
        assertEquals("Accepted after reset", returned.getMessage().getBody());
        assertEquals("preserved", returned.getMessage().getHeader("X-Snapshot-Header"));
        if (recordMetadata) {
            assertEquals(List.of(metadata), returned.getMessage().getHeader(KAFKA_RECORD_META));
        } else {
            assertNull(returned.getMessage().getHeader(KAFKA_RECORD_META));
        }
        assertTrue(completion.lateHeaderWrites.isEmpty(),
                "Kafka must finish metadata writes before resuming the exchange.");
    }

    @Test
    void shouldExposeLegacyMetadataAfterSynchronousScalarSend() throws Exception {
        configureLegacyHeaders(List.of("kafka.RECORD_META", "kafka.OVERRIDE_TOPIC",
                "kafka.OVERRIDE_TIMESTAMP", "kafka.KEY"));
        RecordMetadata metadata = metadata(8);
        when(kafkaProducer.send(any())).thenReturn(CompletableFuture.completedFuture(metadata));
        Exchange exchange = exchange("body");

        producer.process(exchange);

        assertEquals(List.of(metadata), exchange.getMessage().getHeader("kafka.RECORD_META"));
        assertFalse(exchange.getMessage().getHeaders().containsKey("kafka.OVERRIDE_TOPIC"));
        assertFalse(exchange.getMessage().getHeaders().containsKey("kafka.OVERRIDE_TIMESTAMP"));
        assertFalse(exchange.getMessage().getHeaders().containsKey("kafka.KEY"));
    }

    @Test
    void shouldExposeLegacyMetadataBeforeAsynchronousRouteResumes() {
        configureLegacyHeaders(List.of("kafka.RECORD_META", "kafka.OVERRIDE_TOPIC",
                "kafka.OVERRIDE_TIMESTAMP", "kafka.KEY"));
        stubWorkerPool();
        Exchange exchange = exchange("body");
        RecordMetadata metadata = metadata(8);
        List<Object> metadataAtResume = new ArrayList<>();
        List<Boolean> overrideTopicAtResume = new ArrayList<>();

        assertFalse(producer.process(exchange, synchronous -> {
            metadataAtResume.add(exchange.getMessage().getHeader("kafka.RECORD_META"));
            overrideTopicAtResume.add(exchange.getMessage().getHeaders().containsKey("kafka.OVERRIDE_TOPIC"));
            overrideTopicAtResume.add(exchange.getMessage().getHeaders().containsKey("kafka.OVERRIDE_TIMESTAMP"));
            overrideTopicAtResume.add(exchange.getMessage().getHeaders().containsKey("kafka.KEY"));
        }));
        verify(kafkaProducer).send(any(), callbacks.capture());
        callbacks.getValue().onCompletion(metadata, null);

        assertEquals(List.of(List.of(metadata)), metadataAtResume);
        assertEquals(List.of(false, false, false), overrideTopicAtResume);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void shouldCompleteBatchItemMetadataAndFailuresBeforeResumingWhenFinalAcknowledgmentArrives(boolean failure) {
        configureLegacyHeaders(List.of("kafka.RECORD_META", "kafka.OVERRIDE_TOPIC",
                "kafka.OVERRIDE_TIMESTAMP", "kafka.KEY"));
        stubWorkerPool();
        Exchange first = exchange("First item");
        Exchange second = exchange("Second item");
        Message secondMessage = second.getMessage();
        Exchange batch = exchange(List.of(first, secondMessage));
        RecordMetadata secondMetadata = metadata(9);
        RecordMetadata firstMetadata = failure ? null : metadata(8);
        TimeoutException sendFailure = failure ? new TimeoutException("Publication timed out") : null;
        List<Boolean> completions = new ArrayList<>();
        List<Object> metadataAtResume = new ArrayList<>();
        List<Object> legacyMetadataAtResume = new ArrayList<>();
        List<Boolean> routingHeadersAtResume = new ArrayList<>();
        List<Exception> failuresAtResume = new ArrayList<>();

        assertFalse(producer.process(batch, synchronous -> {
            completion.resumed = true;
            metadataAtResume.add(first.getMessage().getHeader(KAFKA_RECORD_META));
            metadataAtResume.add(secondMessage.getHeader(KAFKA_RECORD_META));
            legacyMetadataAtResume.add(first.getMessage().getHeader("kafka.RECORD_META"));
            legacyMetadataAtResume.add(secondMessage.getHeader("kafka.RECORD_META"));
            routingHeadersAtResume.add(first.getMessage().getHeaders().containsKey("kafka.OVERRIDE_TOPIC"));
            routingHeadersAtResume.add(secondMessage.getHeaders().containsKey("kafka.OVERRIDE_TOPIC"));
            failuresAtResume.add(first.getException());
            failuresAtResume.add(batch.getException());
            completions.add(synchronous);
        }));
        verify(kafkaProducer, times(2)).send(any(), callbacks.capture());

        callbacks.getAllValues().get(1).onCompletion(secondMetadata, null);
        assertTrue(completions.isEmpty());
        callbacks.getAllValues().get(0).onCompletion(firstMetadata, sendFailure);

        assertEquals(List.of(false), completions);
        assertEquals(Collections.singletonList(firstMetadata), metadataAtResume.get(0));
        assertEquals(List.of(secondMetadata), metadataAtResume.get(1));
        assertEquals(metadataAtResume, legacyMetadataAtResume);
        assertEquals(List.of(false, false), routingHeadersAtResume);
        assertSame(sendFailure, failuresAtResume.get(0));
        assertSame(sendFailure, failuresAtResume.get(1));
        assertEquals("First item", first.getMessage().getBody());
        assertEquals("Second item", secondMessage.getBody());
        assertEquals("preserved", first.getMessage().getHeader("X-Snapshot-Header"));
        assertEquals("preserved", secondMessage.getHeader("X-Snapshot-Header"));
        assertTrue(completion.lateHeaderWrites.isEmpty(),
                "Kafka must finish batch metadata writes before resuming the exchange.");
    }

    private Exchange exchange(Object body) {
        Exchange exchange = MockExchanges.defaultExchange(camelContext, ExchangePattern.InOut);
        exchange.setIn(new RecordingMessage(camelContext, completion));
        exchange.getMessage().setBody(body);
        exchange.getMessage().setHeader("X-Snapshot-Header", "preserved");
        return exchange;
    }

    private void configureLegacyHeaders(List<String> names) {
        configuration.setLegacyHeaderNames(names);
        producer = new KafkaCustomProducer(endpoint);
        producer.setKafkaProducer(kafkaProducer);
        producer.setWorkerPool(workerPool);
    }

    private void stubWorkerPool() {
        when(workerPool.submit(any(Runnable.class))).thenAnswer(invocation -> {
            invocation.<Runnable>getArgument(0).run();
            return CompletableFuture.completedFuture(null);
        });
    }

    private static RecordMetadata metadata(long offset) {
        return new RecordMetadata(new TopicPartition("test-topic", 1), offset, 0, 0, 0, 0);
    }

    private static final class CompletionState {
        private boolean resumed;
        private final List<String> lateHeaderWrites = new ArrayList<>();
    }

    private static final class RecordingMessage extends DefaultMessage {
        private final CompletionState completion;

        private RecordingMessage(CamelContext camelContext, CompletionState completion) {
            super(camelContext);
            this.completion = completion;
        }

        @Override
        public void setHeader(String name, Object value) {
            if (completion.resumed && KAFKA_RECORD_META.equals(name)) {
                completion.lateHeaderWrites.add(name);
            }
            super.setHeader(name, value);
        }

        @Override
        public DefaultMessage newInstance() {
            return new RecordingMessage(getCamelContext(), completion);
        }
    }
}
