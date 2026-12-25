package org.qubership.integration.platform.runtime.catalog.service.deployment.properties.builders;

import org.qubership.integration.platform.chain.model.Element;
import org.qubership.integration.platform.library.constants.CamelNames;
import org.qubership.integration.platform.library.constants.CamelOptions;
import org.qubership.integration.platform.runtime.catalog.service.deployment.properties.ElementPropertiesBuilder;
import org.qubership.integration.platform.util.ElementUtils;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Component
public class SdsTriggerPropertiesBuilder implements ElementPropertiesBuilder {

    private static final List<String> PROPERTY_NAMES = List.of(
            CamelOptions.SDS_JOB_ID,
            CamelOptions.SDS_CRON_EXPRESSION,
            CamelOptions.SDS_FEATURE_PROHIBIT_PARALLEL_RUN,
            CamelOptions.SDS_PARALLEL_RUN_TIMEOUT
    );

    @Override
    public boolean applicableTo(Element element) {
        return CamelNames.SDS_TRIGGER_COMPONENT.equals(element.getType());
    }

    @Override
    public Map<String, String> build(Element element) {
        Map<String, String> properties = new HashMap<>();
        for (String name : PROPERTY_NAMES) {
            String value = ElementUtils.getPropertyAsString(element, name);
            if (value != null) {
                properties.put(name, value);
            }
        }
        return properties;
    }
}
