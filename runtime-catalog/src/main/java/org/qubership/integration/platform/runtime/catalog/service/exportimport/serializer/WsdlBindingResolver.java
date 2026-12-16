package org.qubership.integration.platform.runtime.catalog.service.exportimport.serializer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import org.qubership.integration.platform.io.readers.migrations.system.ServiceFormatException;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.impl.WsdlSpecificationParser;
import org.qubership.integration.platform.parsers.impl.WsdlSpecificationParser.MissingWsdlDependencyException;
import org.qubership.integration.platform.parsers.impl.WsdlSpecificationParser.MissingWsdlSourceException;
import org.qubership.integration.platform.parsers.model.ParsedOperation;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.SpecificationImportException;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationSource;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SystemModel;
import org.qubership.integration.platform.runtime.catalog.service.extractor.OperationSchemaExtractor;
import org.qubership.integration.platform.runtime.catalog.service.parsers.OperationIds;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.CONTENT;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.ID;
import static org.qubership.integration.platform.io.readers.migrations.system.V103ServiceFileMigration.RETRY_IN_LEGACY_FORMAT;
import static org.qubership.integration.platform.runtime.catalog.service.exportimport.serializer.ServiceExportErrors.formatFailure;

final class WsdlBindingResolver {
    private static final String OPERATIONS = "operations";
    private static final String SPECIFICATION = "specification";
    private static final String REQUEST_SCHEMA = "requestSchema";
    private static final String RESPONSE_SCHEMAS = "responseSchemas";

    private final YAMLMapper yamlMapper;
    private final OperationSchemaExtractor schemaExtractor;

    WsdlBindingResolver(YAMLMapper yamlMapper, OperationSchemaExtractor schemaExtractor) {
        this.yamlMapper = yamlMapper;
        this.schemaExtractor = schemaExtractor;
    }

    void restore(ObjectNode document, SystemModel model) {
        JsonNode operations = document.path(CONTENT).path(OPERATIONS);
        List<SpecificationSource> sources = model.getSpecificationSources();
        Map<String, List<ParsedOperation>> locators;
        Map<String, JsonNode> bindings;
        try {
            locators = schemaExtractor.readWsdlOperationLocators(sources);
            bindings = readMissingWsdlMetadata(document.path(ID).asText(), operations, sources);
        } catch (SpecificationImportException | SpecificationParserException e) {
            throw wsdlBindingFailure(model, sources, e);
        }
        for (JsonNode operation : operations) {
            String operationId = operation.path(ID).asText();
            JsonNode parsed = bindings.get(operationId);
            if (parsed != null) {
                ObjectNode object = (ObjectNode) operation;
                ObjectNode metadata = object.get(SPECIFICATION) instanceof ObjectNode existing
                        ? existing : object.putObject(SPECIFICATION);
                parsed.fields().forEachRemaining(field -> metadata.set(field.getKey(), field.getValue()));
            }
            JsonNode locator = operation.path(SPECIFICATION);
            if (locator.hasNonNull("binding")) {
                ParsedOperation match = WsdlSpecificationParser.findUniqueBinding(
                        locators.getOrDefault(operation.path("name").asText(), List.of()), locator);
                if (match == null) {
                    String recovery = "Check the operation name, binding, binding namespace, and protocol against the WSDL, then retry.";
                    if (!model.isApi()) {
                        recovery += " " + RETRY_IN_LEGACY_FORMAT;
                    }
                    throw formatFailure(model, "Operation " + operationId + " has no unique match in the WSDL sources",
                            recovery);
                }
                if (!locator.hasNonNull("protocol")) {
                    ((ObjectNode) locator).set("protocol", match.getSpecification().path("protocol"));
                }
            }
        }
    }

