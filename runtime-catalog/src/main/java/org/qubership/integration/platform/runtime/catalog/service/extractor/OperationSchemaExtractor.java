package org.qubership.integration.platform.runtime.catalog.service.extractor;

import org.apache.commons.lang3.StringUtils;
import org.qubership.integration.platform.parsers.SpecificationParser;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.impl.GraphqlSpecificationParser;
import org.qubership.integration.platform.parsers.impl.SwaggerSpecificationParser;
import org.qubership.integration.platform.parsers.impl.WsdlSpecificationParser;
import org.qubership.integration.platform.parsers.model.ParsedOperation;
import org.qubership.integration.platform.parsers.model.ParsedSystemModel;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.SpecificationImportException;
import org.qubership.integration.platform.runtime.catalog.model.system.OperationProtocol;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.Operation;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationSource;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SystemModel;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static org.qubership.integration.platform.runtime.catalog.adapters.SpecificationSourceAdapter.toParserSources;

@Service
public class OperationSchemaExtractor {

    private final OperationSourceParser sourceParser;

    public OperationSchemaExtractor(List<SpecificationParser> registeredParsers) {
        sourceParser = new OperationSourceParser(registeredParsers);
    }

    public record Schemas(JsonNode specification, Map<String, JsonNode> requestSchema, Map<String, JsonNode> responseSchemas) {
        public Map<String, JsonNode> requestOrEmpty() {
            return requestSchema == null ? Map.of() : requestSchema;
        }

        public Map<String, JsonNode> responsesOrEmpty() {
            return responseSchemas == null ? Map.of() : responseSchemas;
        }
    }

    public ParsedSystemModel parse(
            String parserName, String groupId, Collection<SpecificationSource> sources, Consumer<String> onWarning) {
        return sourceParser.parseUpload(parserName, groupId, sources, onWarning);
    }

    public List<ParsedOperation> readHistoricalWsdlOperations(List<SpecificationSource> sources, WsdlSpecificationParser.Output output) {
        return sourceParser.wsdlParser().parseHistoricalSpecification(toParserSources(sources), output).getOperations();
    }

    public Map<String, List<ParsedOperation>> readWsdlOperationLocators(List<SpecificationSource> sources) {
        return sourceParser.wsdlParser().readStoredOperationLocators(toParserSources(sources));
    }

    public Schemas resolve(Operation operation) {
        SystemModel model = operation.getSystemModel();
        if (!needsSource(operation, model)) {
            return resolveSchemas(operation, model, null, null);
        }
        OperationLookup lookup = new OperationLookup(readOperations(model, operation, true), model.protocol());
        ParsedOperation match = lookup.match(operation, sourceParser.graphqlParser());
        return resolveSchemas(operation, model, match, match == null ? historicalGraphqlFields(model) : null);
    }

    public Map<String, Schemas> resolveAll(SystemModel model) {
        List<Operation> operations = model.getOperations();
        if (operations.isEmpty()) {
            return Map.of();
        }
        List<ParsedOperation> parsed;
        try {
            parsed = readOperations(model, operations.getFirst(), false);
        } catch (SpecificationImportException exception) {
            if (model.protocol() != OperationProtocol.HTTP) {
                throw exception;
            }
            return resolveSelectedHttpOperations(model);
        }
        return resolveOperations(model, parsed);
    }

    private Map<String, Schemas> resolveSelectedHttpOperations(SystemModel model) {
        List<SwaggerSpecificationParser.OperationLocation> locations = model.getOperations().stream()
                .filter(operation -> operation.getPath() != null && operation.getMethod() != null)
                .map(operation -> new SwaggerSpecificationParser.OperationLocation(operation.getPath(), operation.getMethod()))
                .toList();
        if (locations.isEmpty()) {
            throw operationNotMatchedFailure(model, model.getOperations().getFirst().getId());
        }
        try {
            return resolveOperations(model, sourceParser.parseSelected(model, locations));
        } catch (SpecificationParserException e) {
            Map<String, Schemas> schemas = new HashMap<>();
            for (Operation operation : model.getOperations()) {
                schemas.put(operation.getId(), resolve(operation));
            }
            return schemas;
        }
    }

    private Map<String, Schemas> resolveOperations(SystemModel model, List<ParsedOperation> parsed) {
        OperationLookup lookup = new OperationLookup(parsed, model.protocol());
        GraphqlSpecificationParser.HistoricalFields fields = null;
        Map<String, Schemas> schemas = new HashMap<>();
        for (Operation operation : model.getOperations()) {
            ParsedOperation match = lookup.match(operation, sourceParser.graphqlParser());
            if (match == null && fields == null) {
                fields = historicalGraphqlFields(model);
            }
            schemas.put(operation.getId(), resolveSchemas(operation, model, match, fields));
        }
        return schemas;
    }

    private boolean needsSource(Operation operation, SystemModel model) {
        return model != null && (model.isApi()
                || operation.getRequestSchema() == null || operation.getResponseSchemas() == null);
    }

