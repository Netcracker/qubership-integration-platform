package org.qubership.integration.platform.runtime.catalog.service.extractor;

import com.fasterxml.jackson.databind.JsonNode;
import org.apache.commons.lang3.StringUtils;
import org.qubership.integration.platform.io.model.exportimport.system.ServiceDocument;
import org.qubership.integration.platform.parsers.Parser;
import org.qubership.integration.platform.parsers.SpecificationParser;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.impl.AsyncapiSpecificationParser;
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

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class OperationSchemaExtractor {

    private static final String BINDING = "binding";
    private static final String BINDING_NAMESPACE = "bindingNamespace";
    private static final String PROTOCOL = "protocol";

    private enum ParseMode { UPLOAD, STORED, HISTORICAL_WSDL }

    private final Map<String, SpecificationParser> parsers = new HashMap<>();

    public OperationSchemaExtractor(List<SpecificationParser> registeredParsers) {
        for (SpecificationParser parser : registeredParsers) {
            Parser registration = parser.getClass().getAnnotation(Parser.class);
            if (registration != null) {
                parsers.put(registration.value(), parser);
            }
        }
    }

    public record Schemas(JsonNode specification, Map<String, JsonNode> requestSchema, Map<String, JsonNode> responseSchemas) {
        public Schemas {
            requestSchema = requestSchema == null ? Map.of() : requestSchema;
            responseSchemas = responseSchemas == null ? Map.of() : responseSchemas;
        }
    }

    public ParsedSystemModel parse(
            String parserName, String groupId, Collection<SpecificationSource> sources, Consumer<String> onWarning) {
        return parse(parserName, groupId, sources, onWarning, ParseMode.UPLOAD, null, null);
    }

    private ParsedSystemModel parse(
            String parserName, String groupId, Collection<SpecificationSource> sources,
            Consumer<String> onWarning, ParseMode mode, Operation operation, OperationProtocol protocol) {
        SpecificationParser parser = parsers.get(parserName);
        if (parser == null) {
            throw new SpecificationImportException("No specification parser is registered for protocol '" + parserName + "'");
        }
        var parserSources = toParserSources(sources);
        try {
            if (parser instanceof SwaggerSpecificationParser swagger) {
                if (operation != null && operation.getPath() != null && operation.getMethod() != null) {
                    return swagger.parseOperation(parserSources, operation.getPath(), operation.getMethod(), onWarning);
                }
                return mode == ParseMode.UPLOAD ? swagger.parseUploadedSpecification(parserSources, onWarning)
                        : swagger.parseStoredSpecification(parserSources);
            }
            if (parser instanceof WsdlSpecificationParser wsdl) {
                if (mode == ParseMode.HISTORICAL_WSDL) {
                    return wsdl.parseHistoricalSpecification(parserSources);
                }
                return wsdl.parseStoredSpecification(parserSources);
            }
            if (parser instanceof AsyncapiSpecificationParser async) {
                return async.parseSpecification(parserSources, protocol == null ? null : protocol.getValue());
            }
            if (parser instanceof GraphqlSpecificationParser graphql) {
                return graphql.parseStoredSpecification(parserSources);
            }
            return parser.parseSpecification(groupId, parserSources, onWarning);
        } catch (SpecificationParserException e) {
            String message = e.getCause() instanceof SpecificationParserException detail ? detail.getMessage() : e.getMessage();
            throw new SpecificationImportException(message, e);
        }
    }

    public ParsedSystemModel parse(OperationProtocol protocol, List<SpecificationSource> sources) {
        return parse(protocol.getType(), null, sources, ignored -> { }, ParseMode.UPLOAD, null, protocol);
    }

    public List<ParsedOperation> readHistoricalWsdlOperations(List<SpecificationSource> sources) {
        return parse(OperationProtocol.SOAP.getType(), null, sources, ignored -> { }, ParseMode.HISTORICAL_WSDL, null, null).getOperations();
    }

    public Schemas resolve(Operation operation) {
        SystemModel model = operation.getSystemModel();
        List<ParsedOperation> parsed = needsSource(operation, model) ? readOperations(model, operation, true) : List.of();
        return resolveWithParsedOperations(operation, model, new OperationLookup(parsed));
    }

    public Map<String, Schemas> resolveAll(SystemModel model) {
        List<ParsedOperation> parsed;
        try {
            parsed = model.getOperations().stream()
                    .filter(operation -> needsSource(operation, model))
                    .findFirst()
                    .map(operation -> readOperations(model, operation, false))
                    .orElseGet(List::of);
        } catch (SpecificationImportException exception) {
            if (model.protocol() != OperationProtocol.HTTP) {
                throw exception;
            }
            return resolveSelectedHttpOperations(model);
        }
        OperationLookup lookup = new OperationLookup(parsed, historicalGraphqlFields(model));
        return resolveOperations(model, operation -> resolveWithParsedOperations(operation, model, lookup));
    }

    private Map<String, Schemas> resolveSelectedHttpOperations(SystemModel model) {
        List<Operation> needed = model.getOperations().stream()
                .filter(operation -> needsSource(operation, model))
                .toList();
        if (needed.isEmpty()) {
            return resolveOperations(model, operation -> resolveWithParsedOperations(operation, model, new OperationLookup(List.of())));
        }
        List<SwaggerSpecificationParser.OperationLocation> locations = needed.stream()
                .filter(operation -> operation.getPath() != null && operation.getMethod() != null)
                .map(operation -> new SwaggerSpecificationParser.OperationLocation(operation.getPath(), operation.getMethod()))
                .toList();
        if (locations.isEmpty()) {
            return resolveOperations(model, operation -> resolveWithParsedOperations(operation, model, new OperationLookup(List.of())));
        }
        SpecificationParser parser = parsers.get(OperationProtocol.HTTP.getType());
        if (!(parser instanceof SwaggerSpecificationParser swagger)) {
            throw new SpecificationImportException(
                    "No specification parser is registered for protocol '" + OperationProtocol.HTTP.getType() + "'");
        }
        try {
            List<ParsedOperation> parsed = swagger.parseOperations(
                            toParserSources(model.getSpecificationSources()), locations, ignored -> { })
                    .getOperations();
            OperationLookup lookup = new OperationLookup(parsed);
            return resolveOperations(model, operation -> resolveWithParsedOperations(operation, model, lookup));
        } catch (SpecificationParserException e) {
            if (model.isApi()) {
                return resolveOperations(model, this::resolve);
            }
            return resolveOperations(model, operation -> resolveWithParsedOperations(operation, model, new OperationLookup(List.of())));
        }
    }

    private static Map<String, Schemas> resolveOperations(SystemModel model, Function<Operation, Schemas> resolve) {
        Map<String, Schemas> schemas = new HashMap<>();
        for (Operation operation : model.getOperations()) {
            schemas.put(operation.getId(), resolve.apply(operation));
        }
        return schemas;
    }

    private static List<org.qubership.integration.platform.parsers.SpecificationSource> toParserSources(
            Collection<SpecificationSource> sources) {
        return sources.stream()
                .map(source -> new org.qubership.integration.platform.parsers.SpecificationSource(
                        source.getName(), source.getSource(), source.isMainSource()))
                .toList();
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
            if (sources.isEmpty() || protocol == null) {
                throw new SpecificationImportException("The API must have a source file and a protocol");
            }
            for (SpecificationSource source : sources) {
                if (protocol != OperationProtocol.HTTP && protocol != OperationProtocol.SOAP && source.getSource() == null) {
                    String path = StringUtils.defaultIfBlank(source.getArchiveFilePath(), source.getName());
                    throw new SpecificationImportException("Missing source file '" + path + "'");
                }
            }
            return parse(protocol.getType(), null, sources, ignored -> { }, ParseMode.STORED,
                    singleOperation ? operation : null, protocol).getOperations();
        } catch (SpecificationImportException e) {
            if (model.isApi()) {
                throw sourceFailure(model, operation.getId(), e);
            }
            return List.of();
        }
    }

    private Schemas resolveWithParsedOperations(
            Operation operation, SystemModel model, OperationLookup parsed) {
        boolean api = model != null && model.isApi();
        Map<String, JsonNode> request = api ? null : operation.getRequestSchema();
        Map<String, JsonNode> responses = api ? null : operation.getResponseSchemas();
        JsonNode specification = operation.getSpecification();
        if (request != null && responses != null) {
            return new Schemas(specification, request, responses);
        }
        ParsedOperation match = match(operation, parsed);
        if (match == null && api) {
            if (matchesHistoricalGraphqlOperation(operation, model, parsed.historicalFields())) {
                return new Schemas(specification, request, responses);
            }
            throw operationNotMatchedFailure(model, operation.getId());
        }
        if (needsDerivedSpecification(model, specification)) {
            specification = match.getSpecification();
        }
        return new Schemas(specification, request != null || match == null ? request : match.getRequestSchema(),
                responses != null || match == null ? responses : match.getResponseSchemas());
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
        var allowed = java.util.Set.of(allowedFields);
        var names = node.fieldNames();
        while (names.hasNext()) {
            if (!allowed.contains(names.next())) {
                return false;
            }
        }
        return true;
    }

    private boolean matchesHistoricalGraphqlOperation(
            Operation operation, SystemModel model, GraphqlSpecificationParser.HistoricalFields fields) {
        // Older imports saved fields from conventionally named types even when the schema used other roots.
        if (model.protocol() != OperationProtocol.GRAPHQL) {
            return false;
        }
        String sdl = savedGraphqlField(operation);
        if (sdl == null) {
            return false;
        }
        var index = fields != null ? fields : historicalGraphqlFields(model);
        return index != null && index.test(operation.getMethod(), operation.getName(), sdl);
    }

    private GraphqlSpecificationParser.HistoricalFields historicalGraphqlFields(SystemModel model) {
        if (model.isApi() && model.protocol() == OperationProtocol.GRAPHQL
                && !model.getSpecificationSources().isEmpty()
                && parsers.get(OperationProtocol.GRAPHQL.getType()) instanceof GraphqlSpecificationParser parser) {
            return parser.historicalFields(toParserSources(model.getSpecificationSources()));
        }
        return null;
    }

    private static String savedGraphqlField(Operation operation) {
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

    private record OperationLookup(
            List<ParsedOperation> operations,
            Map<OperationKey, List<ParsedOperation>> byKey,
            Map<OperationKey, Map<String, List<ParsedOperation>>> byKeyAndName,
            Map<String, ParsedOperation> byWireName,
            GraphqlSpecificationParser.HistoricalFields historicalFields
    ) {
        OperationLookup(List<ParsedOperation> operations) {
            this(operations, null);
        }

        OperationLookup(List<ParsedOperation> operations, GraphqlSpecificationParser.HistoricalFields historicalFields) {
            this(
                    operations,
                    new HashMap<>(),
                    new HashMap<>(),
                    new HashMap<>(),
                    historicalFields);
            for (ParsedOperation operation : operations) {
                OperationKey key = new OperationKey(operation.getPath(), operation.getMethod());
                byKey.computeIfAbsent(key, ignored -> new ArrayList<>()).add(operation);
                byKeyAndName.computeIfAbsent(key, ignored -> new HashMap<>())
                        .computeIfAbsent(operation.getName(), ignored -> new ArrayList<>())
                        .add(operation);
                String wireName = ServiceDocument.protobufOperationName(operation.getSpecification());
                if (wireName != null) {
                    byWireName.putIfAbsent(wireName, operation);
                }
            }
        }

        List<ParsedOperation> candidates(String path, String method) {
            return byKey.getOrDefault(new OperationKey(path, method), List.of());
        }

        List<ParsedOperation> candidates(String path, String method, String name) {
            return byKeyAndName.getOrDefault(new OperationKey(path, method), Map.of())
                    .getOrDefault(name, List.of());
        }
    }

    private ParsedOperation match(Operation operation, OperationLookup parsed) {
        if (parsed.operations().isEmpty()) {
            return null;
        }
        List<ParsedOperation> candidates = parsed.candidates(operation.getPath(), operation.getMethod());
        OperationProtocol protocol = operation.getSystemModel().protocol();
        if (protocol == OperationProtocol.GRPC) {
            return matchProtobuf(operation, parsed, candidates);
        }
        if (protocol == OperationProtocol.SOAP && hasWsdlBinding(operation.getSpecification())) {
            return matchSoap(operation, parsed.candidates(operation.getPath(), operation.getMethod(), operation.getName()));
        }
        if (candidates.size() == 1) {
            return candidates.getFirst();
        }
        if (candidates.isEmpty() && protocol == OperationProtocol.GRAPHQL) {
            return matchGraphql(operation, parsed);
        }
        List<ParsedOperation> namedCandidates = parsed.candidates(
                operation.getPath(), operation.getMethod(), operation.getName());
        return namedCandidates.isEmpty() ? null : namedCandidates.getFirst();
    }

    private static boolean hasWsdlBinding(JsonNode specification) {
        return specification != null && specification.hasNonNull(BINDING);
    }

    private static ParsedOperation matchSoap(Operation operation, List<ParsedOperation> candidates) {
        JsonNode specification = operation.getSpecification();
        return candidates.stream()
                .filter(candidate -> candidate.getSpecification() != null
                        && specification.path(BINDING).equals(candidate.getSpecification().path(BINDING))
                        && (!specification.hasNonNull(BINDING_NAMESPACE)
                                || specification.path(BINDING_NAMESPACE).equals(candidate.getSpecification().path(BINDING_NAMESPACE)))
                        && (!specification.hasNonNull(PROTOCOL)
                                || specification.path(PROTOCOL).equals(candidate.getSpecification().path(PROTOCOL))))
                .findFirst().orElse(null);
    }

    private ParsedOperation matchGraphql(Operation operation, OperationLookup parsed) {
        String path = operation.getPath();
        String sdl = StringUtils.defaultIfEmpty(savedGraphqlField(operation),
                Objects.equals(path, operation.getName()) ? null : path);
        GraphqlSpecificationParser graphql = parsers.get(OperationProtocol.GRAPHQL.getType()) instanceof GraphqlSpecificationParser parser
                ? parser : null;
        return parsed.operations().stream()
                .filter(candidate -> StringUtils.equalsIgnoreCase(candidate.getMethod(), operation.getMethod()))
                .filter(candidate -> Objects.equals(candidate.getName(), operation.getName()))
                .filter(candidate -> sdl == null || graphql != null && graphql.sameField(sdl, candidate.getPath()))
                .findFirst().orElse(null);
    }

    private static ParsedOperation matchProtobuf(Operation operation, OperationLookup parsed, List<ParsedOperation> candidates) {
        String wireOperation = operation.getSystemModel().isApi() ? ServiceDocument.protobufOperationName(operation.getSpecification()) : null;
        if (wireOperation != null) {
            return parsed.byWireName().get(wireOperation);
        }
        boolean historicalPath = candidates.isEmpty() && StringUtils.startsWith(operation.getPath(), "null.");
        List<ParsedOperation> matches = historicalPath
                ? parsed.candidates(operation.getPath().substring("null.".length()), operation.getMethod()) : candidates;
        return matches.stream()
                .filter(candidate -> Objects.equals(candidate.getMethod(), operation.getMethod()))
                .filter(candidate -> !historicalPath || Objects.equals(candidate.getName(), operation.getName()))
                .findFirst().orElse(null);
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
