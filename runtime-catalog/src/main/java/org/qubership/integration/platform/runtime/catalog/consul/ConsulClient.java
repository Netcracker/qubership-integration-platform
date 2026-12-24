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

package org.qubership.integration.platform.runtime.catalog.consul;


import com.google.common.collect.Lists;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.qubership.integration.platform.runtime.catalog.consul.exception.ConsulCasConflictException;
import org.qubership.integration.platform.runtime.catalog.consul.exception.ConsulException;
import org.qubership.integration.platform.runtime.catalog.consul.exception.KVNotFoundException;
import org.qubership.integration.platform.runtime.catalog.consul.exception.TxnConflictException;
import org.qubership.integration.platform.runtime.catalog.model.consul.KeyResponse;
import org.qubership.integration.platform.runtime.catalog.model.consul.txn.request.TxnKVRequest;
import org.qubership.integration.platform.runtime.catalog.model.consul.txn.request.TxnRequest;
import org.qubership.integration.platform.runtime.catalog.model.consul.txn.request.TxnVerb;
import org.qubership.integration.platform.runtime.catalog.model.consul.txn.response.TxnResponse;
import org.qubership.integration.platform.runtime.catalog.secrets.ConsulAdminTokenEnvironmentPostProcessor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectWriter;
import tools.jackson.databind.SerializationFeature;

import java.util.Collections;
import java.util.List;
import java.util.Map;


@Slf4j
@Component
public class ConsulClient {
    public static final int MAX_TXN_SIZE = 64;
    private static final int DEFAULT_TXN_BODY_LIMIT = 512 * 1024;
    public static final String CONSUL_TOKEN_HEADER = "X-Consul-Token";
    public static final String CONSUL_INDEX_HEADER = "X-Consul-Index";
    public static final String CONSUL_KV_PATH = "/v1/kv";
    public static final String CONSUL_TXN_PATH = "/v1/txn";
    public static final String CONSUL_KV_CAS_PARAMS = "?cas={cas}";
    public static final String CONSUL_KV_QUERY_PARAMS = "?recurse={recurse}&index={index}&wait={wait}";
    public static final String CONSUL_KV_DELETE_PARAMS = "?recurse={recurse}";

    private final String consulUrl;

    @Value("${consul.token}")
    private String consulToken;

    private final RestTemplate restTemplate;
    private final ObjectWriter transactionWriter;

    @Autowired
    public ConsulClient(@Qualifier("restTemplateMS") RestTemplate restTemplate,
                        @Value("${consul.url}") String consulUrl,
                        @Qualifier("primaryObjectMapper") ObjectMapper objectMapper) {
        this.restTemplate = restTemplate;
        this.consulUrl = StringUtils.strip(consulUrl, "/");
        this.transactionWriter = objectMapper.writer().without(SerializationFeature.INDENT_OUTPUT);
    }

    public List<KeyResponse> getKV(String key, boolean recurse) throws KVNotFoundException {
        return waitForKVChanges(key, recurse, 0, "0").getRight();
    }

    public void deleteKey(String key) {
        HttpEntity<Object> entity = new HttpEntity<>(buildCommonHeaders());
        ResponseEntity<String> response = restTemplate.exchange(consulUrl + CONSUL_KV_PATH + key,
                HttpMethod.DELETE, entity, String.class);

        if (response.getStatusCode() != HttpStatus.OK) {
            log.error("Failed to remove KEY in consul, code: {}, body: {}",
                    response.getStatusCode(), response.getBody());
            throw new RuntimeException("Failed to remove KEY in consul, response with non 2xx code");
        }

        if (!"true".equalsIgnoreCase(response.getBody())) {
            throw new RuntimeException("Failed remove KEY in consul, response: " + response);
        }
    }


    public void deleteKV(String key, boolean recurse) {
        HttpEntity<Object> entity = new HttpEntity<>(buildCommonHeaders());
        ResponseEntity<String> response = restTemplate.exchange(consulUrl + CONSUL_KV_PATH + key + CONSUL_KV_DELETE_PARAMS,
                HttpMethod.DELETE, entity, String.class,
                Map.of("recurse", recurse));

        if (response.getStatusCode() != HttpStatus.OK) {
            log.error("Failed to remove KEY in consul, code: {}, body: {}",
                    response.getStatusCode(), response.getBody());
            throw new RuntimeException("Failed to remove KEY in consul, response with non 2xx code");
        }

        if (!"true".equalsIgnoreCase(response.getBody())) {
            throw new RuntimeException("Failed remove KEY in consul, response: " + response);
        }
    }

