package org.qubership.integration.platform.engine.routes.fixture;

import org.apache.camel.CamelContext;
import org.apache.camel.Component;
import org.eclipse.microprofile.config.ConfigProvider;
import org.qubership.integration.platform.engine.camel.components.kafka.KafkaCustomComponent;

import java.util.List;

final class KafkaSnapshotComponentSupport {

    private KafkaSnapshotComponentSupport() {
    }

    static void configureComponent(CamelContext camelContext) {
        Component existing = camelContext.getComponent("kafka-custom", false);
        KafkaCustomComponent component;
        if (existing == null) {
            component = new KafkaCustomComponent(camelContext);
            camelContext.addComponent("kafka-custom", component);
        } else {
            component = (KafkaCustomComponent) existing;
        }
        List<String> legacyHeaderNames = ConfigProvider.getConfig()
                .getValues("cip.camel.component.kafka.legacy-header-names", String.class);
        component.getConfiguration().setLegacyHeaderNames(legacyHeaderNames);
    }
}
