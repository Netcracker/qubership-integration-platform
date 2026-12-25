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

import lombok.extern.slf4j.Slf4j;
import org.apache.camel.Exchange;
import org.qubership.integration.platform.engine.model.constants.CamelConstants.Properties;
import org.qubership.integration.platform.engine.model.deployment.properties.CamelDebuggerProperties;
import org.qubership.integration.platform.engine.model.logging.ChainRuntimeConfiguration;
import org.qubership.integration.platform.engine.service.runtimecfg.ChainRuntimeConfigurationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import static java.util.Objects.isNull;

@Slf4j
@Component
public class CamelDebuggerPropertiesService {
    // <deployment_id, debugger_props(deployment & chain)>
    private final Map<String, AtomicReference<CamelDebuggerProperties>> deployPropertiesCache =
        new ConcurrentHashMap<>();

    private final ChainRuntimeConfigurationService chainRuntimeConfigurationService;

    @Autowired
    public CamelDebuggerPropertiesService(
        ChainRuntimeConfigurationService chainRuntimeConfigurationService
    ) {
        this.chainRuntimeConfigurationService = chainRuntimeConfigurationService;
    }

    public CamelDebuggerProperties getActualProperties(String deploymentId) {
        return getOrCreateDeploymentPair(deploymentId).get();
    }

    private AtomicReference<CamelDebuggerProperties> getOrCreateDeploymentPair(String deploymentId) {
        return deployPropertiesCache
            .computeIfAbsent(deploymentId, k -> new AtomicReference<>(null));
    }

    public CamelDebuggerProperties getProperties(Exchange exchange, String deploymentId) {
        CamelDebuggerProperties deployProperties = getActualProperties(deploymentId);
        ChainRuntimeConfiguration runtimeConfiguration = exchange.getProperty(
            Properties.DEPLOYMENT_RUNTIME_PROPERTIES_MAP_PROP, ChainRuntimeConfiguration.class);
        if (isNull(runtimeConfiguration)) {
            String chainId = deployProperties.getDeploymentInfo().getChainId();
            exchange.setProperty(
                Properties.DEPLOYMENT_RUNTIME_PROPERTIES_MAP_PROP,
                chainRuntimeConfigurationService.getEffectiveRuntimeConfiguration(chainId));
        }
        return deployProperties;
    }

    public void refreshRuntimePropertiesForDeployment() {
        chainRuntimeConfigurationService.refreshForDeployment();
    }

    public void putDeployProperties(CamelDebuggerProperties deployProperties) {
        String deploymentId = deployProperties.getDeploymentInfo().getDeploymentId();
        getOrCreateDeploymentPair(deploymentId).set(deployProperties);
    }

    public void removeDeployProperties(String deploymentId) {
        deployPropertiesCache.remove(deploymentId);
    }
}