    /**
     * @param keys path without leading slash (e.g. 'config/test/key')
     */
    public void deleteKVsInTransaction(List<String> keys) {
        doTxnBatchedRequest(
                keys.stream()
                        .map(key -> new TxnRequest(
                                TxnKVRequest.builder()
                                        .verb(TxnVerb.DELETE)
                                        .key(key)
                                        .build()))
                        .toList()
        );
    }

    public void createOrUpdateKV(String key, Object value) {
        HttpHeaders headers = buildCommonHeaders();
        if (value instanceof String) {
            headers.setContentType(MediaType.TEXT_PLAIN);
        }
        HttpEntity<Object> entity = new HttpEntity<>(value, headers);
        ResponseEntity<String> response = restTemplate.exchange(consulUrl + CONSUL_KV_PATH + key,
                HttpMethod.PUT, entity, String.class);

        if (response.getStatusCode() != HttpStatus.OK) {
            log.error("Failed to create or update KV in consul, code: {}, body: {}",
                    response.getStatusCode(), response.getBody());
            throw new RuntimeException("Failed to create or update KV in consul, response with non 2xx code");
        }

        if (!"true".equalsIgnoreCase(response.getBody())) {
            throw new RuntimeException("Failed update/create KV in consul, response: " + response);
        }
    }

    public void checkAndSetKV(String key, Object value, long index) {
        HttpEntity<Object> entity = new HttpEntity<>(value, buildCommonHeaders());
        ResponseEntity<String> response = restTemplate.exchange(
            consulUrl + CONSUL_KV_PATH + key + CONSUL_KV_CAS_PARAMS,
            HttpMethod.PUT,
            entity,
            String.class,
            Map.of("cas", index)
        );

        if (response.getStatusCode() != HttpStatus.OK) {
            log.error("Failed to update KV in consul, code: {}, body: {}",
                response.getStatusCode(), response.getBody());
            throw new ConsulException("Consul returned HTTP " + response.getStatusCode().value()
                + " for the update to key " + key);
        }

        if ("false".equalsIgnoreCase(response.getBody())) {
            throw new ConsulCasConflictException("Consul rejected the update because key " + key
                + " changed since it was read. Refresh the configuration and try again.");
        }
        if (!"true".equalsIgnoreCase(response.getBody())) {
            throw new ConsulException("Consul returned an unexpected response for the update to key " + key);
        }
    }

    /**
     * @param map key/value mapping, key - path without a leading slash (e.g. 'config/test/key')
     */
    public void createOrUpdateKVsInTransaction(Map<String, String> map) {
        doTxnBatchedRequest(
                map.entrySet().stream()
                        .map(entry -> new TxnRequest(
                                TxnKVRequest.builder()
                                        .verb(TxnVerb.SET)
                                        .key(entry.getKey())
                                        .value(entry.getValue())
                                        .build()))
                        .toList()
        );
    }

    public record CasUpdate(String key, String jsonValue, long modifyIndex) {}

    public void checkAndSetKVsInTransaction(List<CasUpdate> updates) {
        List<TxnRequest> requests = updates.stream()
                .map(update -> new TxnRequest(TxnKVRequest.builder()
                        .verb(TxnVerb.CAS)
                        .key(update.key())
                        .value(update.jsonValue())
                        .index(update.modifyIndex())
                        .build()))
                .toList();
        for (List<TxnRequest> batch : Lists.partition(requests, MAX_TXN_SIZE)) {
            writeCasBatch(batch);
        }
    }

    private void writeCasBatch(List<TxnRequest> batch) {
        byte[] body;
        try {
            body = transactionWriter.writeValueAsBytes(batch);
        } catch (JacksonException e) {
            throw new ConsulException("Failed to serialize Consul transaction", e);
        }
        if (body.length <= DEFAULT_TXN_BODY_LIMIT) {
            doTxnRequest(body);
        } else if (batch.size() == 1) {
            throw new ConsulException("Consul transaction exceeds the request size limit for key "
                    + batch.getFirst().getKv().getKey());
        } else {
            int midpoint = batch.size() / 2;
            writeCasBatch(batch.subList(0, midpoint));
            writeCasBatch(batch.subList(midpoint, batch.size()));
        }
    }

