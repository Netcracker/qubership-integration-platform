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

package org.qubership.integration.platform.runtime.catalog.kubernetes;

import com.coreos.monitoring.models.V1ServiceMonitor;
import com.coreos.monitoring.models.V1ServiceMonitorList;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonPrimitive;
import com.google.gson.reflect.TypeToken;
import io.kubernetes.client.common.KubernetesObject;
import io.kubernetes.client.openapi.ApiClient;
import io.kubernetes.client.openapi.ApiException;
import io.kubernetes.client.openapi.JSON;
import io.kubernetes.client.openapi.apis.AppsV1Api;
import io.kubernetes.client.openapi.apis.CoreV1Api;
import io.kubernetes.client.openapi.apis.CustomObjectsApi;
import io.kubernetes.client.openapi.models.*;
import lombok.extern.slf4j.Slf4j;
import org.qubership.integration.platform.runtime.catalog.cr.MicroDomainDeployError;
import org.qubership.integration.platform.runtime.catalog.cr.k8s.CamelKIntegration;
import org.qubership.integration.platform.runtime.catalog.cr.k8s.CamelKIntegrationList;
import org.qubership.integration.platform.runtime.catalog.cr.k8s.GenericCustomResources;
import org.qubership.integration.platform.runtime.catalog.cr.k8s.KubeCustomObject;
import org.qubership.integration.platform.runtime.catalog.cr.k8s.KubeCustomObjectList;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.kubernetes.KubeApiConflictException;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.kubernetes.KubeApiException;
import org.qubership.integration.platform.runtime.catalog.model.kubernetes.operator.KubeDeployment;
import org.qubership.integration.platform.runtime.catalog.model.kubernetes.operator.KubePod;
import org.qubership.integration.platform.runtime.catalog.model.kubernetes.operator.PodRunningStatus;
import org.springframework.http.HttpStatus;

import java.lang.reflect.Type;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static java.util.Objects.isNull;
import static org.qubership.integration.platform.runtime.catalog.kubernetes.KubeUtil.getName;

@Slf4j
public class KubeOperator {
    private static final Pattern ENCODED_BYTE = Pattern.compile("%([0-9a-fA-F]{2})");
    private static final Pattern REDACTED_SELECTOR = Pattern.compile("\\[redacted](?:\\s*[,=]\\s*\\[redacted])+");
    private static final String BUILD_VERSION_LABEL = "app.kubernetes.io/version";
    private static final String REGEX_FOR_SEARCH_BLUEGREEN_SERVICE_NAME = ".*-v\\d+$";
    private static final String HTTP_ROUTE_KIND = "HTTPRoute";
    private static final String GATEWAY_API_GROUP = "gateway.networking.k8s.io";
    private static final String GATEWAY_API_VERSION = "v1";
    private static final String HTTP_ROUTES_PLURAL = "httproutes";
    private static final String SERVICE_ENTRY_KIND = "ServiceEntry";
    private static final String DESTINATION_RULE_KIND = "DestinationRule";
    private static final String ISTIO_NETWORKING_API_GROUP = "networking.istio.io";
    private static final String ISTIO_NETWORKING_API_VERSION = "v1";
    private static final String SERVICE_ENTRIES_PLURAL = "serviceentries";
    private static final String DESTINATION_RULES_PLURAL = "destinationrules";
    private static final String CAMEL_API_GROUP = "camel.apache.org";
    private static final String INTEGRATIONS_PLURAL = "integrations";
    private static final String MONITORING_API_GROUP = "monitoring.coreos.com";
    private static final String SERVICE_MONITORS_PLURAL = "servicemonitors";
    private static final String APPLY_RESOURCE_LOG_FORMAT = "Applying {} name={}";
    private final CoreV1Api coreApi;
    private final AppsV1Api appsApi;
    private final CustomObjectsApi customObjectsApi;
    private final GenericCustomResources genericCustomResources;

    private final String namespace;

    public KubeOperator() {
        coreApi = new CoreV1Api();
        appsApi = new AppsV1Api();
        customObjectsApi = new CustomObjectsApi();
        namespace = null;
        genericCustomResources = null;
    }

