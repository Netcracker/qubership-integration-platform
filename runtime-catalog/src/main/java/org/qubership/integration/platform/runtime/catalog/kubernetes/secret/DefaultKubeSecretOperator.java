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

package org.qubership.integration.platform.runtime.catalog.kubernetes.secret;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.kubernetes.client.custom.V1Patch;
import io.kubernetes.client.openapi.ApiClient;
import io.kubernetes.client.openapi.ApiException;
import io.kubernetes.client.openapi.apis.AppsV1Api;
import io.kubernetes.client.openapi.apis.CoreV1Api;
import io.kubernetes.client.openapi.apis.CustomObjectsApi;
import io.kubernetes.client.openapi.models.V1ObjectMeta;
import io.kubernetes.client.openapi.models.V1Secret;
import io.kubernetes.client.openapi.models.V1SecretList;
import io.kubernetes.client.util.PatchUtils;
import io.kubernetes.client.util.ProxyContentTypeRequestBody;
import lombok.extern.slf4j.Slf4j;
import okhttp3.Request;
import org.apache.commons.lang3.tuple.Pair;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.kubernetes.KubeApiException;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.kubernetes.KubeApiNotFoundException;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.kubernetes.SecretAlreadyExists;
import org.qubership.integration.platform.runtime.catalog.model.json.JsonPatch;
import org.qubership.integration.platform.runtime.catalog.model.json.PatchOperation;
import org.springframework.lang.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.stream.Collectors;


@Slf4j
public class DefaultKubeSecretOperator implements KubeSecretOperator {
    public static final String SECRET_LABELS_PATH = "/metadata/labels";
    public static final String SECRET_DATA_PATH = "/data";

    private static final String METADATA_NAME_FIELD = "metadata.name";
    private static final String DEFAULT_ERR_MESSAGE = "Invalid k8s cluster parameters or API error. ";

    private final ObjectMapper objectMapper;
    private final CoreV1Api coreApi;
    private final AppsV1Api appsApi;
    private final CustomObjectsApi customObjectsApi;

    private final String namespace;

    public DefaultKubeSecretOperator() {
        coreApi = new CoreV1Api();
        appsApi = new AppsV1Api();
        customObjectsApi = new CustomObjectsApi();
        namespace = null;
        this.objectMapper = JsonMapper.builder()
                .changeDefaultPropertyInclusion(inclusion -> inclusion.withValueInclusion(JsonInclude.Include.NON_EMPTY))
                .build();
    }

    public DefaultKubeSecretOperator(
            ApiClient client,
            String namespace) {

        coreApi = new CoreV1Api();
        coreApi.setApiClient(client);

        appsApi = new AppsV1Api();
        appsApi.setApiClient(client);

        customObjectsApi = new CustomObjectsApi();
        customObjectsApi.setApiClient(client);

        this.namespace = namespace;
        this.objectMapper = JsonMapper.builder()
                .changeDefaultPropertyInclusion(inclusion -> inclusion.withValueInclusion(JsonInclude.Include.NON_EMPTY))
                .build();
    }

    @Override
    public ConcurrentMap<String, ConcurrentMap<String, String>> getAllSecretsWithLabel(Pair<String, String> label) {
        ConcurrentMap<String, ConcurrentMap<String, String>> secrets = new ConcurrentHashMap<>();

        try {
            V1SecretList secretList = coreApi.listNamespacedSecret(namespace)
                    .labelSelector(label.getKey() + "=" + label.getValue())
                    .execute();

            List<V1Secret> secretListItems = secretList.getItems();
            for (V1Secret secret : secretListItems) {
                V1ObjectMeta metadata = secret.getMetadata();
                if (metadata == null) {
                    continue;
                }

                ConcurrentMap<String, String> dataMap = new ConcurrentHashMap<>();
                if (secret.getData() != null) {
                    secret.getData().forEach((k, v) -> dataMap.put(k, new String(v)));
                }
                secrets.put(metadata.getName(), dataMap);
            }
        } catch (ApiException e) {
            if (e.getCode() != 404) {
                log.error(DEFAULT_ERR_MESSAGE + e.getResponseBody());
                throw new KubeApiException(DEFAULT_ERR_MESSAGE + e.getResponseBody(), e);
            }
        } catch (Exception e) {
            log.error(DEFAULT_ERR_MESSAGE + e.getMessage());
            throw new KubeApiException(DEFAULT_ERR_MESSAGE + e.getMessage(), e);
        }

        return secrets;
    }

