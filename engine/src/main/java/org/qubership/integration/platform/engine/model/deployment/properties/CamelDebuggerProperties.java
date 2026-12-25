/*
 * Copyright 2024-2025 NetCracker Technology Corporation
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.qubership.integration.platform.engine.model.deployment.properties;

import lombok.*;
import org.apache.camel.Exchange;
import org.qubership.integration.platform.engine.model.constants.CamelConstants.Properties;
import org.qubership.integration.platform.engine.model.deployment.update.DeploymentInfo;
import org.qubership.integration.platform.engine.model.deployment.update.ElementProperties;
import org.qubership.integration.platform.engine.model.logging.ChainRuntimeConfiguration;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Getter
@Setter
@AllArgsConstructor
@Builder(toBuilder = true)
public class CamelDebuggerProperties {
    private DeploymentInfo deploymentInfo;
    private Map<String, Map<String, String>> elementsProperties; // <element_id, properties>

    public ChainRuntimeConfiguration getRuntimeProperties(Exchange exchange) {
        return exchange.getProperty(
            Properties.DEPLOYMENT_RUNTIME_PROPERTIES_MAP_PROP, ChainRuntimeConfiguration.class);
    }

    public void setElementsProperties(List<ElementProperties> elementsProperties) {
        this.elementsProperties = elementsProperties.stream()
            .collect(Collectors.toMap(ElementProperties::getElementId, ElementProperties::getProperties));
    }

    public Map<String, String> getElementProperty(String elementId) {
        return elementsProperties == null ? null : elementsProperties.get(elementId);
    }

    public boolean containsElementProperty(String elementId) {
        return elementsProperties != null && elementsProperties.containsKey(elementId);
    }

    public static class CamelDebuggerPropertiesBuilder {
        public CamelDebuggerPropertiesBuilder properties(List<ElementProperties> props) {
            this.elementsProperties = props.stream()
                .collect(Collectors.toMap(ElementProperties::getElementId, ElementProperties::getProperties));
            return this;
        }
    }
}