    public KubeOperator(ApiClient client, String namespace, GenericCustomResources genericCustomResources) {
        coreApi = new CoreV1Api();
        coreApi.setApiClient(client);

        appsApi = new AppsV1Api();
        appsApi.setApiClient(client);

        customObjectsApi = new CustomObjectsApi();
        customObjectsApi.setApiClient(client);

        this.namespace = namespace;

        this.genericCustomResources = genericCustomResources;
    }

    public List<KubeDeployment> getDeploymentsByLabel(String labelKey) {
        return getDeploymentsByLabel(labelKey, null);
    }

    public List<KubeDeployment> getDeploymentsByLabel(String labelKey, String labelValue) throws KubeApiException {
        String selector = toSelector(labelKey, labelValue);
        try {
            V1DeploymentList list = appsApi.listNamespacedDeployment(namespace)
                    .labelSelector(selector)
                    .execute();

            return list.getItems().stream()
                    .map(item -> KubeDeployment.builder()
                            .id(Objects.requireNonNull(item.getMetadata().getUid()))
                            .name(Objects.requireNonNull(item.getMetadata()).getName())
                            .labels(Objects.requireNonNull(item.getMetadata()).getLabels())
                            .namespace(namespace)
                            .replicas(Objects.requireNonNull(item.getSpec().getReplicas()))
                            .version(Objects.requireNonNull(item.getMetadata().getLabels()).get(BUILD_VERSION_LABEL))
                            .build())
                    .collect(Collectors.toList());

        } catch (Exception e) {
            throw listFailure("apps/v1/deployments", selector, e);
        }
    }

    public List<KubePod> getPodsByLabel(String labelKey, String labelValue) throws KubeApiException {
        String selector = toSelector(labelKey, labelValue);
        try {
            V1PodList list = coreApi.listNamespacedPod(namespace)
                    .labelSelector(selector)
                    .execute();

            return list.getItems().stream()
                    .map(item -> {
                        boolean ready = false;
                        if (item.getStatus() != null
                                && item.getStatus().getContainerStatuses() != null
                                && !item.getStatus().getContainerStatuses().isEmpty()) {
                            ready = item.getStatus().getContainerStatuses().get(0).getReady();
                        }

                        return KubePod.builder()
                                .name(Objects.requireNonNull(item.getMetadata().getName()))
                                .runningStatus(PodRunningStatus.get(Objects.requireNonNull(item.getStatus()).getPhase()))
                                .ready(ready)
                                .ip(item.getStatus().getPodIP())
                                .namespace(namespace)
                                .build();
                    })
                    .collect(Collectors.toList());

        } catch (Exception e) {
            throw listFailure("v1/pods", selector, e);
        }
    }

    public List<KubeService> getServices() {
        try {
            V1ServiceList list = coreApi.listNamespacedService(namespace).execute();

            return list.getItems().stream()
                    .filter(item -> !(Objects.requireNonNull(Objects.requireNonNull(item.getMetadata()).getName()).matches(REGEX_FOR_SEARCH_BLUEGREEN_SERVICE_NAME)))
                    .map(item -> KubeService.builder()
                            .id(Objects.requireNonNull(Objects.requireNonNull(item.getMetadata()).getUid()))
                            .name(Objects.requireNonNull(item.getMetadata().getName()))
                            .namespace(namespace)
                            .ports(
                                    Objects.requireNonNull(Objects.requireNonNull(item.getSpec()).getPorts()).stream()
                                            .map(V1ServicePort::getPort).collect(Collectors.toList()
                                            )).build())
                    .collect(Collectors.toList());
        } catch (Exception e) {
            throw listFailure("v1/services", null, e);
        }
    }

