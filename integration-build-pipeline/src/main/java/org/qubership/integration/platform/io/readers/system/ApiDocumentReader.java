package org.qubership.integration.platform.io.readers.system;

import org.apache.commons.lang3.StringUtils;
import org.qubership.integration.platform.chain.impl.ImportSpecificationSourceImpl;
import org.qubership.integration.platform.chain.model.ImportSpecificationSource;
import org.qubership.integration.platform.codegen.graphql.configuration.GraphQLCodegenConfiguration;
import org.qubership.integration.platform.io.model.exportimport.system.ServiceDocument;
import org.qubership.integration.platform.io.model.exportimport.system.SpecificationSourceDto;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.SpecificationSource;
import org.qubership.integration.platform.parsers.configuration.SaxParserFactoryConfiguration;
import org.qubership.integration.platform.parsers.impl.GraphqlSpecificationParser;
import org.qubership.integration.platform.parsers.impl.ProtobufSpecificationParser;
import org.qubership.integration.platform.parsers.impl.ProtobufSpecificationParser.SourceMetadata;
import org.qubership.integration.platform.parsers.impl.WsdlSpecificationParser;
import org.qubership.integration.platform.parsers.impl.WsdlSpecificationParser.MissingWsdlDependencyException;
import org.qubership.integration.platform.parsers.model.ParsedOperation;
import org.qubership.integration.platform.parsers.resolvers.wsdl.WsdlVersionParser;
import org.xml.sax.SAXException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParserFactory;

import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.ARCHIVE_RESOURCES_PREFIX;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.CONTENT;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.ID;
import static org.qubership.integration.platform.io.model.exportimport.system.ServiceDocument.*;

public final class ApiDocumentReader {
    private static final String OPERATIONS = "operations";
    private final WsdlSpecificationParser wsdlParser;
    private final GraphqlSpecificationParser graphqlParser;

    public ApiDocumentReader(WsdlSpecificationParser wsdlParser) {
        this(new GraphqlSpecificationParser(GraphQLCodegenConfiguration.graphqlParser(),
                GraphQLCodegenConfiguration.graphqlOperationParserOptions(), new ObjectMapper()), wsdlParser);
    }

    ApiDocumentReader(GraphqlSpecificationParser graphqlParser, WsdlSpecificationParser wsdlParser) {
        this.graphqlParser = graphqlParser;
        this.wsdlParser = wsdlParser;
    }

    public static WsdlSpecificationParser defaultWsdlParser() {
        try {
            SAXParserFactory factory = SaxParserFactoryConfiguration.createWsdlVersionSaxParserFactory();
            return new WsdlSpecificationParser(new WsdlVersionParser(factory));
        } catch (ParserConfigurationException | SAXException e) {
            throw new IllegalStateException("Cannot configure the WSDL version parser", e);
        }
    }

    public List<ImportSpecificationSource> readApi(
            ObjectNode version, String serviceProtocol, Function<String, String> readSource) {
        ServiceDocumentValidator.validateApiContentFields(version.path(CONTENT), version.path(ID).asText());
        return readValidatedApi(version, serviceProtocol, readSource);
    }

    List<ImportSpecificationSource> readValidatedApi(
            ObjectNode version, String serviceProtocol, Function<String, String> readSource) {
        ObjectNode content = content(version);
        String id = version.path(ID).asText();
        List<SpecificationSourceDto> sources = new ArrayList<>();
        int index = 0;
        for (JsonNode resource : content.path(SPECIFICATIONS)) {
            String path = resource.path("filePath").stringValue(null);
            if (StringUtils.isBlank(path)) {
                throw new IllegalArgumentException("Missing filePath in API " + id);
            }
            String archivePath = path.replace('\\', '/');
            sources.add(SpecificationSourceDto.builder()
                    .id(resource.path(ID).asText(id + "-source-" + index))
                    .name(archivePath.startsWith(ARCHIVE_RESOURCES_PREFIX)
                            ? archivePath.substring(ARCHIVE_RESOURCES_PREFIX.length()) : archivePath)
                    .sourceHash(resource.path("sourceHash").stringValue(null))
                    .fileName(path)
                    .mainSource(resource.path("isRoot").asBoolean(false))
                    .build());
            index++;
        }
        stripCommonSourceDirectory(sources);
        List<ImportSpecificationSource> apiSources = sources.stream().map(SystemImportModelMapper::toModel).toList();
        List<SpecificationSource> parserSources = new ArrayList<>();
        for (ImportSpecificationSource source : apiSources) {
            String text = readSource.apply(source.getFileName());
            ((ImportSpecificationSourceImpl) source).setSource(text);
            parserSources.add(new SpecificationSource(source.getName(), text, source.isMainSource()));
        }
        String type = content.path(SPECIFICATION_TYPE).stringValue(null);
        JsonNode operations = content.path(OPERATIONS);
        boolean needsRoot = "protobuf".equals(type) && apiSources.stream().noneMatch(ImportSpecificationSource::isMainSource);
        SourceMetadata metadata = needsRoot || "protobuf".equals(type) && !operations.isEmpty()
                ? ProtobufSpecificationParser.readSourceMetadata(parserSources) : SourceMetadata.EMPTY;
        if (needsRoot) {
            String root = metadata.root();
            apiSources.stream().filter(source -> source.getName().equals(root))
                    .forEach(source -> ((ImportSpecificationSourceImpl) source).setMainSource(true));
        }
        if ("asyncapi".equals(type)) {
            ServiceDocumentValidator.validateAsyncApi(id, serviceProtocol, operations, parserSources);
        }
        if ("wsdl".equals(type) || "graphql".equals(type)) {
            validateOperationNames(id, type, operations);
        }
        for (JsonNode operation : operations) {
            ServiceDocument.readApiOperation((ObjectNode) operation, type, metadata.packages());
        }
        if ("wsdl".equals(type)) {
            validateWsdlLocators(id, operations, parserSources);
        } else if ("graphql".equals(type)) {
            deriveGraphqlPaths(operations, parserSources);
        }
        return apiSources;
    }

