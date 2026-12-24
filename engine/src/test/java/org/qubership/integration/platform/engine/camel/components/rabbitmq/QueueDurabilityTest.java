package org.qubership.integration.platform.engine.camel.components.rabbitmq;

import org.apache.camel.impl.DefaultCamelContext;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Queue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class QueueDurabilityTest {
    @Test
    void declaresNamedQueuesWithLegacyDefaultAndKeepsExplicitValue() {
        for (boolean configuredDurable : List.of(false, true)) {
            SpringRabbitMQCustomComponent component = new SpringRabbitMQCustomComponent();
            component.setCamelContext(new DefaultCamelContext());
            SpringRabbitMQCustomEndpoint endpoint = new SpringRabbitMQCustomEndpoint("rabbitmq-custom:test", component, "test");
            endpoint.setQueues("first,second");
            endpoint.setSkipDeclareExchange(true);
            endpoint.setSkipBindQueue(true);
            endpoint.setArgs(new HashMap<>(configuredDurable ? Map.of("queue.durable", true) : Map.of()));
            List<Queue> declared = new ArrayList<>();
            AmqpAdmin admin = (AmqpAdmin) Proxy.newProxyInstance(AmqpAdmin.class.getClassLoader(),
                    new Class<?>[]{AmqpAdmin.class}, (proxy, method, args) -> {
                        if ("declareQueue".equals(method.getName()) && args != null && args.length == 1) {
                            Queue queue = (Queue) args[0];
                            declared.add(queue);
                            return queue.getName();
                        }
                        return null;
                    });

            endpoint.declareElements(null, admin);

            assertEquals(List.of("first", "second"), declared.stream().map(Queue::getName).toList());
            assertEquals(List.of(configuredDurable, configuredDurable), declared.stream().map(Queue::isDurable).toList());
        }
    }
}