    private TxnResponse doTxnBatchedRequest(List<TxnRequest> request) throws ConsulException {
        if (request.size() <= MAX_TXN_SIZE) {
            return doTxnRequest(request);
        }

        TxnResponse result = new TxnResponse();
        for (List<TxnRequest> txnRequests : Lists.partition(request, MAX_TXN_SIZE)) {
            result.merge(doTxnRequest(txnRequests));
        }
        return result;
    }


    /**
     * Consul constraint - maximum {@link ConsulClient#MAX_TXN_SIZE} operations per txn request
     */
    private TxnResponse doTxnRequest(List<TxnRequest> request) throws ConsulException {
        return executeTxnRequest(new HttpEntity<>(request, buildCommonHeaders()));
    }

    private TxnResponse doTxnRequest(byte[] body) throws ConsulException {
        return executeTxnRequest(new HttpEntity<>(body, buildCommonHeaders()));
    }

    private TxnResponse executeTxnRequest(HttpEntity<?> entity) throws ConsulException {
        ResponseEntity<TxnResponse> response = null;
        try {
            response = restTemplate.exchange(
                    consulUrl + CONSUL_TXN_PATH, HttpMethod.PUT, entity, new ParameterizedTypeReference<>() {});
            if (response.getStatusCode() != HttpStatus.OK) {
                log.error("Failed to complete txn consul request, code: {}, body: {}",
                        response.getStatusCode(), response.getBody());
                throw new RuntimeException("Failed to complete txn consul request, response with non 200 code");
            }
            if (response.getBody() == null || response.getBody().getErrors() != null) {
                throw new RuntimeException();
            }
            return response.getBody();
        } catch (HttpClientErrorException hcee) {
            if (hcee.getStatusCode() == HttpStatus.CONFLICT) {
                log.error("Consul txn request failed with code 409 conflict: {}", hcee.getMessage());
                throw new TxnConflictException("Consul txn request failed with code 409 conflict", hcee);
            } else {
                log.error("Consul txn request failed with http error", hcee);
                throw new ConsulException("Consul txn request failed with http error", hcee);
            }
        } catch (Exception e) {
            String errorMessage = "Consul txn request failed";
            if (response != null && response.getBody() != null && response.getBody().getErrors() != null) {
                errorMessage = errorMessage + " , response errors: " + response.getBody().getErrors();
            }
            log.error(errorMessage, e);
            throw new ConsulException("Consul txn request failed", e);
        }
    }

    public Pair<Long, List<KeyResponse>> waitForKVChanges(String key, boolean recurse, long index, String waitTimeout) throws KVNotFoundException {
        HttpEntity<Object> entity = new HttpEntity<>(buildCommonHeaders());
        try {
            ResponseEntity<List<KeyResponse>> response = restTemplate.exchange(consulUrl + CONSUL_KV_PATH + key + CONSUL_KV_QUERY_PARAMS,
                    HttpMethod.GET, entity, new ParameterizedTypeReference<>() {
                    },
                    Map.of("recurse", recurse,
                            "index", index,
                            "wait", waitTimeout));

            if (response.getStatusCode() != HttpStatus.OK) {
                log.error("Failed to get KV from consul, code: {}, body: {}",
                        response.getStatusCode(), response.getBody());
                throw new RuntimeException("Failed to get KV from consul, response with non 200 code");
            }

            return Pair.of(
                    Long.parseLong(response.getHeaders().get(CONSUL_INDEX_HEADER).get(0)),
                    response.getBody() == null ? Collections.emptyList() : response.getBody());
        } catch (HttpClientErrorException hcee) {
            if (hcee.getStatusCode() == HttpStatus.NOT_FOUND) {
                throw new KVNotFoundException("KV not present in consul");
            }
            throw hcee;
        }
    }

    private HttpHeaders buildCommonHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set(CONSUL_TOKEN_HEADER, resolveConsulToken());
        return headers;
    }

    private String resolveConsulToken() {
        String token = ConsulAdminTokenEnvironmentPostProcessor.readToken();
        return token == null ? consulToken : token;
    }
}