    private void deriveGraphqlPaths(JsonNode operations, List<SpecificationSource> parserSources) {
        List<ObjectNode> missingPaths = new ArrayList<>();
        for (JsonNode operation : operations) {
            if (operation instanceof ObjectNode object && StringUtils.isBlank(operation.path("path").stringValue(null))) {
                missingPaths.add(object);
            }
        }
        if (missingPaths.isEmpty()) {
            return;
        }
        Map<GraphqlOperationKey, String> paths = new HashMap<>();
        try {
            graphqlParser.parseStoredSpecification(parserSources).getOperations().forEach(operation ->
                    paths.put(new GraphqlOperationKey(operation.getMethod(), operation.getName()), operation.getPath()));
        } catch (SpecificationParserException e) {
            // Report source failures when the operation is read.
            return;
        }
        for (ObjectNode operation : missingPaths) {
            String path = paths.get(new GraphqlOperationKey(operation.path("method").stringValue(null), operation.path("name").stringValue(null)));
            if (path != null) {
                operation.put("path", path);
            }
        }
    }

    private record GraphqlOperationKey(String method, String name) { }

    private static void validateOperationNames(String id, String type, JsonNode operations) {
        for (JsonNode operation : operations) {
            if (StringUtils.isBlank(operation.path("name").stringValue(null))) {
                throw new ApiOwnershipException(
                        "API " + id + " " + ServiceDocumentValidator.rootFormat(type) + " operation " + operation.path(ID).asText()
                                + " must define a non-blank name.");
            }
        }
    }

    private void validateWsdlLocators(String id, JsonNode operations, List<SpecificationSource> sources) {
        if (operations.isEmpty() || sources.stream().anyMatch(source -> source.getSource() == null)) {
            return;
        }
        Map<String, List<ParsedOperation>> locators;
        try {
            locators = wsdlParser.readStoredOperationLocators(sources);
        } catch (SpecificationParserException e) {
            for (Throwable cause = e; cause != null; cause = cause.getCause()) {
                if (cause instanceof MissingWsdlDependencyException) {
                    return;
                }
            }
            throw new ApiOwnershipException("Cannot read WSDL sources for API \"" + id + "\". " + e.getMessage(), e);
        }
        for (JsonNode operation : operations) {
            if (WsdlSpecificationParser.findUniqueBinding(
                    locators.getOrDefault(operation.path("name").asText(), List.of()), operation.path("specification")) == null) {
                throw new ApiOwnershipException("Operation " + operation.path(ID).asText()
                        + " in API \"" + id + "\" has no unique match in the WSDL sources. "
                        + "Check the operation name, binding, binding namespace, and protocol against the WSDL, then retry.");
            }
        }
    }

    private static void stripCommonSourceDirectory(List<SpecificationSourceDto> sources) {
        if (sources.isEmpty()) {
            return;
        }
        String first = sources.getFirst().getName();
        int separator = first.indexOf('/');
        if (separator >= 0 && first.startsWith("source-")) {
            String directory = first.substring(0, separator + 1);
            if (sources.stream().allMatch(source -> source.getName().startsWith(directory))) {
                sources.forEach(source -> source.setName(source.getName().substring(directory.length())));
            }
        }
    }
}
