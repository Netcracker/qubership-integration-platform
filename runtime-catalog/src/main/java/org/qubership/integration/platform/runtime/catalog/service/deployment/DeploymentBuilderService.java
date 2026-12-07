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

import lombok.extern.slf4j.Slf4j;
import org.jetbrains.annotations.NotNull;
import org.qubership.integration.platform.chain.model.Element;
import org.qubership.integration.platform.io.writers.camel.xml.BuilderConstants;
import org.qubership.integration.platform.library.components.LibraryElementsService;
import org.qubership.integration.platform.library.constants.CamelOptions;
import org.qubership.integration.platform.library.model.ElementDescriptor;
import org.qubership.integration.platform.library.model.ElementType;
import org.qubership.integration.platform.runtime.catalog.adapters.ChainElementAdapter;
import org.qubership.integration.platform.runtime.catalog.model.deployment.update.DeploymentConfiguration;
import org.qubership.integration.platform.runtime.catalog.model.deployment.update.DeploymentInfo;
import org.qubership.integration.platform.runtime.catalog.model.deployment.update.DeploymentUpdate;
import org.qubership.integration.platform.runtime.catalog.model.deployment.update.ElementProperties;
import org.qubership.integration.platform.runtime.catalog.model.system.IntegrationSystemType;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.Chain;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.Deployment;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.MaskedField;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.Snapshot;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.element.ChainElement;
import org.qubership.integration.platform.runtime.catalog.rest.v1.mapper.DeploymentRouteMapper;
import org.qubership.integration.platform.runtime.catalog.service.*;
import org.qubership.integration.platform.runtime.catalog.service.deployment.properties.ElementPropertiesBuilderFactory;
import org.qubership.integration.platform.runtime.catalog.service.helpers.ChainFinderService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.qubership.integration.platform.library.constants.CamelNames.CHECKPOINT;
import static org.qubership.integration.platform.library.constants.CamelNames.SCHEDULER;
import static org.qubership.integration.platform.library.constants.ConfigurationPropertiesConstants.*;

@Slf4j
@Component
@Transactional
public class DeploymentBuilderService {
    @Deprecated(since = "23.4")
    private static final Pattern RANDOM_ID_PLACEHOLDER_PATTERN = Pattern.compile("%%\\{random-id-placeholder}");
    private static final Pattern DEPLOYMENT_ID_PLACEHOLDER_PATTERN = Pattern.compile("%%\\{deployment-id-placeholder}");
    private static final String DOMAIN_PLACEHOLDER = "%%{domain-placeholder}";

    private final Set<String> reportedStaleDeployments = ConcurrentHashMap.newKeySet();
    private final ChainFinderService chainFinderService;
    private final SnapshotService snapshotService;
    private final ElementPropertiesBuilderFactory elementPropertiesBuilderFactory;
    private final LibraryElementsService libraryService;
    private final DeploymentRouteMapper deploymentRouteMapper;
    private final org.qubership.integration.platform.io.writers.camel.xml.CompositeTriggerHelper compositeTriggerHelper;

    @Autowired
    public DeploymentBuilderService(
            ChainFinderService chainFinderService,
            @Lazy SnapshotService snapshotService,
            ElementPropertiesBuilderFactory elementPropertiesBuilderFactory,
            LibraryElementsService libraryService,
            DeploymentRouteMapper deploymentRouteMapper,
            org.qubership.integration.platform.io.writers.camel.xml.CompositeTriggerHelper compositeTriggerHelper
    ) {
        this.chainFinderService = chainFinderService;
        this.snapshotService = snapshotService;
        this.elementPropertiesBuilderFactory = elementPropertiesBuilderFactory;
        this.libraryService = libraryService;
        this.deploymentRouteMapper = deploymentRouteMapper;
        this.compositeTriggerHelper = compositeTriggerHelper;
    }

    public List<DeploymentUpdate> buildDeploymentsUpdate(List<Deployment> deployments) {
        List<DeploymentUpdate> result = new ArrayList<>();
        for (Deployment deployment : deployments) {
            Chain chain = chainFinderService.findById(deployment.getChain().getId());
            Snapshot snapshot = snapshotService.findById(deployment.getSnapshot().getId());
            List<String> staleElements = SnapshotEnvironmentProperties.findBrokerElementsWithoutProperties(
                    snapshot.getElements());
            if (!staleElements.isEmpty()) {
                // The engine polls every 2.5 s, so report once per deployment instead of on every poll.
                if (reportedStaleDeployments.add(deployment.getId())) {
                    log.error("Skipping deployment '{}' ({}): chain '{}' ({}), snapshot '{}' ({}) has broker elements {} "
                                    + "whose environment has no properties, so its XML has no broker connection settings. "
                                    + "Create a new snapshot (CREATE_NEW) to build it from the current environment properties.",
                            deployment.getId(), deployment.getName(), chain.getName(), chain.getId(),
                            snapshot.getName(), snapshot.getId(), String.join(", ", staleElements));
                }
                continue;
            }

            DeploymentConfiguration config = createUpdateDeploymentConfiguration(deployment);

            result.add(DeploymentUpdate.builder()
                    .deploymentInfo(DeploymentInfo.builder()
                            .deploymentId(deployment.getId())
                            .chainId(chain.getId())
                            .chainName(chain.getName())
                            .snapshotName(snapshot.getName())
                            .snapshotId(snapshot.getId())
                            .createdWhen(deployment.getCreatedWhen().getTime())
                            .containsCheckpointElements(containsCheckpointsElements(config.getProperties()))
                            .containsSchedulerElements(containsSchedulerElements(config.getProperties()))
                            .build())
                    .maskedFields(chain.getMaskedFields().stream()
                                    .map(MaskedField::getName)
                                    .collect(Collectors.toSet()))
                    .configuration(config)
                    .build());
        }
        return result;
    }

