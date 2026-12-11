package org.qubership.integration.platform.engine.camel.components.rabbitmq;

import org.apache.camel.model.ProcessDefinition;
import org.apache.camel.model.RouteDefinition;
import org.apache.camel.model.RoutesDefinition;
import org.apache.camel.model.StepDefinition;
import org.qubership.integration.platform.engine.model.deployment.update.ElementProperties;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.qubership.integration.platform.engine.model.constants.CamelConstants.ChainProperties.ELEMENT_TYPE;

public final class RabbitMqSnapshotRetryCompatibility {
    private static final Set<String> TRIGGER_TYPES = Set.of("rabbitmq-trigger-2", "async-api-trigger");
    private static final String PARAMETER = "maximumRetryAttempts";

    private RabbitMqSnapshotRetryCompatibility() {
    }

    public static void apply(RoutesDefinition routes, List<ElementProperties> properties) {
        for (RouteDefinition route : routes.getRoutes()) {
            String uri = route.getInput().getUri();
            if (uri == null || !uri.startsWith("rabbitmq-custom:") || !matchesTrigger(route, properties)) {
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

    private static boolean matchesTrigger(RouteDefinition route, List<ElementProperties> properties) {
        return route.getOutputs().stream()
            .filter(StepDefinition.class::isInstance)
            .map(StepDefinition.class::cast)
            .filter(step -> step.getOutputs().stream().anyMatch(output ->
                output instanceof ProcessDefinition process && "rabbitMqTriggerProcessor".equals(process.getRef())))
            .anyMatch(step -> properties.stream().anyMatch(element -> step.getId().equals(element.getElementId())
                && TRIGGER_TYPES.contains(element.getProperties().get(ELEMENT_TYPE))));
    }
}
