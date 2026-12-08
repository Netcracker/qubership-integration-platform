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

package org.qubership.integration.platform.engine.service.debugger;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import lombok.extern.slf4j.Slf4j;
import org.apache.camel.Exchange;
import org.qubership.integration.platform.engine.consul.ConsulConstants;
import org.qubership.integration.platform.engine.metadata.DeploymentInfo;
import org.qubership.integration.platform.engine.metadata.util.MetadataUtil;
import org.qubership.integration.platform.engine.model.constants.CamelConstants.Properties;
import org.qubership.integration.platform.engine.model.logging.*;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static java.util.Objects.isNull;

@Slf4j
@ApplicationScoped
public class ChainRuntimePropertiesService {
    private static final ChainRuntimeConfiguration DEFAULT_CHAIN_RUNTIME_CONFIGURATION =
        ChainRuntimeConfiguration.builder()
            .sessionsLoggingLevel(SessionsLoggingLevel.OFF)
            .logLoggingLevel(LogLoggingLevel.ERROR)
            .logPayload(Set.of(LogPayload.HEADERS, LogPayload.PROPERTIES))
            .dptEventsEnabled(false)
            .maskingEnabled(true)
            .sessionLogDetails(SessionLogDetails.OFF)
            .maskedFields(Collections.emptySet())
            .build();

    private final AtomicReference<Map<String, ChainRuntimeConfiguration>> propertiesMap =
        new AtomicReference<>(Collections.emptyMap());

    private final ChainRuntimeConfigurationCombiner chainRuntimeConfigurationCombiner;

    @Inject
    public ChainRuntimePropertiesService(
        ChainRuntimeConfigurationCombiner chainRuntimeConfigurationCombiner
    ) {
        this.chainRuntimeConfigurationCombiner = chainRuntimeConfigurationCombiner;
    }

    public ChainRuntimeConfiguration getRuntimeProperties(final Exchange exchange) {
        ChainRuntimeConfiguration runtimeProperties = exchange.getProperty(
                Properties.CHAIN_RUNTIME_PROPERTIES_PROP, ChainRuntimeConfiguration.class);

        if (isNull(runtimeProperties)) {
            DeploymentInfo deploymentInfo = MetadataUtil.getBean(exchange, DeploymentInfo.class);
            String chainId = deploymentInfo.getChain().getId();
            runtimeProperties = getActualProperties(chainId);
            exchange.setProperty(Properties.CHAIN_RUNTIME_PROPERTIES_PROP, runtimeProperties);
        }

        return runtimeProperties;
    }

    public ChainRuntimeConfiguration getActualProperties(final String chainId) {
        Map<String, ChainRuntimeConfiguration> propMap = propertiesMap.get();
        return chainRuntimeConfigurationCombiner.merge(
            ChainRuntimeConfiguration.builder()
                .logLoggingLevel(LogLoggingLevel.defaultLevel())
                .build(),
            DEFAULT_CHAIN_RUNTIME_CONFIGURATION,
            propMap.get(ConsulConstants.DEFAULT_CONSUL_SETTING_KEY),
            propMap.get(chainId)
        );
    }

    public void updateRuntimeProperties(Map<String, ChainRuntimeConfiguration> configurations) {
        propertiesMap.updateAndGet(previous -> {
            Map<String, ChainRuntimeConfiguration> next = new HashMap<>(configurations);
            // A null value marks a Consul entry whose configuration could not be parsed.
            next.replaceAll((chainId, configuration) -> isNull(configuration) ? previous.get(chainId) : configuration);
            next.values().removeIf(Objects::isNull);
            return next;
        });
    }
}
