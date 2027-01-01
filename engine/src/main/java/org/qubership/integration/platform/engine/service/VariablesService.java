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

package org.qubership.integration.platform.engine.service;

import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.text.StringEscapeUtils;
import org.apache.commons.text.StringSubstitutor;
import org.jetbrains.annotations.NotNull;
import org.qubership.integration.platform.engine.configuration.NamespaceProvider;
import org.qubership.integration.platform.engine.errorhandling.DeploymentRetriableException;
import org.qubership.integration.platform.engine.errorhandling.KubeApiException;
import org.qubership.integration.platform.engine.events.CommonVariablesUpdatedEvent;
import org.qubership.integration.platform.engine.events.SecuredVariablesUpdatedEvent;
import org.qubership.integration.platform.engine.kubernetes.KubeOperator;
import org.qubership.integration.platform.engine.model.constants.CamelConstants;
import org.qubership.integration.platform.engine.model.deployment.update.DeploymentConfiguration;
import org.qubership.integration.platform.engine.model.deployment.update.RouteType;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static java.util.Objects.nonNull;

@Slf4j
@Component
public class VariablesService {
    private final String kubeSecretV2Name;
    private final String secretsRoleName;
    private final boolean defaultSecretEnabled;
    private static final Pattern VARIABLE_PATTERN = Pattern.compile("#\\{([a-zA-Z0-9:._-]+)\\}");
    private static final String SECRET_VARIABLE_SEPARATOR = ":";
    public static final String NAMESPACE_VARIABLE = "namespace";

    private final ApplicationEventPublisher applicationEventPublisher;
    private final KubeOperator operator;
    private final NamespaceProvider namespaceProvider;

    private volatile Map<String, String> commonVariables = Collections.emptyMap();
    private volatile Map<String, String> securedVariables = Collections.emptyMap();

    private volatile Snapshot snapshot = buildSnapshot(Collections.emptyMap());

    private boolean isInitialSecuredEvent = true;
    private boolean isInitialCommonEvent = true;

    @Autowired
    public VariablesService(ApplicationEventPublisher applicationEventPublisher,
                            KubeOperator operator,
                            NamespaceProvider namespaceProvider,
                            @Value("${kubernetes.variables-secret.name}") String kubeSecretV2Name,
                            @Value("${kubernetes.secrets-role.name}") String secretsRoleName,
                            @Value("${cip.variables.default-secret.enabled:false}") boolean defaultSecretEnabled) {
        this.applicationEventPublisher = applicationEventPublisher;
        this.operator = operator;
        this.namespaceProvider = namespaceProvider;
        this.kubeSecretV2Name = kubeSecretV2Name;
        this.secretsRoleName = secretsRoleName;
        this.defaultSecretEnabled = defaultSecretEnabled;
    }

    public String injectVariables(String text) {
        return injectVariables(text, false);
    }

    public String injectVariables(String text, boolean escapeDesignTimeVariables) {
        if (text == null) {
            return null;
        }

        Snapshot current = snapshot;

        // remove empty properties in components
        for (Map.Entry<String, String> entry : current.variables().entrySet()) {
            if (entry.getValue().trim().isEmpty()) {
                text = text
                    .replaceAll("(&amp;)?[a-zA-Z0-9_-]+=#?\\{" + entry.getKey() + "\\}", "");
            }
        }

        Matcher matcher = VARIABLE_PATTERN.matcher(text);
        while (matcher.find()) {
            String expression = matcher.group(1);
            if (!expression.contains(StringSubstitutor.DEFAULT_VAR_DEFAULT)
                    && current.variables().get(expression) == null) {
                throw new DeploymentRetriableException(
                    "Couldn't resolve variables. " + matcher.group(0) + " variable doesn't exist");
            }
        }

        // substitute variables
        // #{var}
        return escapeDesignTimeVariables
            ? current.substitutorEscaped().replace(text)
            : current.substitutor().replace(text);
    }

    public void injectVariablesToExchangeProperties(Map<String, Object> properties) {
        ((MergedVariablesMap<String, Object>) properties.computeIfAbsent(
                CamelConstants.Properties.VARIABLES_PROPERTY_MAP_NAME, k -> new MergedVariablesMap<String, Object>()))
                .putAll(snapshot.variables());
    }

