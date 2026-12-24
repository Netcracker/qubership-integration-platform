package org.qubership.integration.platform.engine.camel.components.rabbitmq;

import org.apache.camel.model.ProcessDefinition;
import org.apache.camel.model.RouteDefinition;
import org.apache.camel.model.StepDefinition;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RabbitMqSnapshotRetryCompatibilityTest {

    @Test
    void shouldDisableRetryOnLegacyNestedRabbitMqTriggerSnapshot() {
        RouteDefinition route = route(
            "rabbitmq-custom:orders?maximumRetryAttempts=1&autoDeclare=false",
            true
        );

        RabbitMqSnapshotRetryCompatibility.apply(List.of(route));

        assertEquals("rabbitmq-custom:orders?maximumRetryAttempts=0&autoDeclare=false", route.getInput().getUri());
    }

    @Test
    void shouldLeaveOtherRabbitMqRoutesAndCurrentRetryValuesUnchanged() {
        RouteDefinition directProcessor = route("rabbitmq-custom:orders?maximumRetryAttempts=1", false);
        RouteDefinition alreadyUpdated = route("rabbitmq-custom:orders?maximumRetryAttempts=0", true);
        RouteDefinition otherComponent = route("direct:orders?maximumRetryAttempts=1", true);

        RabbitMqSnapshotRetryCompatibility.apply(List.of(directProcessor, alreadyUpdated, otherComponent));

        assertEquals("rabbitmq-custom:orders?maximumRetryAttempts=1", directProcessor.getInput().getUri());
        assertEquals("rabbitmq-custom:orders?maximumRetryAttempts=0", alreadyUpdated.getInput().getUri());
        assertEquals("direct:orders?maximumRetryAttempts=1", otherComponent.getInput().getUri());
    }

    private RouteDefinition route(String uri, boolean nestedProcessor) {
        RouteDefinition route = new RouteDefinition();
        route.from(uri);
        ProcessDefinition processor = new ProcessDefinition();
        processor.setRef("rabbitMqTriggerProcessor");
        if (nestedProcessor) {
            StepDefinition step = new StepDefinition();
            step.getOutputs().add(processor);
            route.getOutputs().add(step);
        } else {
            route.getOutputs().add(processor);
        }
        return route;
    }
}
