package org.qubership.integration.platform.runtime.catalog.service.extractor;

import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mapstruct.factory.Mappers;
import org.qubership.integration.platform.parsers.model.ParsedOperation;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.SpecificationImportException;
import org.qubership.integration.platform.runtime.catalog.model.system.OperationProtocol;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.Operation;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationSource;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SystemModel;
import org.qubership.integration.platform.runtime.catalog.rest.v1.dto.OperationInfoDTO;
import org.qubership.integration.platform.runtime.catalog.rest.v1.mapper.OperationMapper;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.ProtocolExtractionService;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OperationSchemaExtractorParityTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final JsonSchemaFactory SCHEMAS = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V7);
    private static final Comparator<JsonNode> JSON_VALUES = (left, right) ->
            left.isNumber() && right.isNumber()
                    ? left.decimalValue().compareTo(right.decimalValue())
                    : left.toString().compareTo(right.toString());
    private final OperationMapper operationMapper = Mappers.getMapper(OperationMapper.class);
    private final OperationSchemaExtractor extractor = ExtractorTestParsers.extractor();
    private final ProtocolExtractionService protocolDetector = new ProtocolExtractionService(JSON, new YAMLMapper());

    @ParameterizedTest(name = "{0}")
    @MethodSource("examples")
    void sourceProducesTheExpectedOperationAndSchemas(Path example) throws IOException {
        JsonNode expected = JSON.readTree(example.toFile());
        List<Path> entries;
        try (Stream<Path> paths = Files.walk(example.getParent())) {
            entries = paths.filter(Files::isRegularFile).sorted().toList();
        }
        int expectedOperationCount = Math.toIntExact(entries.stream().filter(OperationSchemaExtractorParityTest::isExpectation).count());
        List<MultipartFile> files = new ArrayList<>();
        List<SpecificationSource> sources = new ArrayList<>();
        for (Path input : entries.stream().filter(path -> !isExpectation(path)
                && !path.getFileName().toString().endsWith(".saved.json")).toList()) {
            String name = example.getParent().relativize(input).toString().replace('\\', '/');
            files.add(new MockMultipartFile("files", name, null, Files.readAllBytes(input)));
            sources.add(SpecificationSource.builder()
                    .name(name)
                    .isMainSource(name.startsWith("source.input."))
                    .source(Files.readString(input))
                    .build());
        }

        OperationProtocol protocol = protocolDetector.getOperationProtocol(files);
        String name = expected.get("operationId").asText();
        String method = expected.get("method").asText();
        List<ParsedOperation> parsedOperations = extractor.parse(protocol.getType(), "group", sources, ignored -> { }).getOperations();
        assertThat(parsedOperations).extracting(ParsedOperation::getName)
                .as("Operations in %s", example.getParent().getFileName())
                .hasSize(expectedOperationCount);
        List<ParsedOperation> matches = parsedOperations.stream()
                .filter(operation -> method.equals(operation.getMethod()))
                .filter(operation -> name.equals(operation.getName())
                        || protocol == OperationProtocol.GRPC && name.equals(operation.getMethod()))
                .filter(operation -> !expected.path("typed").hasNonNull("bindingNamespace")
                        || expected.path("typed").path("bindingNamespace").equals(operation.getSpecification().path("bindingNamespace")))
                .toList();
        assertThat(matches).as("Operation described by %s", example.getFileName()).hasSize(1);
        ParsedOperation parsed = matches.getFirst();
        assertThat(parsed.getPath()).isEqualTo(expected.get("path").asText());

        SystemModel model = OperationSchemaExtractorTest.model(true, protocol);
        sources.forEach(model::addProvidedSpecificationSource);
        Operation operation = Operation.builder().id("operation-123").name(name)
                .path(parsed.getPath()).method(parsed.getMethod()).build();
        if (expected.path("typed").hasNonNull("bindingNamespace")) {
            operation.setSpecification(parsed.getSpecification());
        }
        model.addProvidedOperation(operation);
        OperationInfoDTO info = operationMapper.toOperationInfoDTO(operation, extractor.resolve(operation));

        assertThat(info.getId()).isEqualTo("operation-123");
        if (expected.has("specification")) {
            assertJsonEquals(parsed.getSpecification(), expected.get("specification"));
            assertJsonEquals(info.getSpecification(), expected.get("specification"));
        }
        if (expected.has("parameterNames")) {
            List<String> expectedNames = expected.path("parameterNames").valueStream().map(JsonNode::asText).toList();
            assertThat(parsed.getSpecification().path("parameters").valueStream().map(parameter -> parameter.path("name").asText()))
                    .containsExactlyInAnyOrderElementsOf(expectedNames);
            assertThat(info.getSpecification().path("parameters").valueStream().map(parameter -> parameter.path("name").asText()))
                    .containsExactlyInAnyOrderElementsOf(expectedNames);
        }
        if (expected.has("parameters")) {
            assertJsonEquals(sortedParameters(parsed.getSpecification()), sortedParameters(expected));
            assertJsonEquals(sortedParameters(info.getSpecification()), sortedParameters(expected));
        }
        if (expected.has("schemaExamples")) {
            assertSchemaExamples(info, expected.get("schemaExamples"));
        }
        if (expected.has("responseSchemaExamples")) {
            assertSchemaExamples(info, expected.get("responseSchemaExamples"));
        }
        if (!expected.has("schemaExamples") || expected.has("requestSchema")) {
            assertJsonEquals(JSON.valueToTree(info.getRequestSchema()), schema(expected.get("requestSchema")));
        }
        if (!expected.has("schemaExamples") || expected.has("responseSchemas")) {
            assertJsonEquals(JSON.valueToTree(info.getResponseSchemas()), schema(expected.get("responseSchemas")));
        }

        if (protocol == OperationProtocol.GRPC && expected.path("typed").path("javaPackage").asText().isEmpty()) {
            operation.setPath("null." + parsed.getPath());
            assertJsonEquals(JSON.valueToTree(extractor.resolve(operation).requestSchema()), schema(expected.get("requestSchema")));
        }

        if (protocol == OperationProtocol.SOAP && !expected.path("typed").hasNonNull("bindingNamespace")) {
            model.setApi(false);
            OperationInfoDTO historicalInfo = operationMapper.toOperationInfoDTO(operation, extractor.resolve(operation));
            assertThat(historicalInfo.getSpecification()).isNull();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void historicalGraphqlReadsTheSavedField(boolean sdlPath) throws Exception {
        Path fixture = corpus().resolve("graphql-historical");
        JsonNode saved = JSON.readTree(fixture.resolve("operations.saved.json").toFile());
        SystemModel model = OperationSchemaExtractorTest.model(true, OperationProtocol.GRAPHQL);
        SpecificationSource source = SpecificationSource.builder().name("schema.graphql").isMainSource(true)
                .source(Files.readString(fixture.resolve("source.input.graphql"))).build();
        model.addProvidedSpecificationSource(source);

        for (JsonNode entry : saved.path("operations")) {
            String name = entry.get("name").asText();
            JsonNode specification = entry.get("specification");
            Operation operation = Operation.builder().id(name).name(name).method(entry.get("method").asText())
                    .path(sdlPath ? specification.get("operation").asText() : entry.get("path").asText())
                    .specification(specification).build();
            model.addProvidedOperation(operation);
            assertThat(extractor.resolve(operation)).isEqualTo(
                    new OperationSchemaExtractor.Schemas(specification, null, null));
        }

        source.setSource(saved.get("replacementSource").asText());
        for (Operation operation : model.getOperations()) {
            assertThatThrownBy(() -> extractor.resolve(operation))
                    .isInstanceOf(SpecificationImportException.class)
                    .hasMessageContaining("schema.graphql")
                    .hasMessageContaining("operation '" + operation.getId() + "'")
                    .hasMessageContaining("The source has no matching operation");
        }
    }

    private static void assertSchemaExamples(OperationInfoDTO info, JsonNode examples) throws IOException {
        com.fasterxml.jackson.databind.ObjectMapper validatorMapper = new com.fasterxml.jackson.databind.ObjectMapper();
        String mediaType = examples.get("mediaType").asText();
        JsonNode schema = examples.has("responseStatus")
                ? info.getResponseSchemas().get(examples.get("responseStatus").asText()).get(mediaType)
                : info.getRequestSchema().get(mediaType);
        JsonSchema validator = SCHEMAS.getSchema(URI.create("https://example.test/schema.json"),
                validatorMapper.readTree(schema.toString()));
        for (JsonNode sample : examples.get("accepted")) {
            assertThat(validator.validate(validatorMapper.readTree(sample.toString()))).as("Expected schema to accept %s", sample).isEmpty();
        }
        for (JsonNode sample : examples.get("rejected")) {
            assertThat(validator.validate(validatorMapper.readTree(sample.toString()))).as("Expected schema to reject %s", sample).isNotEmpty();
        }
    }

    private static void assertJsonEquals(JsonNode actual, JsonNode expected) {
        assertThat(actual.equals(JSON_VALUES, expected))
                .as("Expected %s but found %s", expected, actual)
                .isTrue();
    }

    private static JsonNode sortedParameters(JsonNode specification) {
        return JSON.valueToTree(specification.path("parameters").valueStream()
                .sorted(Comparator.comparing((JsonNode parameter) -> parameter.path("in").asText())
                        .thenComparing(parameter -> parameter.path("name").asText()))
                .toList());
    }

    private static JsonNode schema(JsonNode expected) {
        return expected == null ? JSON.createObjectNode() : expected;
    }

    private static List<Path> examples() throws Exception {
        try (Stream<Path> files = Files.walk(corpus())) {
            return files.filter(OperationSchemaExtractorParityTest::isExpectation).sorted().toList();
        }
    }

    private static Path corpus() throws Exception {
        return Path.of(OperationSchemaExtractorParityTest.class.getResource("/conformance").toURI());
    }

    private static boolean isExpectation(Path path) {
        return path.getFileName().toString().endsWith(".expected.json");
    }
}
