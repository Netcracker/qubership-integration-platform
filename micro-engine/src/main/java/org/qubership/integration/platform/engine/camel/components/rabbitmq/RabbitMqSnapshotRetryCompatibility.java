package org.qubership.integration.platform.engine.camel.components.rabbitmq;

import org.apache.camel.model.ProcessDefinition;
import org.apache.camel.model.RouteDefinition;
import org.apache.camel.model.StepDefinition;

import java.util.Arrays;
import java.util.Collection;

public final class RabbitMqSnapshotRetryCompatibility {
    private static final String PARAMETER = "maximumRetryAttempts";
    private static final String TRIGGER_PROCESSOR = "rabbitMqTriggerProcessor";

    private RabbitMqSnapshotRetryCompatibility() {
    }

    public static void apply(Collection<RouteDefinition> routes) {
        for (RouteDefinition route : routes) {
            String uri = route.getInput().getUri();
            if (uri == null || !uri.startsWith("rabbitmq-custom:") || !hasNestedRabbitMqTrigger(route)) {
                continue;
            }
            int queryStart = uri.indexOf('?');
            if (queryStart < 0) {
                continue;
            }
            String[] parameters = uri.substring(queryStart + 1).split("&", -1);
            long count = Arrays.stream(parameters)
                .filter(parameter -> parameter.equals(PARAMETER) || parameter.startsWith(PARAMETER + "="))
                .count();
            if (count == 1) {
                for (int i = 0; i < parameters.length; i++) {
                    if (parameters[i].equals(PARAMETER + "=1")) {
                        parameters[i] = PARAMETER + "=0";
                        route.getInput().setUri(uri.substring(0, queryStart + 1) + String.join("&", parameters));
                    }
                }
            }
        }
    }

    private static boolean hasNestedRabbitMqTrigger(RouteDefinition route) {
        return route.getOutputs().stream()
            .filter(StepDefinition.class::isInstance)
            .map(StepDefinition.class::cast)
            .anyMatch(step -> step.getOutputs().stream().anyMatch(output ->
                output instanceof ProcessDefinition process && TRIGGER_PROCESSOR.equals(process.getRef())));
    }
}