    public void createOrUpdateResource(Object resource) throws KubeApiException {
        log.debug("Processing resource of type: {}", resource.getClass().getSimpleName());
        if (resource instanceof V1ConfigMap cm) {
            createOrUpdateConfigMap(cm);
        } else if (resource instanceof V1Service service) {
            createOrUpdateService(service);
        } else if (resource instanceof CamelKIntegration integration) {
            createOrUpdateCustomResource(CAMEL_API_GROUP, "v1", INTEGRATIONS_PLURAL, integration, true);
        } else if (resource instanceof V1ServiceMonitor serviceMonitor) {
            createOrUpdateCustomResource(MONITORING_API_GROUP, "v1", SERVICE_MONITORS_PLURAL, serviceMonitor, true);
        } else if (resource instanceof KubeCustomObject customObject && HTTP_ROUTE_KIND.equals(customObject.getKind())) {
            // HTTPRoute is handled directly (not through GenericCustomResources) because that map
            // returns empty under the "localdev" profile, which would make definitionFor() throw
            // there too. It's also always safe to update in place if it already exists.
            log.debug(APPLY_RESOURCE_LOG_FORMAT, customObject.getKind(), getName(customObject).orElse(""));
            createOrUpdateCustomResource(GATEWAY_API_GROUP, GATEWAY_API_VERSION, HTTP_ROUTES_PLURAL, customObject, true);
        } else if (resource instanceof KubeCustomObject customObject && SERVICE_ENTRY_KIND.equals(customObject.getKind())) {
            // Same rationale as HTTPRoute above: handled directly, not through GenericCustomResources.
            log.debug(APPLY_RESOURCE_LOG_FORMAT, customObject.getKind(), getName(customObject).orElse(""));
            createOrUpdateCustomResource(ISTIO_NETWORKING_API_GROUP, ISTIO_NETWORKING_API_VERSION, SERVICE_ENTRIES_PLURAL,
                    customObject, true);
        } else if (resource instanceof KubeCustomObject customObject && DESTINATION_RULE_KIND.equals(customObject.getKind())) {
            // Same rationale as HTTPRoute above: handled directly, not through GenericCustomResources.
            log.debug(APPLY_RESOURCE_LOG_FORMAT, customObject.getKind(), getName(customObject).orElse(""));
            createOrUpdateCustomResource(ISTIO_NETWORKING_API_GROUP, ISTIO_NETWORKING_API_VERSION, DESTINATION_RULES_PLURAL,
                    customObject, true);
        } else if (resource instanceof KubeCustomObject customObject) {
            GenericCustomResources.CustomResourceDefinition resourceDefinition =
                Optional.ofNullable(genericCustomResources)
                    .orElseThrow(() -> new KubeApiException("No generic custom resource definition for kind: " + customObject.getKind()))
                    .definitionFor(customObject.getKind());
            boolean updateIfExists = resourceDefinition.updateIfExists();

            log.debug(APPLY_RESOURCE_LOG_FORMAT + ", updateIfExists={}",
                    customObject.getKind(), getName(customObject).orElse(""), updateIfExists);
            createOrUpdateCustomResource(resourceDefinition.group(), resourceDefinition.version(), resourceDefinition.plural(), customObject,
                    updateIfExists);
        } else if (resource instanceof V1Secret secret) {
            createSecretIfAbsent(secret);
        } else {
            log.error("Unsupported resource type: {}", resource.getClass().getName());
            throw new MicroDomainDeployError("Unsupported resource type: " + resource);
        }
    }

    private void createOrUpdateConfigMap(V1ConfigMap cm) throws KubeApiException {
        String name = getName(cm).orElseThrow(() -> new KubeApiException("Failed to get config map name"));
        String path = "v1/configmaps/" + name;
        V1ConfigMap live = readOrNull(path, () -> coreApi.readNamespacedConfigMap(name, namespace).execute());
        try {
            if (live == null) {
                clearResourceVersionForCreate(cm.getMetadata());
                coreApi.createNamespacedConfigMap(namespace, cm).execute();
            } else {
                applyPrecondition(cm.getMetadata(), live.getMetadata());
                coreApi.replaceNamespacedConfigMap(name, namespace, cm).execute();
            }
        } catch (ApiException e) {
            throw writeFailure(path, live == null, e);
        }
    }

    private void createOrUpdateService(V1Service service) throws KubeApiException {
        String name = getName(service).orElseThrow(() -> new KubeApiException("Failed to get service name"));
        String path = "v1/services/" + name;
        V1Service live = readOrNull(path, () -> coreApi.readNamespacedService(name, namespace).execute());
        try {
            if (live == null) {
                clearResourceVersionForCreate(service.getMetadata());
                coreApi.createNamespacedService(namespace, service).execute();
            } else {
                applyPrecondition(service.getMetadata(), live.getMetadata());
                coreApi.replaceNamespacedService(name, namespace, service).execute();
            }
        } catch (ApiException e) {
            throw writeFailure(path, live == null, e);
        }
    }