    @Override
    @Nullable
    public V1Secret getSecretObjectByName(String name) {
        try {
            return coreApi.readNamespacedSecret(name, namespace).execute();
        } catch (ApiException e) {
            if (e.getCode() != 404) {
                log.error(DEFAULT_ERR_MESSAGE + e.getResponseBody());
                throw new KubeApiException(DEFAULT_ERR_MESSAGE + e.getResponseBody(), e);
            }

            return null;
        } catch (Exception e) {
            log.error(DEFAULT_ERR_MESSAGE + e.getMessage());
            throw new KubeApiException(DEFAULT_ERR_MESSAGE + e.getMessage(), e);
        }
    }

    @Override
    public ConcurrentMap<String, String> getSecretByName(String name, boolean failIfNotExist) throws KubeApiException {
        ConcurrentMap<String, String> secretMap = new ConcurrentHashMap<>();

        try {
            V1Secret secret = coreApi.readNamespacedSecret(name, namespace).execute();

            if (secret.getData() != null) {
                secret.getData().forEach((k, v) -> secretMap.put(k, new String(v)));
            }
        } catch (ApiException e) {
            if (failIfNotExist || e.getCode() != 404) {
                if (e.getCode() == 404) {
                    throw new KubeApiNotFoundException("Kube secret not found", e);
                }

                log.error(DEFAULT_ERR_MESSAGE + e.getResponseBody());
                throw new KubeApiException(DEFAULT_ERR_MESSAGE + e.getResponseBody(), e);
            }
        } catch (Exception e) {
            log.error(DEFAULT_ERR_MESSAGE + e.getMessage());
            throw new KubeApiException(DEFAULT_ERR_MESSAGE + e.getMessage(), e);
        }
        return secretMap;
    }

    @Override
    public Map<String, String> getSecretByName(String name, Pair<String, String> label) {
        V1Secret secret = getSecretObjectByName(name);
        if (secret == null || secret.getMetadata() == null || secret.getMetadata().getLabels() == null
                || !label.getValue().equals(secret.getMetadata().getLabels().get(label.getKey()))
                || secret.getData() == null) {
            return Map.of();
        }

        Map<String, String> data = new HashMap<>();
        secret.getData().forEach((key, value) -> data.put(key, new String(value)));
        return data;
    }

    @Override
    public void createSecret(String name, Pair<String, String> label, Map<String, String> data) {
        try {
            Map<String, byte[]> dataByte = data == null ? Collections.emptyMap() : data.entrySet().stream()
                    .collect(Collectors.toMap(Map.Entry::getKey, entry -> entry.getValue().getBytes()));

            V1Secret secret = new V1Secret();
            V1ObjectMeta metadata = new V1ObjectMeta();
            metadata.setName(name);
            metadata.setNamespace(namespace);
            metadata.setLabels(Collections.singletonMap(label.getKey(), label.getValue()));
            secret.setMetadata(metadata);
            secret.setData(dataByte);

            coreApi.createNamespacedSecret(namespace, secret).execute();
        } catch (ApiException e) {
            if (e.getCode() == 409) {
                throw new SecretAlreadyExists("Secret with name " + name + " already exists");
            }

            log.error(DEFAULT_ERR_MESSAGE + e.getResponseBody());
            throw new KubeApiException(DEFAULT_ERR_MESSAGE + e.getResponseBody(), e);
        } catch (Exception e) {
            log.error(DEFAULT_ERR_MESSAGE + e.getMessage());
            throw new KubeApiException(DEFAULT_ERR_MESSAGE + e.getMessage(), e);
        }
    }

