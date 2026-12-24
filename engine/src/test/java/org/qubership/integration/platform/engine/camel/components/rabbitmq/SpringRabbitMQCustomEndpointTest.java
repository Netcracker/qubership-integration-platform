package org.qubership.integration.platform.engine.camel.components.rabbitmq;

import org.apache.camel.AsyncProcessor;
import org.apache.camel.Component;
import org.apache.camel.Exchange;
import org.apache.camel.ExchangePattern;
import org.apache.camel.Producer;
import org.apache.camel.TypeConversionException;
import org.apache.camel.component.springrabbit.DefaultMessagePropertiesConverter;
import org.apache.camel.component.springrabbit.MessagePropertiesConverter;
import org.apache.camel.component.springrabbit.SpringRabbitMQProducer;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.support.DefaultExchange;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.amqp.support.converter.SimpleMessageConverter;

import java.lang.reflect.Method;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SpringRabbitMQCustomEndpointTest {

    @Mock
    private Component component;

    @Mock
    private CachingConnectionFactory cachingConnectionFactory;

    @Mock
    private ConnectionFactory nonCachingConnectionFactory;

    @Test
    void testDoStop() throws Exception {
        SpringRabbitMQCustomEndpoint endpoint = new SpringRabbitMQCustomEndpoint("rabbitmq-custom:test", component, "test");
        endpoint.setConnectionFactory(cachingConnectionFactory);

        endpoint.doStop();

        verify(cachingConnectionFactory).destroy();
    }

    @Test
    void rejectsPositionedByteBufferBeforePublishing() throws Exception {
        SpringRabbitMQCustomEndpoint endpoint = new SpringRabbitMQCustomEndpoint(
                "rabbitmq-custom:test", component, "test");
        endpoint.setAutoDeclareProducer(false);
        endpoint.setConnectionFactory(nonCachingConnectionFactory);
        endpoint.setMessageConverter(new SimpleMessageConverter());
        endpoint.setMessagePropertiesConverter(new DefaultMessagePropertiesConverter());
        RabbitTemplate template = mock(RabbitTemplate.class);
        Producer producer = endpoint.createProducer();
        SpringRabbitMQProducer rabbitProducer = (SpringRabbitMQProducer) producer;
        rabbitProducer.setInOnlyTemplate(template);
        producer.start();

        ByteBuffer buffer = ByteBuffer.wrap(new byte[] {0, 1, 2, 3});
        buffer.position(2);
        Exchange exchange = new DefaultExchange(new DefaultCamelContext(), ExchangePattern.InOnly);
        exchange.getMessage().setBody(buffer);

        boolean completedSynchronously = ((AsyncProcessor) producer).process(exchange, ignored -> { });

        assertTrue(completedSynchronously);
        assertInstanceOf(TypeConversionException.class, exchange.getException());
        assertInstanceOf(BufferUnderflowException.class, exchange.getException().getCause());
        assertEquals("Error during type conversion from type: java.nio.HeapByteBuffer to the required type: byte[] "
                + "with value java.nio.HeapByteBuffer[pos=2 lim=4 cap=4] due to java.nio.BufferUnderflowException: null",
                exchange.getException().getMessage());
        assertEquals(2, buffer.position());
        verifyNoInteractions(template);
        producer.stop();
    }

    @Test
    void publishesUnpositionedByteBufferAndByteArray() throws Exception {
        SpringRabbitMQCustomEndpoint endpoint = new SpringRabbitMQCustomEndpoint(
                "rabbitmq-custom:test", component, "test");
        endpoint.setAutoDeclareProducer(false);
        endpoint.setConnectionFactory(nonCachingConnectionFactory);
        MessageProperties properties = new MessageProperties();
        Message amqpMessage = new Message(new byte[] {0, 1, 2, 3}, properties);
        MessagePropertiesConverter propertiesConverter = mock(MessagePropertiesConverter.class);
        MessageConverter messageConverter = mock(MessageConverter.class);
        when(propertiesConverter.toMessageProperties(any())).thenReturn(properties);
        when(messageConverter.toMessage(any(), same(properties))).thenReturn(amqpMessage);
        endpoint.setMessagePropertiesConverter(propertiesConverter);
        endpoint.setMessageConverter(messageConverter);

        RabbitTemplate template = mock(RabbitTemplate.class);
        Producer producer = endpoint.createProducer();
        SpringRabbitMQProducer rabbitProducer = (SpringRabbitMQProducer) producer;
        rabbitProducer.setInOnlyTemplate(template);
        producer.start();

        ByteBuffer buffer = ByteBuffer.wrap(new byte[] {0, 1, 2, 3});
        byte[] bytes = {0, 1, 2, 3};
        for (Object body : new Object[] {buffer, bytes}) {
            Exchange exchange = new DefaultExchange(new DefaultCamelContext(), ExchangePattern.InOnly);
            exchange.getMessage().setBody(body);
            assertTrue(((AsyncProcessor) producer).process(exchange, ignored -> { }));
            assertNull(exchange.getException());
        }

        verify(template, times(2)).send("test", "", amqpMessage);
        producer.stop();
    }

    @Test
    void testDoShutdown() throws Exception {
        SpringRabbitMQCustomEndpoint endpoint = new SpringRabbitMQCustomEndpoint("rabbitmq-custom:test", component, "test");
        endpoint.setConnectionFactory(cachingConnectionFactory);

        endpoint.doShutdown();

        verify(cachingConnectionFactory).destroy();
    }

    @Test
    void testDestroyConnectionFactoryWithCachingConnectionFactory() throws Exception {
        SpringRabbitMQCustomEndpoint endpoint = spy(new SpringRabbitMQCustomEndpoint("rabbitmq-custom:test", component, "test"));
        when(endpoint.getConnectionFactory()).thenReturn(cachingConnectionFactory);

        Method method = SpringRabbitMQCustomEndpoint.class.getDeclaredMethod("destroyConnectionFactory");
        method.setAccessible(true);

        method.invoke(endpoint);

        verify(cachingConnectionFactory).destroy();
    }

    @Test
    void testDestroyConnectionFactoryWithNonCachingConnectionFactory() throws Exception {
        SpringRabbitMQCustomEndpoint endpoint = spy(new SpringRabbitMQCustomEndpoint("rabbitmq-custom:test", component, "test"));
        when(endpoint.getConnectionFactory()).thenReturn(nonCachingConnectionFactory);

        Method method = SpringRabbitMQCustomEndpoint.class.getDeclaredMethod("destroyConnectionFactory");
        method.setAccessible(true);

        method.invoke(endpoint);

        verifyNoInteractions(nonCachingConnectionFactory);
    }

    @Test
    void testDestroyConnectionFactoryWithException() throws Exception {
        SpringRabbitMQCustomEndpoint endpoint = spy(new SpringRabbitMQCustomEndpoint("rabbitmq-custom:test", component, "test"));
        when(endpoint.getConnectionFactory()).thenReturn(cachingConnectionFactory);
        doThrow(new RuntimeException("Destroy failed")).when(cachingConnectionFactory).destroy();

        Method method = SpringRabbitMQCustomEndpoint.class.getDeclaredMethod("destroyConnectionFactory");
        method.setAccessible(true);

        method.invoke(endpoint);

        verify(cachingConnectionFactory).destroy();
    }
}