    public void refreshSecuredVariables() {
        securedVariables = pollSecuredVariables();
        mergeVariables();
        applicationEventPublisher.publishEvent(new SecuredVariablesUpdatedEvent(this, isInitialSecuredEvent));
        if (isInitialSecuredEvent) {
            isInitialSecuredEvent = false;
        }
    }

    public void updateCommonVariables(@NonNull Map<String, String> variables) {
        variables = patchNamespaceValue(variables);
        this.commonVariables = variables;

        mergeVariables();
        applicationEventPublisher.publishEvent(new CommonVariablesUpdatedEvent(this, isInitialCommonEvent));
        if (isInitialCommonEvent) {
            isInitialCommonEvent = false;
        }
    }

    private Map<String, String> patchNamespaceValue(@NotNull Map<String, String> variables) {
        if (variables.isEmpty()) {
            return Map.of(NAMESPACE_VARIABLE, namespaceProvider.getNamespace());
        } else {
            variables.put(NAMESPACE_VARIABLE, namespaceProvider.getNamespace());
            return variables;
        }
    }

    private Map<String, String> pollSecuredVariables() {
        Map<String, String> securedVariables = new ConcurrentHashMap<>();
        try {
            for (Map.Entry<String, Map<String, String>> secretEntry : operator.getSecretsFromRole(
                secretsRoleName).entrySet()) {
                String secretName = secretEntry.getKey();
                if (!defaultSecretEnabled && kubeSecretV2Name.equals(secretName)) {
                    continue;
                }
                Map<String, String> variables = secretEntry.getValue();

                for (Map.Entry<String, String> variablesEntry : variables.entrySet()) {
                    String key = kubeSecretV2Name.equals(secretName) ? variablesEntry.getKey()
                        : secretName + SECRET_VARIABLE_SEPARATOR + variablesEntry.getKey();

                    // merge all variables to common map
                    securedVariables.put(key, variablesEntry.getValue());
                }
            }
        } catch (KubeApiException e) {
            if (operator.isDevMode()) {
                log.debug("Can't to get secured variables from k8s");
            } else {
                log.warn("Failed to get secured variables from k8s", e);
                throw e;
            }
        }
        return securedVariables;
    }

    private synchronized void mergeVariables() {
        Map<String, String> mergedVariables = new MergedVariablesMap<>();
        mergedVariables.putAll(commonVariables);
        mergedVariables.putAll(securedVariables);
        snapshot = buildSnapshot(mergedVariables);
    }

    private Snapshot buildSnapshot(Map<String, String> mergedVariables) {
        Map<String, String> variablesToEscape = new HashMap<>(mergedVariables);
        variablesToEscape.forEach((k, v) -> variablesToEscape.replace(k, StringEscapeUtils.escapeXml10(v)));
        return new Snapshot(
            mergedVariables,
            buildSubst(mergedVariables, "#{"),
            buildSubst(variablesToEscape, "#{"));
    }

    private StringSubstitutor buildSubst(Map<String, String> variables, String prefix) {
        StringSubstitutor substitutor = new StringSubstitutor(variables);
        substitutor.setVariablePrefix(prefix).setVariableSuffix("}")
            .setPreserveEscapes(true)
            .setEnableUndefinedVariableException(false)
            .setDisableSubstitutionInValues(true)
            .setEnableSubstitutionInVariables(false);
        return substitutor;
    }

    private record Snapshot(
        Map<String, String> variables,
        StringSubstitutor substitutor,
        StringSubstitutor substitutorEscaped) {
    }

    public boolean hasVariableReferences(String text) {
        return VARIABLE_PATTERN.matcher(text).find();
    }

    public void resolveVariablesInRoutes(DeploymentConfiguration deploymentConfiguration) {
        deploymentConfiguration.getRoutes().stream()
                .filter(route -> nonNull(route.getVariableName())
                        && (RouteType.EXTERNAL_SENDER == route.getType()
                        || RouteType.EXTERNAL_SERVICE == route.getType()))
                .filter(route -> hasVariableReferences(route.getPath()))
                .forEach(route -> route.setPath(injectVariables(route.getPath())));
    }
}
