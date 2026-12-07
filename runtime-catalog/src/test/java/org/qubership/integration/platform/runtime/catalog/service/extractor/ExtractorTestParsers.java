package org.qubership.integration.platform.runtime.catalog.service.extractor;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import graphql.parser.Parser;
import graphql.parser.ParserOptions;
import org.qubership.integration.platform.parsers.asyncapi.AsyncApiV3Normalizer;
import org.qubership.integration.platform.parsers.impl.AsyncapiSpecificationParser;
import org.qubership.integration.platform.parsers.impl.GraphqlSpecificationParser;
import org.qubership.integration.platform.parsers.impl.OpenApiMapperResolver;
import org.qubership.integration.platform.parsers.impl.ProtobufSpecificationParser;
import org.qubership.integration.platform.parsers.impl.SwaggerSpecificationParser;
import org.qubership.integration.platform.parsers.impl.WsdlSpecificationParser;
import org.qubership.integration.platform.parsers.resolvers.SwaggerSchemaResolver;
import org.qubership.integration.platform.parsers.resolvers.async.AsyncApiSchemaResolver;
import org.qubership.integration.platform.parsers.resolvers.async.AsyncApiSpecificationResolver;
import org.qubership.integration.platform.parsers.resolvers.async.impl.AMQPSpecificationResolver;
import org.qubership.integration.platform.parsers.resolvers.async.impl.KafkaSpecificationResolver;
import org.qubership.integration.platform.parsers.resolvers.wsdl.WsdlVersionParser;
import org.qubership.integration.platform.parsers.schemas.SchemaProcessor;
import org.qubership.integration.platform.parsers.schemas.impl.ArraySchemaProcessor;
import org.qubership.integration.platform.parsers.schemas.impl.DefaultSchemaProcessor;
import org.qubership.integration.platform.parsers.schemas.impl.FileSchemaProcessor;
import org.qubership.integration.platform.parsers.schemas.impl.ObjectSchemaProcessor;
import org.qubership.integration.platform.parsers.schemas.impl.StringSchemaProcessor;
import org.qubership.integration.platform.parsers.schemas.impl.UUIDSchemaProcessor;

import java.util.List;
import java.util.stream.Stream;
import javax.xml.parsers.SAXParserFactory;

final class ExtractorTestParsers {

    private static final int GRAPHQL_MAX_TOKENS = 1_000_000;

    private ExtractorTestParsers() {
    }

    static OperationSchemaExtractor extractor() {
        return new OperationSchemaExtractor(List.of(swaggerParser(), asyncapiParser(), graphqlParser(), protobufParser(),
                new WsdlSpecificationParser(new WsdlVersionParser(SAXParserFactory.newDefaultInstance()))));
    }

    private static SwaggerSpecificationParser swaggerParser() {
        ObjectMapper mapper = new ObjectMapper();
        // The parser resolves a processor per schema class and has no fallback of its own, so the fixture
        // registers the same set the Spring context does.
        List<SchemaProcessor> leafProcessors = List.of(
                new DefaultSchemaProcessor(mapper),
                new ObjectSchemaProcessor(mapper),
                new StringSchemaProcessor(mapper),
                new UUIDSchemaProcessor(mapper),
                new FileSchemaProcessor(mapper));
        List<SchemaProcessor> processors = Stream.concat(
                leafProcessors.stream(),
                Stream.of(new ArraySchemaProcessor(leafProcessors, mapper))).toList();
        return new SwaggerSpecificationParser(new SwaggerSchemaResolver(), processors, new OpenApiMapperResolver());
    }

    private static AsyncapiSpecificationParser asyncapiParser() {
        ObjectMapper jsonMapper = new ObjectMapper();
        YAMLMapper yamlMapper = YAMLMapper.builder().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();
        List<AsyncApiSpecificationResolver> resolvers = List.of(
                new AMQPSpecificationResolver(new AsyncApiSchemaResolver()),
                new KafkaSpecificationResolver(new AsyncApiSchemaResolver()));
        return new AsyncapiSpecificationParser(
                new AsyncApiV3Normalizer(jsonMapper), jsonMapper, yamlMapper, resolvers);
    }

    private static GraphqlSpecificationParser graphqlParser() {
        ParserOptions operationParserOptions = ParserOptions.getDefaultOperationParserOptions()
                .transform(builder -> builder.maxTokens(GRAPHQL_MAX_TOKENS));
        return new GraphqlSpecificationParser(new Parser(), operationParserOptions, new ObjectMapper());
    }

    private static ProtobufSpecificationParser protobufParser() {
        return new ProtobufSpecificationParser(new ObjectMapper());
    }
}
