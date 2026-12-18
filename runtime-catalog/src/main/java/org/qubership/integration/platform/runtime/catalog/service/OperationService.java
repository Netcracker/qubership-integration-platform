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

package org.qubership.integration.platform.runtime.catalog.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.persistence.EntityNotFoundException;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.tuple.ImmutablePair;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.Chain;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.Operation;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.repository.operations.OperationRepository;
import org.qubership.integration.platform.runtime.catalog.service.extractor.OperationSchemaExtractor;
import org.qubership.integration.platform.runtime.catalog.service.extractor.OperationSchemaExtractor.Schemas;
import org.qubership.integration.platform.runtime.catalog.service.helpers.ElementHelperService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
public class OperationService {
    private static final String OPERATION_WITH_ID_NOT_FOUND_MESSAGE = "Can't find operation with id ";

    private final OperationRepository operationRepository;
    private final ObjectMapper objectMapper;
    private final ElementHelperService elementHelperService;
    private final OperationSchemaExtractor schemaExtractor;

    @Autowired
    public OperationService(
            OperationRepository operationRepository,
            @Qualifier("primaryObjectMapper") ObjectMapper objectMapper,
            ElementHelperService elementHelperService,
            OperationSchemaExtractor schemaExtractor
    ) {
        this.operationRepository = operationRepository;
        this.objectMapper = objectMapper;
        this.elementHelperService = elementHelperService;
        this.schemaExtractor = schemaExtractor;
    }

    public List<Operation> getOperationsByModel(
            String modelId,
            int offset,
            int count,
            String prefixFilter,
            List<String> sortColumns) {

        return getOperations(modelId, offset, count, prefixFilter, sortColumns);
    }

    private List<Operation> getOperations(
            String modelId,
            int offset,
            int limit,
            String prefixFilter,
            List<String> sortColumns) {

        if (offset < 0 || limit < 0) { // invalid indexes
            return Collections.emptyList();
        }

        prefixFilter = prefixFilter.stripLeading().stripTrailing();

        boolean filterPresent = !prefixFilter.isEmpty();
        List<String> query = Arrays.asList(prefixFilter.split("\\s+"));

        List<Operation> operations;
        if (limit > 0) { // partial operations loading
            operations = filterPresent
                    ? operationRepository.getOperationsByFilter(modelId, query, sortColumns, offset, limit)
                    : operationRepository.getOperations(modelId, sortColumns, offset, limit);
        } else {
            operations = filterPresent
                    ? operationRepository.getOperationsByFilter(modelId, query, sortColumns)
                    : operationRepository.getOperations(modelId, sortColumns);
        }

        return operations.stream()
                .peek(this::enrichOperationWithChains)
                .collect(Collectors.toList());
    }

    public Operation getOperation(String operationId) {
        return operationRepository.findById(operationId)
                .orElseThrow(() -> new EntityNotFoundException(OPERATION_WITH_ID_NOT_FOUND_MESSAGE + operationId));
    }

    public record OperationWithSchemas(Operation operation, Schemas schemas) {
    }

    @Transactional(readOnly = true)
    public OperationWithSchemas getOperationWithSchemas(String operationId, boolean light) {
        Operation operation = getOperation(operationId);
        Schemas schemas = schemaExtractor.resolve(operation);
        return new OperationWithSchemas(operation, light ? toLightSchemas(schemas) : schemas);
    }

    private Schemas toLightSchemas(Schemas schemas) {
        Map<String, JsonNode> requestLight = schemas.requestOrEmpty().keySet().stream()
                .map(key -> new ImmutablePair<String, JsonNode>(key, objectMapper.createObjectNode()))
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));

        Map<String, JsonNode> responsesLight = schemas.responsesOrEmpty().entrySet().stream()
                .map(entry -> {
                    Iterator<String> fields = entry.getValue().fieldNames();
                    ObjectNode contentTypes = objectMapper.createObjectNode();
                    fields.forEachRemaining(contentType -> contentTypes.set(contentType, objectMapper.createObjectNode()));
                    return new ImmutablePair<String, JsonNode>(entry.getKey(), contentTypes);
                })
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        return new Schemas(schemas.specification(),
                schemas.requestSchema() == null ? null : requestLight,
                schemas.responseSchemas() == null ? null : responsesLight);
    }

    @Transactional(readOnly = true)
    public String getSpecification(String operationId) {
        Operation operation = getOperation(operationId);
        JsonNode specification = operation.getSpecification();
        if (schemaExtractor.needsDerivedSpecification(operation.getSystemModel(), specification)) {
            specification = schemaExtractor.resolve(operation).specification();
        }
        return specification == null ? null : specification.toString();
    }

    @Transactional(readOnly = true)
    public JsonNode getRequestSchema(String operationId, String contentType) {
        return schemaExtractor.resolve(getOperation(operationId)).requestOrEmpty().get(contentType);
    }

    @Transactional(readOnly = true)
    public JsonNode getResponseSchema(String operationId, String contentType, String responseCode) {
        JsonNode schemas = schemaExtractor.resolve(getOperation(operationId)).responsesOrEmpty().get(responseCode);
        return schemas == null ? null : schemas.get(contentType);
    }

    private void enrichOperationWithChains(Operation operation) {
        List<Chain> chains = elementHelperService.findBySystemAndOperationId(null, operation.getId());
        operation.setChains(chains);
    }
}