    private <T extends KubernetesObject> void createOrUpdateCustomResource(
            String group,
            String version,
            String plural,
            T obj,
            boolean updateIfExists
    ) throws KubeApiException {
        String name = getName(obj).orElseThrow(() -> new KubeApiException("Failed to get custom object name"));
        String path = group + "/" + version + "/" + plural + "/" + name;
        Object rawLive = readOrNull(path, () ->
                customObjectsApi.getNamespacedCustomObject(group, version, namespace, plural, name).execute());
        try {
            if (rawLive == null) {
                clearResourceVersionForCreate(obj.getMetadata());
                customObjectsApi.createNamespacedCustomObject(group, version, namespace, plural, obj).execute();
                return;
            }
            if (!updateIfExists) {
                log.info("Custom object {}/{} already exists, skipping update as not needed for this kind",
                        obj.getKind(), name);
                return;
            }
            KubeCustomObject liveCustomObject = fromRawObject(rawLive, KubeCustomObject.class);
            applyPrecondition(obj.getMetadata(), liveCustomObject.getMetadata());
            customObjectsApi.replaceNamespacedCustomObject(group, version, namespace, plural, name, obj).execute();
        } catch (ApiException e) {
            throw writeFailure(path, rawLive == null, e);
        }
    }

    /**
     * Copies {@code live}'s {@code resourceVersion} onto {@code outgoing} unless the caller already
     * set one. A caller-supplied version is a deliberate precondition taken from an earlier read;
     * overwriting it with the version we just fetched would make the check always pass and defeat
     * the point.
     *
     * <p>A caller-supplied version has two legitimate origins, and both are honored on purpose:
     * a precondition captured during an earlier read for exactly this write, and a live object a
     * read-modify-write caller is writing straight back (its own {@code resourceVersion} came from
     * the cluster, so it is just as real a precondition). Clearing it in the second case to force
     * last-write-wins would reintroduce the silent-overwrite bug this method exists to close.
     */
    private static void applyPrecondition(V1ObjectMeta outgoing, V1ObjectMeta live) {
        if (outgoing == null || live == null) {
            return;
        }
        if (outgoing.getResourceVersion() == null || outgoing.getResourceVersion().isBlank()) {
            outgoing.setResourceVersion(live.getResourceVersion());
        }
    }

    /**
     * Drops any resourceVersion the outgoing object carries, because the API server rejects a create
     * that declares one and reports the rejection outside the 409 range -- so the deploy retry never
     * fires and the deploy stays broken until it is re-issued by hand. A version reaches a create
     * whenever Phase 1 observed the object and something deleted it before the write.
     */
    private static void clearResourceVersionForCreate(V1ObjectMeta metadata) {
        if (metadata != null) {
            metadata.setResourceVersion(null);
        }
    }

    /** Runs a single-object read, returning null for 404 and propagating every other failure. */
    private <T> T readOrNull(String path, ApiReader<T> reader) throws KubeApiException {
        try {
            return reader.read();
        } catch (ApiException e) {
            if (e.getCode() == HttpStatus.NOT_FOUND.value()) {
                return null;
            }
            throw resourceFailure("read", path, e);
        }
    }

    @FunctionalInterface
    private interface ApiReader<T> {
        T read() throws ApiException;
    }

    /** Maps HTTP 409 -- a lost race on replace, or AlreadyExists on create -- onto the typed conflict. */
    private KubeApiException writeFailure(String path, boolean creating, ApiException exception) {
        String operation = creating ? "create" : "replace";
        if (exception.getCode() == HttpStatus.CONFLICT.value()) {
            log.warn("Failed to {} {}. namespace={}", operation, path, namespace, exception);
            return new KubeApiConflictException(resourceStatusMessage(operation, path, exception), exception);
        }
        return resourceFailure(operation, path, exception);
    }