    private List<ParsedOperation> readOperations(SystemModel model, Operation operation, boolean singleOperation) {
        List<SpecificationSource> sources = model.getSpecificationSources();
        if (!model.isApi() && sources.isEmpty()) {
            return List.of();
        }
        OperationProtocol protocol = model.protocol();
        if (!model.isApi() && (protocol == null || protocol == OperationProtocol.METAMODEL)) {
            return List.of();
        }
        try {
            return sourceParser.parseStored(protocol, sources, singleOperation ? operation : null);
        } catch (SpecificationImportException e) {
            if (model.isApi()) {
                throw sourceFailure(model, operation.getId(), e);
            }
            return List.of();
        }
    }

    private Schemas resolveSchemas(
            Operation operation, SystemModel model, ParsedOperation match, GraphqlSpecificationParser.HistoricalFields fields) {
        boolean api = model != null && model.isApi();
        Map<String, JsonNode> request = api ? null : operation.getRequestSchema();
        Map<String, JsonNode> responses = api ? null : operation.getResponseSchemas();
        JsonNode specification = operation.getSpecification();
        if (request != null && responses != null) {
            return new Schemas(specification, request, responses);
        }
        if (match == null && api) {
            if (matchesHistoricalGraphqlOperation(operation, fields)) {
                return new Schemas(specification, request, responses);
            }
            throw operationNotMatchedFailure(model, operation.getId());
        }
        if (needsDerivedSpecification(model, specification)) {
            specification = match.getSpecification();
        }
        if (match != null) {
            request = request == null ? match.getRequestSchema() : request;
            responses = responses == null ? match.getResponseSchemas() : responses;
        }
        // GraphQL exposes the field SDL and omits absent body schemas in operation details.
        if (model != null && model.protocol() == OperationProtocol.GRAPHQL) {
            return new Schemas(specification, request, responses);
        }
        return new Schemas(specification, request == null ? Map.of() : request, responses == null ? Map.of() : responses);
    }

    public boolean needsDerivedSpecification(SystemModel model, JsonNode specification) {
        if (model == null || !model.isApi()) {
            return false;
        }
        if (specification == null || specification.isNull()) {
            return true;
        }
        OperationProtocol protocol = model.protocol();
        return protocol == OperationProtocol.HTTP || isMetadataStub(model, specification);
    }

    public boolean isMetadataStub(SystemModel model, JsonNode specification) {
        if (model == null || !model.isApi() || specification == null || specification.isNull()) {
            return false;
        }
        OperationProtocol protocol = model.protocol();
        if (protocol == null) {
            return false;
        }
        return switch (protocol) {
            case HTTP -> hasOnlyFields(specification, "summary", "deprecated");
            case GRPC -> !specification.has("requestBody");
            case KAFKA -> !specification.has("topic");
            case AMQP -> hasOnlyFields(specification, "summary");
            default -> false;
        };
    }

    private static boolean hasOnlyFields(JsonNode node, String... allowedFields) {
        if (!node.isObject() || node.isEmpty()) {
            return false;
        }
        Set<String> allowed = java.util.Set.of(allowedFields);
        Iterator<String> names = node.propertyNames().iterator();
        while (names.hasNext()) {
            if (!allowed.contains(names.next())) {
                return false;
            }
        }
        return true;
    }

    private static boolean matchesHistoricalGraphqlOperation(Operation operation, GraphqlSpecificationParser.HistoricalFields fields) {
        // Older imports saved fields from conventionally named types even when the schema used other roots.
        String sdl = fields == null ? null : OperationLookup.savedGraphqlField(operation);
        return sdl != null && fields.test(operation.getMethod(), operation.getName(), sdl);
    }

    private GraphqlSpecificationParser.HistoricalFields historicalGraphqlFields(SystemModel model) {
        if (model.isApi() && model.protocol() == OperationProtocol.GRAPHQL
                && !model.getSpecificationSources().isEmpty()
                && sourceParser.graphqlParser() != null) {
            return sourceParser.graphqlParser().historicalFields(toParserSources(model.getSpecificationSources()));
        }
        return null;
    }

    private SpecificationImportException sourceFailure(SystemModel model, String operationId, SpecificationImportException cause) {
        String sourceNames = formatSourceNames(model);
        return new SpecificationImportException(
                "Cannot read source files [" + sourceNames + "] for operation '" + operationId + "'. "
                        + cause.getMessage(),
                (Throwable) cause);
    }

    private OperationNotMatchedException operationNotMatchedFailure(SystemModel model, String operationId) {
        String sourceNames = formatSourceNames(model);
        return new OperationNotMatchedException(
                operationId,
                sourceNames,
                "Cannot read source files [" + sourceNames + "] for operation '" + operationId
                        + "'. The source has no matching operation");
    }

    private static String formatSourceNames(SystemModel model) {
        String sourceNames = model.getSpecificationSources().stream()
                .map(source -> StringUtils.defaultIfBlank(source.getArchiveFilePath(), source.getName()))
                .collect(Collectors.joining(", "));
        return sourceNames.isEmpty() ? "<missing>" : sourceNames;
    }

    public static final class OperationNotMatchedException extends SpecificationImportException {
        private final String operationId;
        private final String sourceNames;

        public OperationNotMatchedException(String operationId, String sourceNames, String message) {
            super(message);
            this.operationId = operationId;
            this.sourceNames = sourceNames;
        }

        public String getOperationId() {
            return operationId;
        }

        public String getSourceNames() {
            return sourceNames;
        }
    }
}