    private Map<String, JsonNode> readMissingWsdlMetadata(
            String modelId, JsonNode operations, List<SpecificationSource> sources) {
        List<JsonNode> missing = new ArrayList<>();
        operations.forEach(operation -> {
            if (!operation.path(SPECIFICATION).hasNonNull("binding")) {
                missing.add(operation);
            }
        });
        if (missing.isEmpty()) {
            return Map.of();
        }
        boolean compareSchemas = missing.stream().anyMatch(operation -> needsWsdlBindingFromSchemas(operation)
                && (operation.hasNonNull(REQUEST_SCHEMA) || operation.hasNonNull(RESPONSE_SCHEMAS)));
        List<ParsedOperation> candidates = schemaExtractor.readHistoricalWsdlOperations(sources,
                compareSchemas ? WsdlSpecificationParser.Output.SCHEMAS : WsdlSpecificationParser.Output.LOCATORS);

        Map<String, JsonNode> byId = new HashMap<>();
        Map<String, List<ParsedOperation>> byName = new HashMap<>();
        Set<String> usedIds = new HashSet<>();
        for (ParsedOperation candidate : candidates) {
            String id = OperationIds.allocate(modelId, candidate.getName(), usedIds, ignored -> { });
            byId.put(id, candidate.getSpecification());
            byName.computeIfAbsent(candidate.getName(), ignored -> new ArrayList<>()).add(candidate);
        }
        Map<String, JsonNode> bindings = new HashMap<>();
        for (JsonNode operation : missing) {
            String id = operation.path(ID).asText();
            List<ParsedOperation> named = byName.getOrDefault(operation.path("name").asText(), List.of());
            JsonNode metadata;
            if (needsWsdlBindingFromSchemas(operation)) {
                metadata = matchWsdlBinding(operation, named);
            } else {
                JsonNode uniqueMatch = named.size() == 1 ? named.getFirst().getSpecification() : null;
                metadata = byId.getOrDefault(id, uniqueMatch);
            }
            if (metadata != null) {
                bindings.put(id, metadata);
            }
        }
        return bindings;
    }

    private static boolean needsWsdlBindingFromSchemas(JsonNode operation) {
        JsonNode specification = operation.path(SPECIFICATION);
        return !specification.hasNonNull("binding") && specification.hasNonNull("operationId");
    }

    private JsonNode matchWsdlBinding(JsonNode operation, List<ParsedOperation> candidates) {
        // Older VS Code exports used one operation ID per name, regardless of binding.
        List<JsonNode> matches = candidates.stream()
                .filter(candidate -> matchesSavedSchema(operation, REQUEST_SCHEMA, candidate.getRequestSchema())
                        && matchesSavedSchema(operation, RESPONSE_SCHEMAS, candidate.getResponseSchemas()))
                .map(ParsedOperation::getSpecification)
                .distinct()
                .toList();
        return matches.size() == 1 ? matches.getFirst() : null;
    }

    private boolean matchesSavedSchema(JsonNode operation, String field, Map<String, JsonNode> candidate) {
        return !operation.hasNonNull(field) || operation.get(field).equals(yamlMapper.valueToTree(candidate));
    }

    private static ServiceFormatException wsdlBindingFailure(
            SystemModel model, List<SpecificationSource> sources, Exception e
    ) {
        String cause = rootCauseMessage(e);
        if (sources.stream().noneMatch(SpecificationSource::isMainSource)) {
            return formatFailure(
                    model,
                    "No WSDL source is marked as the root",
                    "Mark the root source or export in the legacy format.",
                    e);
        }
        Throwable parserFailure = e instanceof SpecificationImportException imported && imported.getOriginalException() != null
                ? imported.getOriginalException() : e;
        for (Throwable failure = parserFailure; failure != null; failure = failure.getCause()) {
            if (failure instanceof MissingWsdlSourceException missing) {
                return formatFailure(model, "Referenced WSDL source '" + missing.fileName() + "' is missing",
                        "Restore the source or correct its reference in the importing WSDL or XSD.", e);
            }
            if (failure instanceof MissingWsdlDependencyException dependency) {
                return formatFailure(model, dependency.reason(), "Restore the source or correct its reference.", e);
            }
        }
        return formatFailure(
                model,
                cause,
                "Fix the XML syntax in the WSDL source and retry the export.",
                e);
    }

    private static String rootCauseMessage(Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null
                && current.getCause().getMessage() != null
                && !current.getCause().getMessage().isBlank()) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message != null && message.endsWith(".") ? message.substring(0, message.length() - 1) : message;
    }
}