    private void createSecretIfAbsent(V1Secret secret) throws KubeApiException {
        String name = getName(secret).orElseThrow(() -> new KubeApiException("Failed to get secret name"));
        String path = "v1/secrets/" + name;
        if (readOrNull(path, () -> coreApi.readNamespacedSecret(name, namespace).execute()) != null) {
            log.info("Secret {} already exists, no need to patch it", name);
            return;
        }
        try {
            clearResourceVersionForCreate(secret.getMetadata());
            coreApi.createNamespacedSecret(namespace, secret).execute();
        } catch (ApiException exception) {
            throw resourceFailure("create", path, exception);
        }
    }

    private String toSelector(String labelName, String labelValue) {
        return isNull(labelValue) ? labelName : String.format("%s=%s", labelName, labelValue);
    }

    private String toSelector(Map<String, String> labelValues) {
        return labelValues.entrySet().stream()
            .map(e -> toSelector(e.getKey(), e.getValue()))
            .collect(Collectors.joining(","));
    }

    private <T> T fromRawObject(Object obj, Type type) {
        return JSON.deserialize(JSON.serialize(obj), type);
    }

    public List<CamelKIntegration> getIntegrationsByLabels(Map<String, String> labelValues) throws KubeApiException {
        String selector = toSelector(labelValues);
        try {
            Object rawListObj = customObjectsApi.listNamespacedCustomObject(CAMEL_API_GROUP, "v1", namespace, INTEGRATIONS_PLURAL)
                .labelSelector(selector)
                .execute();
            CamelKIntegrationList listObject = fromRawObject(rawListObj, new TypeToken<CamelKIntegrationList>() {}.getType());
            return listObject.getItems();
        } catch (ApiException exception) {
            throw listFailure(CAMEL_API_GROUP + "/v1/" + INTEGRATIONS_PLURAL, selector, exception);
        }
    }

    public List<V1ServiceMonitor> getServiceMonitorsByLabel(String labelName, String labelValue) throws KubeApiException {
        String selector = toSelector(labelName, labelValue);
        try {
            Object rawListObj = customObjectsApi
                    .listNamespacedCustomObject(MONITORING_API_GROUP, "v1", namespace, SERVICE_MONITORS_PLURAL)
                    .labelSelector(selector)
                    .execute();
            V1ServiceMonitorList listObject = fromRawObject(rawListObj, new TypeToken<V1ServiceMonitorList>() {}.getType());
            return listObject.getItems();
        } catch (ApiException exception) {
            throw listFailure(MONITORING_API_GROUP + "/v1/" + SERVICE_MONITORS_PLURAL, selector, exception);
        }
    }

    /** Lists the custom objects whose labels match {@code labelValues}; a {@code null} value matches any value. */
    public List<KubeCustomObject> getCustomObjectsByLabels(
            String group, String version, String plural, Map<String, String> labelValues
    ) throws KubeApiException {
        String selector = toSelector(labelValues);
        try {
            Object rawListObj = customObjectsApi.listNamespacedCustomObject(group, version, namespace, plural)
                .labelSelector(selector)
                .execute();
            KubeCustomObjectList listObject = fromRawObject(rawListObj, new TypeToken<KubeCustomObjectList>() {}.getType());
            return listObject.getItems();
        } catch (ApiException exception) {
            throw listFailure(group + "/" + version + "/" + plural, selector, exception);
        }
    }

    public List<KubeCustomObject> getCustomObjectsByLabelAndDefinition(
        String labelName,
        String labelValue,
        GenericCustomResources.CustomResourceDefinition crDefinition
    ) throws KubeApiException {
        String selector = toSelector(labelName, labelValue);
        try {
            Object rawListObj = customObjectsApi
                .listNamespacedCustomObject(crDefinition.group(), crDefinition.version(), namespace, crDefinition.plural())
                .labelSelector(selector)
                .execute();
            KubeCustomObjectList listObject = fromRawObject(rawListObj, new TypeToken<KubeCustomObjectList>() {}.getType());
            List<KubeCustomObject> items = listObject.getItems();
            log.debug("Found {} {}/{} object(s). namespace={} labelSelector={}",
                    items.size(), crDefinition.apiVersion(), crDefinition.plural(), namespace, selector);
            return items;
        } catch (ApiException exception) {
            throw listFailure(crDefinition.apiVersion() + "/" + crDefinition.plural(), selector, exception);
        }
    }

