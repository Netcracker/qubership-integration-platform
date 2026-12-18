package org.qubership.integration.platform.runtime.catalog.service.extractor;

import com.fasterxml.jackson.databind.JsonNode;
import org.apache.commons.lang3.StringUtils;
import org.qubership.integration.platform.io.model.exportimport.system.ServiceDocument;
import org.qubership.integration.platform.parsers.impl.GraphqlSpecificationParser;
import org.qubership.integration.platform.parsers.impl.WsdlSpecificationParser;
import org.qubership.integration.platform.parsers.model.ParsedOperation;
import org.qubership.integration.platform.runtime.catalog.model.system.OperationProtocol;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.Operation;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

final class OperationLookup {
    static String savedGraphqlField(Operation operation) {
        JsonNode specification = operation.getSpecification();
        String sdl = specification == null ? null : specification.path(GraphqlSpecificationParser.OPERATION_IN_SPEC_KEY).textValue();
        String path = operation.getPath();
        return sdl != null && (sdl.equals(path) || Objects.equals(path, operation.getName())) ? sdl : null;
    }

    private record OperationKey(String path, String method) {
        OperationKey {
            method = method == null ? null : method.toUpperCase(Locale.ROOT);
        }
    }

    private final Map<OperationKey, List<ParsedOperation>> byKey = new HashMap<>();
    private final Map<OperationKey, Map<String, List<ParsedOperation>>> byKeyAndName = new HashMap<>();
    private final Map<String, ParsedOperation> byWireName = new HashMap<>();
    private final List<ParsedOperation> operations;

    OperationLookup(List<ParsedOperation> operations, OperationProtocol protocol) {
        this.operations = operations;
        for (ParsedOperation operation : operations) {
            OperationKey key = new OperationKey(operation.getPath(), operation.getMethod());
            byKey.computeIfAbsent(key, ignored -> new ArrayList<>()).add(operation);
            if (protocol == OperationProtocol.GRPC) {
                String wireName = ServiceDocument.protobufOperationName(operation.getSpecification());
                if (wireName != null) {
                    byWireName.putIfAbsent(wireName, operation);
                }
            }
        }
        byKey.forEach((key, candidates) -> {
            if (protocol == OperationProtocol.SOAP || candidates.size() > 1) {
                Map<String, List<ParsedOperation>> byName = new HashMap<>();
                for (ParsedOperation candidate : candidates) {
                    byName.computeIfAbsent(candidate.getName(), ignored -> new ArrayList<>()).add(candidate);
                }
                byKeyAndName.put(key, byName);
            }
        });
    }

    private List<ParsedOperation> candidates(String path, String method) {
        return byKey.getOrDefault(new OperationKey(path, method), List.of());
    }

    private List<ParsedOperation> candidates(String path, String method, String name) {
        return byKeyAndName.getOrDefault(new OperationKey(path, method), Map.of())
                .getOrDefault(name, List.of());
    }

    ParsedOperation match(Operation operation, GraphqlSpecificationParser graphql) {
        if (operations.isEmpty()) {
            return null;
        }
        List<ParsedOperation> candidates = candidates(operation.getPath(), operation.getMethod());
        OperationProtocol protocol = operation.getSystemModel().protocol();
        if (protocol == OperationProtocol.GRPC) {
            return matchProtobuf(operation, candidates);
        }
        if (protocol == OperationProtocol.SOAP && hasWsdlBinding(operation.getSpecification())) {
            return WsdlSpecificationParser.findUniqueBinding(
                    candidates("", "POST", operation.getName()),
                    operation.getSpecification());
        }
        if (candidates.size() == 1) {
            return candidates.getFirst();
        }
        if (candidates.isEmpty() && protocol == OperationProtocol.GRAPHQL) {
            return matchGraphql(operation, graphql);
        }
        List<ParsedOperation> namedCandidates = candidates(
                operation.getPath(), operation.getMethod(), operation.getName());
        return namedCandidates.isEmpty() ? null : namedCandidates.getFirst();
    }

    private static boolean hasWsdlBinding(JsonNode specification) {
        return specification != null && specification.hasNonNull("binding");
    }

    private ParsedOperation matchGraphql(Operation operation, GraphqlSpecificationParser graphql) {
        String path = operation.getPath();
        String sdl = StringUtils.defaultIfEmpty(savedGraphqlField(operation),
                Objects.equals(path, operation.getName()) ? null : path);
        return operations.stream()
                .filter(candidate -> StringUtils.equalsIgnoreCase(candidate.getMethod(), operation.getMethod()))
                .filter(candidate -> Objects.equals(candidate.getName(), operation.getName()))
                .filter(candidate -> sdl == null || graphql != null && graphql.sameField(sdl, candidate.getPath()))
                .findFirst().orElse(null);
    }

    private ParsedOperation matchProtobuf(Operation operation, List<ParsedOperation> candidates) {
        String wireOperation = operation.getSystemModel().isApi() ? ServiceDocument.protobufOperationName(operation.getSpecification()) : null;
        if (wireOperation != null) {
            return byWireName.get(wireOperation);
        }
        boolean historicalPath = candidates.isEmpty() && StringUtils.startsWith(operation.getPath(), "null.");
        List<ParsedOperation> matches = historicalPath
                ? candidates(operation.getPath().substring("null.".length()), operation.getMethod()) : candidates;
        return matches.stream()
                .filter(candidate -> Objects.equals(candidate.getMethod(), operation.getMethod()))
                .filter(candidate -> !historicalPath || Objects.equals(candidate.getName(), operation.getName()))
                .findFirst().orElse(null);
    }
}
