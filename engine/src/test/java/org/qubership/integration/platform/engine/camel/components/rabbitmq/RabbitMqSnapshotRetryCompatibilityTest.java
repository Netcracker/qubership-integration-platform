package org.qubership.integration.platform.engine.camel.components.rabbitmq;

import org.apache.camel.model.ProcessDefinition;
import org.apache.camel.model.RouteDefinition;
import org.apache.camel.model.RoutesDefinition;
import org.apache.camel.model.StepDefinition;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.engine.model.deployment.update.ElementProperties;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RabbitMqSnapshotRetryCompatibilityTest {
    private static final String OLD = "rabbitmq-custom:orders?queues=q%26x&maximumRetryAttempts=1&autoDeclare=false";
    private static final String UPDATED = "rabbitmq-custom:orders?queues=q%26x&maximumRetryAttempts=0&autoDeclare=false";

    @Test
    void convertsOldTriggerRoutes() {
        for (String type : List.of("rabbitmq-trigger-2", "async-api-trigger")) {
            assertEquals(UPDATED, apply(OLD, type, "trigger", "rabbitMqTriggerProcessor"));
            assertEquals("rabbitmq-custom:orders?maximumRetryAttempts=0", apply(
                "rabbitmq-custom:orders?maximumRetryAttempts=1", type, "trigger", "rabbitMqTriggerProcessor"));
        }
    }

    @Test
    void leavesOtherRoutesAndParametersAlone() {
        for (String uri : List.of("rabbitmq-custom:orders?maximumRetryAttempts=0",
                "rabbitmq-custom:orders?maximumRetryAttempts=2", "rabbitmq-custom:orders?queues=q",
                "rabbitmq-custom:orders?maximumRetryAttempts=1&maximumRetryAttempts=1",
                "rabbitmq-custom:orders?maximumRetryAttempts=1&maximumRetryAttempts=2",
                "kafka-custom:orders?maximumRetryAttempts=1")) {
            assertEquals(uri, apply(uri, "rabbitmq-trigger-2", "trigger", "rabbitMqTriggerProcessor"));
        }
        assertEquals(OLD, apply(OLD, "other", "trigger", "rabbitMqTriggerProcessor"));
        assertEquals(OLD, apply(OLD, "rabbitmq-trigger-2", "other", "rabbitMqTriggerProcessor"));
        assertEquals(OLD, apply(OLD, "rabbitmq-trigger-2", "trigger", "otherProcessor"));
    }

    private String apply(String uri, String type, String metadataId, String processor) {
        RouteDefinition route = new RouteDefinition();
        route.from(uri);
        StepDefinition step = new StepDefinition();
        step.setId("trigger");
        ProcessDefinition process = new ProcessDefinition();
        process.setRef(processor);
        step.addOutput(process);
        route.addOutput(step);
        RoutesDefinition routes = new RoutesDefinition();
        routes.setRoutes(List.of(route));
        RabbitMqSnapshotRetryCompatibility.apply(routes,
            List.of(new ElementProperties(metadataId, Map.of("elementType", type))));
        return route.getInput().getUri();
    }
}