    private KubeApiException listFailure(String resource, String selector, Exception exception) {
        if (selector == null) {
            log.error("Failed to list {}. namespace={}", resource, namespace, exception);
            return new KubeApiException(statusMessage("list", exception), exception);
        }
        log.error("Failed to list {}. namespace={} labelSelector={}", resource, namespace, selector, exception);
        return new KubeApiException(statusMessage("list", exception, selector.split("[,=]")), exception);
    }

    private void handleDeleteFailure(String resource, String name, ApiException exception) {
        String path = resource + "/" + name;
        if (exception.getCode() == HttpStatus.NOT_FOUND.value()) {
            log.warn("{} not found. namespace={}", path, namespace);
            return;
        }
        throw resourceFailure("delete", path, exception);
    }

    private KubeApiException resourceFailure(String operation, String path, Exception exception) {
        log.error("Failed to {} {}. namespace={}", operation, path, namespace, exception);
        return new KubeApiException(resourceStatusMessage(operation, path, exception), exception);
    }

    private String resourceStatusMessage(String operation, String path, Exception exception) {
        String name = path.substring(path.lastIndexOf('/') + 1);
        return statusMessage(operation, exception, name);
    }

    private String statusMessage(String operation, Exception exception, String... sensitiveValues) {
        String fallback = "list".equals(operation)
                ? "Failed to list Kubernetes resources."
                : "Failed to " + operation + " the Kubernetes resource.";
        if (!(exception instanceof ApiException apiException)) {
            return fallback;
        }
        try {
            JsonElement body = JSON.deserialize(apiException.getResponseBody(), JsonElement.class);
            if (body instanceof JsonObject status && new JsonPrimitive("Status").equals(status.get("kind"))
                    && status.get("message") instanceof JsonPrimitive message
                    && message.isString() && !message.getAsString().isBlank()) {
                return redactRequestContext(message.getAsString(), sensitiveValues);
            }
        } catch (JsonParseException ignored) {
            // A proxy can return an HTML error page instead of a Kubernetes Status.
        }
        return fallback;
    }

    private String redactRequestContext(String message, String[] sensitiveValues) {
        String decoded = ENCODED_BYTE.matcher(message).replaceAll(match -> {
            char ch = (char) Integer.parseInt(match.group(1), 16);
            return ch >= ' ' && ch <= '~' ? Matcher.quoteReplacement(String.valueOf(ch)) : match.group();
        });
        String result = decoded;
        String tokens = Arrays.stream(sensitiveValues)
                .filter(token -> !token.isBlank())
                .sorted(Comparator.comparingInt(String::length).reversed())
                .map(Pattern::quote)
                .collect(Collectors.joining("|"));
        if (!tokens.isEmpty()) {
            result = result.replaceAll("(?<![\\w-])['\"]?(?:" + tokens + ")['\"]?(?![\\w-])", "[redacted]");
            result = REDACTED_SELECTOR.matcher(result).replaceAll("[redacted]");
        }
        if (namespace != null && !namespace.isBlank()) {
            result = result.replaceAll("(?<![a-zA-Z0-9-])" + Pattern.quote(namespace) + "(?![a-zA-Z0-9-])", "[redacted]");
        }
        return result.equals(decoded) ? message : result;
    }

    public List<KubeCustomObject> getServiceEntries() throws KubeApiException {
        return listCustomObjects(ISTIO_NETWORKING_API_GROUP, ISTIO_NETWORKING_API_VERSION, SERVICE_ENTRIES_PLURAL);
    }

    public List<KubeCustomObject> getDestinationRules() throws KubeApiException {
        return listCustomObjects(ISTIO_NETWORKING_API_GROUP, ISTIO_NETWORKING_API_VERSION, DESTINATION_RULES_PLURAL);
    }