    public List<DeploymentUpdate> buildDeploymentsStop(List<DeploymentInfo> deployments) {
        List<DeploymentUpdate> result = new ArrayList<>();
        for (DeploymentInfo info : deployments) {
            result.add(DeploymentUpdate.builder()
                    .deploymentInfo(info)
                    .build());
        }
        return result;
    }

    private DeploymentConfiguration createUpdateDeploymentConfiguration(Deployment deployment) {
        Snapshot snapshot = deployment.getSnapshot();

        Set<String> groupContainers = snapshot.getElements().stream()
                .filter(item -> ElementService.CONTAINER_TYPE_NAME.equals(item.getType())
                        || libraryService.lookupElementDescriptor(item.getType())
                                .map(ElementDescriptor::getType)
                                .map(ElementType.REUSE::equals)
                                .orElse(false))
                .map(ChainElement::getId)
                .collect(Collectors.toSet());

        List<Element> filteredElements = snapshot.getElements().stream()
                .filter(item -> !item.getType().equals(ElementService.CONTAINER_TYPE_NAME)
                        && libraryService.lookupElementDescriptor(item.getType())
                                .map(ElementDescriptor::getType)
                                .map(type -> ElementType.REUSE != type
                                             && ElementType.REUSE_REFERENCE != type
                                             && ElementType.SWIMLANE != type)
                                .orElse(true))
                .map(ChainElementAdapter::new)
                .collect(Collectors.toList());
        filteredElements = compositeTriggerHelper.splitCompositeTriggers(filteredElements);

        List<ElementProperties> elementProperties = new ArrayList<>();
        filteredElements.stream()
                .map(element -> {
                    Map<String, String> properties = new HashMap<>(elementPropertiesBuilderFactory
                            .getElementPropertiesBuilder(element).build(element));
                    element.getParent().ifPresent(parent -> {
                        if (!groupContainers.contains(parent.getId())) {
                            properties.put(PARENT_ELEMENT_ID, parent.getId());
                            properties.put(PARENT_ELEMENT_ORIGINAL_ID, parent.getOriginalId().orElse(""));
                            properties.put(PARENT_ELEMENT_NAME, parent.getName());
                            if (ELEMENTS_WITH_INTERMEDIATE_CHILDREN.contains(parent.getType())) {
                                properties.put(HAS_INTERMEDIATE_PARENTS, Boolean.TRUE.toString());
                            }
                        }
                        if (BuilderConstants.REUSE_ELEMENT_TYPE.equals(parent.getType())) {
                            properties.put(REUSE_ORIGINAL_ID, parent.getOriginalId().orElse(""));
                        }
                    });
                    if (SERVICE_CALL_ELEMENT.equals(element.getType())) {
                        if (IntegrationSystemType.EXTERNAL.name().equals(element.getProperties().get(CamelOptions.SYSTEM_TYPE))) {
                            element.getEnvironment().ifPresent(environment -> {
                                properties.put(EXTERNAL_SERVICE_ENV_NAME, environment.getName());
                                properties.put(EXTERNAL_SERVICE_ADDRESS, environment.getAddress());
                            });
                        }
                    }
                    return ElementProperties.builder().elementId(element.getId()).properties(properties).build();
                })
                .forEach(elementProperties::add);

        String xml = replacePlaceholders(snapshot, deployment);
        return DeploymentConfiguration.builder()
                .xml(xml)
                .properties(elementProperties)
                .routes(deploymentRouteMapper.asUpdates(deployment.getDeploymentRoutes()))
                .build();
    }

    private boolean containsCheckpointsElements(List<ElementProperties> elementProperties) {
        return elementProperties.stream().anyMatch(
                properties -> properties.getProperties() != null
                        && CHECKPOINT.equals(properties.getProperties().get(ELEMENT_TYPE)));
    }

    private boolean containsSchedulerElements(List<ElementProperties> elementProperties) {
        return elementProperties.stream().anyMatch(
                properties -> properties.getProperties() != null
                        && SCHEDULER.equals(properties.getProperties().get(ELEMENT_TYPE)));
    }

    private String replacePlaceholders(Snapshot snapshot, Deployment deployment) {
        StringBuilder result = replacePlaceholder(
                snapshot.getXmlDefinition(),
                UUID.randomUUID().toString(),
                RANDOM_ID_PLACEHOLDER_PATTERN); // TODO deprecated and must not be used!
        result = replacePlaceholder(result.toString(), deployment.getId(), DEPLOYMENT_ID_PLACEHOLDER_PATTERN);
        return result.toString().replace(DOMAIN_PLACEHOLDER, deployment.getDomain().toLowerCase());
    }

    @NotNull
    private static StringBuilder replacePlaceholder(String input, String replacement, Pattern pattern) {
        Matcher matcher = pattern.matcher(input);
        StringBuilder result = new StringBuilder();
        while (matcher.find()) {
            matcher.appendReplacement(result, replacement);
        }
        matcher.appendTail(result);
        return result;
    }
}
