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

package org.qubership.integration.platform.runtime.catalog.service.deployment;

import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.element.ChainElement;

import java.util.Collection;
import java.util.List;

import static org.qubership.integration.platform.library.constants.CamelNames.ASYNC_API_TRIGGER_COMPONENT;
import static org.qubership.integration.platform.library.constants.CamelNames.OPERATION_PROTOCOL_TYPE_AMQP;
import static org.qubership.integration.platform.library.constants.CamelNames.OPERATION_PROTOCOL_TYPE_KAFKA;
import static org.qubership.integration.platform.library.constants.CamelNames.OPERATION_PROTOCOL_TYPE_PROP;
import static org.qubership.integration.platform.library.constants.CamelNames.SERVICE_CALL_COMPONENT;

/**
 * Detects broker snapshot elements whose environment has no properties. A snapshot built in that
 * state stores Kafka/AMQP XML without connection settings, and the engine runs the stored XML as is.
 */
public final class SnapshotEnvironmentProperties {

    private SnapshotEnvironmentProperties() {
    }

    public static List<String> findBrokerElementsWithoutProperties(Collection<ChainElement> elements) {
        return elements.stream()
                .filter(SnapshotEnvironmentProperties::isBrokerElementWithoutProperties)
                .map(element -> String.format("'%s' (%s)", element.getName(), element.getId()))
                .toList();
    }

    private static boolean isBrokerElementWithoutProperties(ChainElement element) {
        if (element.getEnvironment() == null || element.getEnvironment().getProperties() != null) {
            return false;
        }
        String type = element.getType();
        if (!SERVICE_CALL_COMPONENT.equals(type) && !ASYNC_API_TRIGGER_COMPONENT.equals(type)) {
            return false;
        }
        Object protocol = element.getProperties().get(OPERATION_PROTOCOL_TYPE_PROP);
        return OPERATION_PROTOCOL_TYPE_KAFKA.equals(protocol) || OPERATION_PROTOCOL_TYPE_AMQP.equals(protocol);
    }
}