    @Override
    public ConcurrentMap<String, String> addSecretData(String secretName, Map<String, String> data, boolean init) {
        List<JsonPatch> patches = new ArrayList<>();
        if (init) {
            patches.add(new JsonPatch(PatchOperation.ADD, SECRET_DATA_PATH, Collections.emptyMap()));
        }

        for (Map.Entry<String, String> entry : data.entrySet()) {
            patches.add(new JsonPatch(PatchOperation.ADD, getDataKeyPath(entry.getKey()), entry.getValue().getBytes()));
        }

        return updateSecretData(secretName, patches);
    }

    @Override
    public ConcurrentMap<String, String> removeSecretData(String secretName, Set<String> keys) {
        List<JsonPatch> patches = keys.stream()
                .map(key -> new JsonPatch(PatchOperation.REMOVE, getDataKeyPath(key), null))
                .toList();
        return updateSecretData(secretName, patches);
    }

    @Override
    public void removeSecretDataAsync(String secretName, Set<String> keys, SecretUpdateCallback callback) {
        List<JsonPatch> patches = keys.stream()
                .map(key -> new JsonPatch(PatchOperation.REMOVE, getDataKeyPath(key), null))
                .toList();

        try {
            PatchUtils.PatchCallFunc patchFunc = getPatchFunction(secretName, patches);
            Request request = patchFunc.getCall().request();
            coreApi.getApiClient().executeAsync(
                    coreApi
                            .getApiClient()
                            .getHttpClient()
                            .newCall(
                                    patchFunc
                                            .getCall()
                                            .request()
                                            .newBuilder()
                                            .patch(new ProxyContentTypeRequestBody(
                                                    request.body(), V1Patch.PATCH_FORMAT_JSON_PATCH))
                                            .build()
                            ),
                    V1Secret.class,
                    callback
            );
        } catch (ApiException e) {
            log.error(DEFAULT_ERR_MESSAGE + e.getResponseBody());
            throw new KubeApiException(DEFAULT_ERR_MESSAGE + e.getResponseBody(), e);
        }
    }

    @Override
    public ConcurrentMap<String, String> updateSecretData(String secretName, Map<String, String> data) {
        List<JsonPatch> patches = data.entrySet().stream()
                .map(dataEntry -> new JsonPatch(PatchOperation.REPLACE, getDataKeyPath(dataEntry.getKey()), dataEntry.getValue().getBytes()))
                .toList();
        return updateSecretData(secretName, patches);
    }

    private ConcurrentMap<String, String> updateSecretData(String secretName, List<JsonPatch> patches) {
        ConcurrentMap<String, String> secretMap = new ConcurrentHashMap<>();

        try {
            V1Secret secret = PatchUtils.patch(
                    V1Secret.class,
                    getPatchFunction(secretName, patches),
                    V1Patch.PATCH_FORMAT_JSON_PATCH,
                    coreApi.getApiClient()
            );

            if (secret.getData() != null) {
                secret.getData().forEach((k, v) -> secretMap.put(k, new String(v)));
            }
        } catch (ApiException e) {
            log.error(DEFAULT_ERR_MESSAGE + e.getResponseBody());
            throw new KubeApiException(DEFAULT_ERR_MESSAGE + e.getResponseBody(), e);
        }

        return secretMap;
    }

    private PatchUtils.PatchCallFunc getPatchFunction(String secretName, List<JsonPatch> patches) {
        return () -> {
            try {
                return coreApi.patchNamespacedSecret(
                        secretName,
                        namespace,
                        new V1Patch(objectMapper.writeValueAsString(patches))
                ).buildCall(null);
            } catch (JacksonException e) {
                log.error("Unable to serialize secret patch request", e);
                throw new KubeApiException("Unable to serialize secret patch request", e);
            }
        };
    }

    private String getDataKeyPath(String key) {
        return SECRET_DATA_PATH + "/" + key;
    }
}