    /**
     * Lists every object of the given kind in this namespace, unfiltered by label -- unlike
     * {@link #getCustomObjectsByLabelAndDefinition}, which scopes to one domain's own resources.
     * {@code ServiceEntry}/{@code DestinationRule} are shared across every domain that targets a
     * given external host, so there's no single domain label to filter by; callers that only need
     * specific ones filter the result themselves. A 404 (the CRD itself isn't installed, e.g. a
     * Core-mesh cluster with no Istio CRDs) is treated as "none exist" rather than an error.
     */
    private List<KubeCustomObject> listCustomObjects(String group, String version, String plural) throws KubeApiException {
        try {
            Object rawListObj = customObjectsApi.listNamespacedCustomObject(group, version, namespace, plural).execute();
            KubeCustomObjectList listObject = fromRawObject(rawListObj, new TypeToken<KubeCustomObjectList>() {}.getType());
            return listObject.getItems();
        } catch (ApiException exception) {
            if (exception.getCode() == HttpStatus.NOT_FOUND.value()) {
                return List.of();
            }
            throw listFailure(group + "/" + version + "/" + plural, null, exception);
        }
    }

    public Optional<KubeCustomObject> getCustomObject(String group, String version, String plural, String name)
            throws KubeApiException {
        Object raw = readOrNull(group + "/" + version + "/" + plural + "/" + name,
                () -> customObjectsApi.getNamespacedCustomObject(group, version, namespace, plural, name).execute());
        return Optional.ofNullable(raw).map(obj -> fromRawObject(obj, KubeCustomObject.class));
    }

    public List<V1Service> getServicesByLabel(String labelName, String labelValue) throws KubeApiException {
        String selector = toSelector(labelName, labelValue);
        try {
            return coreApi.listNamespacedService(namespace)
                    .labelSelector(selector)
                    .execute()
                    .getItems();
        } catch (ApiException exception) {
            throw listFailure("v1/services", selector, exception);
        }
    }

    public List<V1ConfigMap> getConfigMapsByLabel(String labelName, String labelValue) throws KubeApiException {
        String selector = toSelector(labelName, labelValue);
        try {
            return coreApi.listNamespacedConfigMap(namespace)
                    .labelSelector(selector)
                    .execute()
                    .getItems();
        } catch (ApiException exception) {
            throw listFailure("v1/configmaps", selector, exception);
        }
    }

    public List<V1Secret> getSecretsByLabel(String labelName, String labelValue) throws KubeApiException {
        String selector = toSelector(labelName, labelValue);
        try {
            return coreApi.listNamespacedSecret(namespace)
                .labelSelector(selector)
                .execute()
                .getItems();
        } catch (ApiException exception) {
            throw listFailure("v1/secrets", selector, exception);
        }
    }

    public void deleteConfigMap(String name) throws KubeApiException {
        try {
            coreApi.deleteNamespacedConfigMap(name, namespace).execute();
        } catch (ApiException exception) {
            handleDeleteFailure("v1/configmaps", name, exception);
        }
    }

    public void deleteService(String name) throws KubeApiException {
        try {
            coreApi.deleteNamespacedService(name, namespace).execute();
        } catch (ApiException exception) {
            handleDeleteFailure("v1/services", name, exception);
        }
    }

    public void deleteSecret(String name) throws KubeApiException {
        try {
            coreApi.deleteNamespacedSecret(name, namespace).execute();
        } catch (ApiException exception) {
            handleDeleteFailure("v1/secrets", name, exception);
        }
    }

    public void deleteServiceMonitor(String name) throws KubeApiException {
        deleteCustomObject(MONITORING_API_GROUP, "v1", SERVICE_MONITORS_PLURAL, name);
    }

    public Optional<KubeCustomObject> getCamelKIntegration(String name) throws KubeApiException {
        return getCustomObject(CAMEL_API_GROUP, "v1", INTEGRATIONS_PLURAL, name);
    }

    public void deleteCamelKIntegration(String name) throws KubeApiException {
        deleteCustomObject(CAMEL_API_GROUP, "v1", INTEGRATIONS_PLURAL, name);
    }

    public void deleteCustomObject(String group, String version, String plural, String name) throws KubeApiException {
        try {
            customObjectsApi.deleteNamespacedCustomObject(group, version, namespace, plural, name).execute();
        } catch (ApiException exception) {
            handleDeleteFailure(group + "/" + version + "/" + plural, name, exception);
        }
    }
}
