package org.qubership.integration.platform.io.readers.migrations.system;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.swagger.v3.core.util.Json;
import org.qubership.integration.platform.chain.model.ImportSpecificationSource;
import org.qubership.integration.platform.io.readers.system.ApiOwnershipException;
import org.qubership.integration.platform.parsers.SpecificationSource;
import org.qubership.integration.platform.parsers.configuration.SpecificationParserConfiguration;
import org.qubership.integration.platform.parsers.impl.SwaggerSpecificationParser;
import org.qubership.integration.platform.parsers.impl.WsdlSpecificationParser;
import org.qubership.integration.platform.parsers.model.ParsedOperation;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

import static org.qubership.integration.platform.io.model.exportimport.system.ServiceDocument.SPECIFICATION_TYPE;

final class LegacyApiOperations {
    private static final String SPECIFICATION = "specification";
    private final SpecificationParserConfiguration parsers = new SpecificationParserConfiguration();
    private final ObjectMapper mapper = new ObjectMapper();
    private final WsdlSpecificationParser wsdl;

    LegacyApiOperations(WsdlSpecificationParser wsdl) {
        this.wsdl = wsdl;
    }

    void restore(ObjectNode content, String protocol, List<ImportSpecificationSource> sources) {
        JsonNode operations = content.path("operations");
        if (operations.isEmpty()) {
            return;
        }
        String type = content.path(SPECIFICATION_TYPE).asText();
        if ("graphql".equals(type)) {
            for (JsonNode node : operations) {
                ObjectNode operation = (ObjectNode) node;
                if (!operation.hasNonNull("path")) {
                    throw new ApiOwnershipException("Cannot restore GraphQL field for operation " + operation.path("id").asText());
                }
                operation.withObjectProperty(SPECIFICATION).set("operation", operation.get("path"));
                operation.remove(List.of("type", "sdl", "operationType"));
            }
            return;
        }
        List<SpecificationSource> files = sources.stream()
                .map(source -> new SpecificationSource(source.getName(), source.getSource(), source.isMainSource()))
                .toList();
        List<ParsedOperation> parsed = switch (type) {
            case "openapi" -> parsers.librarySwaggerSpecificationParser(Json.mapper()).parseOperations(files,
                    operations.valueStream().map(op -> new SwaggerSpecificationParser.OperationLocation(
                            op.path("path").asText(), op.path("method").asText())).toList(), ignored -> { }).getOperations();
            case "wsdl" -> wsdl.parseStoredSpecification(files).getOperations();
            case "asyncapi" -> parsers.libraryAsyncapiSpecificationParser(mapper).parseSpecification(files, protocol).getOperations();
            case "protobuf" -> parsers.protobufSpecificationParser(mapper).parseSpecification(null, files, ignored -> { }).getOperations();
            default -> throw new IllegalArgumentException("Unknown API specification type " + type);
        };
        Map<Key, List<ParsedOperation>> index = parsed.stream().collect(Collectors.groupingBy(op ->
                new Key(op.getPath(), op.getMethod(), "wsdl".equals(type) ? op.getName() : null)));
        for (JsonNode node : operations) {
            ObjectNode operation = (ObjectNode) node;
            Key key = new Key(operation.path("path").asText(), operation.path("method").asText(),
                    "wsdl".equals(type) ? operation.path("name").asText() : null);
            List<ParsedOperation> matches = index.getOrDefault(key, List.of());
            ParsedOperation match = "wsdl".equals(type)
                    ? WsdlSpecificationParser.findUniqueBinding(matches, operation.path(SPECIFICATION))
                    : matches.size() == 1 ? matches.getFirst() : null;
            if (match == null) {
                throw new ApiOwnershipException("Cannot restore schemas for operation " + operation.path("id").asText()
                        + ". Check the operation and its source files.");
            }
            if (match.getSpecification() instanceof ObjectNode specification) {
                ObjectNode restored = specification.deepCopy();
                if (operation.get(SPECIFICATION) instanceof ObjectNode saved) {
                    restored.setAll(saved);
                }
                if ("openapi".equals(type)) {
                    SwaggerSpecificationParser.alignComponentReferences(restored, specification);
                }
                operation.set(SPECIFICATION, restored);
            }
            operation.set("requestSchema", mapper.valueToTree(match.getRequestSchema() == null ? Map.of() : match.getRequestSchema()));
            operation.set("responseSchemas", mapper.valueToTree(match.getResponseSchemas() == null ? Map.of() : match.getResponseSchemas()));
            operation.remove(List.of("type", "channel", "summary", "isDeprecated", "service", "package", "javaPackage",
                    "rpcMethod", "binding", "bindingNamespace", "protocol"));
        }
    }

    private record Key(String path, String method, String name) {
        Key {
            method = method.toUpperCase(Locale.ROOT);
        }
    }
}
