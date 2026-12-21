package org.qubership.integration.platform.runtime.catalog.service.exportimport;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.SpecificationImportException;
import org.qubership.integration.platform.runtime.catalog.model.system.OperationProtocol;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ProtocolExtractionServiceV3Test {

    private ProtocolExtractionService service;

    @BeforeEach
    void setUp() {
        ObjectMapper objectMapper = new ObjectMapper();
        YAMLMapper yamlMapper = new YAMLMapper();
        service = new ProtocolExtractionService(objectMapper, yamlMapper);
    }

    @ParameterizedTest
    @ValueSource(strings = {"orders.yaml", "customers.yaml"})
    void identifiesTheDefinitionAndServersInATransportConflict(String name) {
        String text = """
                asyncapi: 2.6.0
                info: { title: Orders, version: '1.0' }
                servers:
                  ordersKafka: { url: kafka.example.com, protocol: kafka }
                  refundsAmqp: { url: amqp.example.com, protocol: amqp }
                channels:
                  orders: { servers: [ordersKafka], publish: { operationId: createOrder } }
                  refunds: { servers: [refundsAmqp], subscribe: { operationId: receiveRefund } }
                """;
        MockMultipartFile source = new MockMultipartFile("spec", name, null, text.getBytes(StandardCharsets.UTF_8));
        MockMultipartFile companion = new MockMultipartFile("spec", "payload.yaml", null, "type: string".getBytes(StandardCharsets.UTF_8));
        SpecificationImportException error = assertThrows(SpecificationImportException.class, () -> service.getOperationProtocol(List.of(source, companion)));

        assertEquals("AsyncAPI definition \"" + name + "\" uses conflicting transport protocols on servers "
                + "\"ordersKafka\" (KAFKA), \"refundsAmqp\" (AMQP). Use one transport protocol per API or split the specification.",
                error.getMessage());
    }

    @Test
    void getProtocolFromV3YamlWithServers() throws IOException {
        byte[] content = readResourceBytes("asyncapi/v3/kafka-v3-simple.yaml");
        MockMultipartFile file = new MockMultipartFile("spec", "spec.yaml", null, content);
        Collection<MultipartFile> files = Collections.singletonList(file);

        OperationProtocol protocol = service.getOperationProtocol(files);

        assertNotNull(protocol);
        assertEquals(OperationProtocol.KAFKA, protocol);
    }

    @Test
    void getProtocolFromV3AmqpYaml() throws IOException {
        byte[] content = readResourceBytes("asyncapi/v3/amqp-v3-simple.yaml");
        MockMultipartFile file = new MockMultipartFile("spec", "spec.yaml", null, content);
        Collection<MultipartFile> files = Collections.singletonList(file);

        OperationProtocol protocol = service.getOperationProtocol(files);

        assertNotNull(protocol);
        assertEquals(OperationProtocol.AMQP, protocol);
    }

    @Test
    void getProtocolFromV3JsonWithXProtocol() throws IOException {
        byte[] content = readResourceBytes("asyncapi/v3/kafka-v3-no-servers.json");
        MockMultipartFile file = new MockMultipartFile("spec", "spec.json", null, content);
        Collection<MultipartFile> files = Collections.singletonList(file);

        OperationProtocol protocol = service.getOperationProtocol(files);

        assertNotNull(protocol);
        assertEquals(OperationProtocol.KAFKA, protocol);
    }

    @Test
    void getProtocolFromV2YamlStillWorks() {
        String v2Content = """
                asyncapi: 2.6.0
                info:
                  title: Test
                  version: 1.0.0
                servers:
                  production:
                    url: kafka.example.com:9092
                    protocol: kafka
                channels:
                  test/topic:
                    publish:
                      operationId: testOp
                """;
        MockMultipartFile file = new MockMultipartFile("spec", "spec.yaml", null,
                v2Content.getBytes(StandardCharsets.UTF_8));
        Collection<MultipartFile> files = Collections.singletonList(file);

        OperationProtocol protocol = service.getOperationProtocol(files);

        assertNotNull(protocol);
        assertEquals(OperationProtocol.KAFKA, protocol);
    }

    @Test
    void getProtocolFromAsyncSpecWithServersButNoProtocol() {
        // servers exist but have no "protocol" field → protocols.isEmpty() branch
        String yaml = """
                asyncapi: 2.6.0
                info:
                  title: Test
                  version: 1.0.0
                  x-protocol: kafka
                servers:
                  production:
                    url: kafka:9092
                channels:
                  test/topic:
                    publish:
                      operationId: testOp
                """;
        MockMultipartFile file = new MockMultipartFile("spec", "spec.yaml", null,
                yaml.getBytes(StandardCharsets.UTF_8));
        Collection<MultipartFile> files = Collections.singletonList(file);

        OperationProtocol protocol = service.getOperationProtocol(files);

        // Falls through to x-protocol since servers have no protocol field
        assertNotNull(protocol);
        assertEquals(OperationProtocol.KAFKA, protocol);
    }

    @Test
    void getProtocolFromAsyncSpecWithNoServersAndNoInfo() {
        // No servers, no info → returns null
        String yaml = """
                asyncapi: 2.6.0
                channels:
                  test/topic:
                    publish:
                      operationId: testOp
                """;
        MockMultipartFile file = new MockMultipartFile("spec", "spec.yaml", null,
                yaml.getBytes(StandardCharsets.UTF_8));
        Collection<MultipartFile> files = Collections.singletonList(file);

        OperationProtocol protocol = service.getOperationProtocol(files);

        assertNull(protocol);
    }

    @Test
    void rejectsIncompatibleAsyncProtocolsInSingleUpload() throws IOException {
        MockMultipartFile kafka = new MockMultipartFile(
                "spec", "kafka.yaml", null, readResourceBytes("asyncapi/v3/kafka-v3-simple.yaml"));
        MockMultipartFile amqp = new MockMultipartFile(
                "spec", "amqp.yaml", null, readResourceBytes("asyncapi/v3/amqp-v3-simple.yaml"));

        List<MultipartFile> files = List.of(kafka, amqp);
        SpecificationImportException error = assertThrows(
                SpecificationImportException.class,
                () -> service.getOperationProtocol(files));

        assertTrue(error.getMessage().contains("kafka"));
        assertTrue(error.getMessage().contains("amqp"));
    }

    @Test
    void rejectsMixedAsyncAndGraphqlFilesInSingleUpload() throws IOException {
        MockMultipartFile kafka = new MockMultipartFile(
                "spec", "kafka.yaml", null, readResourceBytes("asyncapi/v3/kafka-v3-simple.yaml"));
        MockMultipartFile graphql = new MockMultipartFile(
                "spec", "schema.graphql", null, "type Query { ping: String }".getBytes(StandardCharsets.UTF_8));

        List<MultipartFile> files = List.of(kafka, graphql);
        SpecificationImportException error = assertThrows(
                SpecificationImportException.class,
                () -> service.getOperationProtocol(files));

        assertTrue(error.getMessage().contains("kafka"));
        assertTrue(error.getMessage().contains("graphql"));
    }

    @Test
    void allowsMultiFileOpenApiWithCompanionSchema() {
        MockMultipartFile openapi = new MockMultipartFile(
                "spec", "openapi.yaml", null,
                "openapi: 3.1.0\ninfo:\n  title: Orders\n  version: 1.0.0\npaths: {}\n".getBytes(StandardCharsets.UTF_8));
        MockMultipartFile companion = new MockMultipartFile(
                "spec", "order.yaml", null,
                "type: object\nproperties:\n  id:\n    type: string\n".getBytes(StandardCharsets.UTF_8));

        assertEquals(OperationProtocol.HTTP, service.getOperationProtocol(List.of(openapi, companion)));
    }

    @Test
    void prefersSupportedApiExtensionDiagnosticOverUnrelatedReadmeInEitherOrder() {
        MockMultipartFile readme = new MockMultipartFile(
                "spec", "README.md", null, "# Billing API\n".getBytes(StandardCharsets.UTF_8));
        MockMultipartFile brokenYaml = new MockMultipartFile(
                "spec", "payments.yaml", null, "openapi: [\n".getBytes(StandardCharsets.UTF_8));

        for (List<MultipartFile> files : List.<List<MultipartFile>>of(List.of(readme, brokenYaml), List.of(brokenYaml, readme))) {
            SpecificationImportException error = assertThrows(
                    SpecificationImportException.class,
                    () -> service.getOperationProtocol(files));
            assertEquals("Cannot read the API protocol from 'payments.yaml'. Correct the document syntax and retry.",
                    error.getMessage());
        }
    }

    @Test
    void rejectsMixedOpenApiAndWsdlUploadWithFormatsAndFilenames() {
        MockMultipartFile openapi = new MockMultipartFile(
                "spec", "orders.yaml", null,
                "openapi: 3.1.0\ninfo:\n  title: Orders\n  version: 1.0.0\npaths: {}\n".getBytes(StandardCharsets.UTF_8));
        MockMultipartFile wsdl = new MockMultipartFile(
                "spec", "payments.wsdl", null,
                "<definitions/>".getBytes(StandardCharsets.UTF_8));

        SpecificationImportException error = assertThrows(
                SpecificationImportException.class,
                () -> service.getOperationProtocol(List.of(openapi, wsdl)));

        assertEquals("The upload contains an OpenAPI definition in orders.yaml and a WSDL definition in payments.wsdl. "
                + "Upload each definition and its dependencies separately.", error.getMessage());
    }

    @Test
    void acceptsAnXsdBesideAnOpenApiDefinition() {
        MockMultipartFile openapi = new MockMultipartFile("spec", "orders.yaml", null,
                "openapi: 3.1.0\ninfo: { title: Orders, version: '1' }\npaths: {}\n".getBytes(StandardCharsets.UTF_8));
        MockMultipartFile xsd = new MockMultipartFile("spec", "order.xsd", null,
                "<schema xmlns=\"http://www.w3.org/2001/XMLSchema\"/>".getBytes(StandardCharsets.UTF_8));

        assertEquals(OperationProtocol.HTTP, service.getOperationProtocol(List.of(openapi, xsd)));
        assertEquals(OperationProtocol.HTTP, service.getOperationProtocol(List.of(xsd, openapi)));
    }

    @Test
    void rejectsMixedOpenApiAndAsyncApiAndGraphqlAndProtobufWithProperArticles() throws IOException {
        MockMultipartFile openapi = new MockMultipartFile(
                "spec", "orders.yaml", null,
                "openapi: 3.1.0\ninfo:\n  title: Orders\n  version: 1.0.0\npaths: {}\n".getBytes(StandardCharsets.UTF_8));
        MockMultipartFile kafka = new MockMultipartFile(
                "spec", "events.yaml", null, readResourceBytes("asyncapi/v3/kafka-v3-simple.yaml"));

        SpecificationImportException openApiAndKafka = assertThrows(
                SpecificationImportException.class,
                () -> service.getOperationProtocol(List.of(openapi, kafka)));
        assertEquals("The upload contains an OpenAPI definition in orders.yaml and a Kafka AsyncAPI definition in events.yaml. "
                + "Upload each definition and its dependencies separately.", openApiAndKafka.getMessage());

        MockMultipartFile graphql = new MockMultipartFile(
                "spec", "schema.graphql", null, "type Query { ping: String }".getBytes(StandardCharsets.UTF_8));
        MockMultipartFile proto = new MockMultipartFile(
                "spec", "orders.proto", null, "syntax = \"proto3\";".getBytes(StandardCharsets.UTF_8));

        SpecificationImportException graphqlAndProto = assertThrows(
                SpecificationImportException.class,
                () -> service.getOperationProtocol(List.of(graphql, proto)));
        assertEquals("The upload contains a GraphQL definition in schema.graphql and a Protobuf definition in orders.proto. "
                + "Upload each definition and its dependencies separately.", graphqlAndProto.getMessage());
    }

    @Test
    void allowsWsdlWithCompanionXsd() {
        MockMultipartFile wsdl = new MockMultipartFile(
                "spec", "payments.wsdl", null, "<definitions/>".getBytes(StandardCharsets.UTF_8));
        MockMultipartFile xsd = new MockMultipartFile(
                "spec", "types.xsd", null, "<schema/>".getBytes(StandardCharsets.UTF_8));

        assertEquals(OperationProtocol.SOAP, service.getOperationProtocol(List.of(wsdl, xsd)));
    }

    @Test
    void selectsChannelReferencedAmqpServerOverUnusedKafkaServer() {
        String yaml = """
                asyncapi: 3.0.0
                info:
                  title: Orders
                  version: 1.0.0
                servers:
                  unusedKafka:
                    host: kafka:9092
                    protocol: kafka
                  ordersBroker:
                    host: rabbitmq:5672
                    protocol: amqp
                channels:
                  orders:
                    address: orders.queue
                    servers:
                      - $ref: '#/servers/ordersBroker'
                operations:
                  sendOrder:
                    action: send
                    channel:
                      $ref: '#/channels/orders'
                """;
        MockMultipartFile file = new MockMultipartFile("spec", "orders.yaml", null,
                yaml.getBytes(StandardCharsets.UTF_8));

        assertEquals(OperationProtocol.AMQP, service.getOperationProtocol(List.of(file)));
    }

    @Test
    void selectsFirstServerForUnrestrictedMixedAsyncApiServers() {
        String yaml = """
                asyncapi: 3.0.0
                info:
                  title: Mixed
                  version: 1.0.0
                servers:
                  kafkaBroker:
                    host: kafka:9092
                    protocol: kafka
                  amqpBroker:
                    host: rabbitmq:5672
                    protocol: amqp
                channels:
                  orders:
                    address: orders.queue
                operations:
                  sendOrder:
                    action: send
                    channel:
                      $ref: '#/channels/orders'
                """;
        MockMultipartFile file = new MockMultipartFile("spec", "mixed.yaml", null,
                yaml.getBytes(StandardCharsets.UTF_8));

        assertEquals(OperationProtocol.KAFKA, service.getOperationProtocol(List.of(file)));
    }

    @Test
    void detectsAmqpForPlainAndTlsServersIndependentOfOrder() {
        String tlsFirst = """
                asyncapi: 3.0.0
                info:
                  title: Orders
                  version: 1.0.0
                servers:
                  tls:
                    host: amqps.example.test:5671
                    protocol: amqps
                  plain:
                    host: amqp.example.test:5672
                    protocol: amqp
                channels:
                  orders:
                    address: orders.queue
                operations:
                  sendOrder:
                    action: send
                    channel:
                      $ref: '#/channels/orders'
                """;
        MockMultipartFile file = new MockMultipartFile("spec", "tls.yaml", null,
                tlsFirst.getBytes(StandardCharsets.UTF_8));

        assertEquals(OperationProtocol.AMQP, service.getOperationProtocol(List.of(file)));
    }

    @Test
    void rejectsAsyncApiWithConflictingReplyChannelTransport() {
        String yaml = """
                asyncapi: 3.0.0
                info:
                  title: Orders
                  version: 1.0.0
                servers:
                  amqpBroker:
                    host: rabbitmq:5672
                    protocol: amqp
                  kafkaBroker:
                    host: kafka:9092
                    protocol: kafka
                channels:
                  req:
                    address: orders.req
                    servers:
                      - $ref: '#/servers/amqpBroker'
                  rep:
                    address: orders.rep
                    servers:
                      - $ref: '#/servers/kafkaBroker'
                operations:
                  requestOrder:
                    action: send
                    channel:
                      $ref: '#/channels/req'
                    reply:
                      channel:
                        $ref: '#/channels/rep'
                """;
        MockMultipartFile file = new MockMultipartFile("spec", "reply.yaml", null,
                yaml.getBytes(StandardCharsets.UTF_8));

        SpecificationImportException error = assertThrows(
                SpecificationImportException.class,
                () -> service.getOperationProtocol(List.of(file)));
        assertTrue(error.getMessage().contains("amqp"));
        assertTrue(error.getMessage().contains("kafka"));
    }

    @Test
    void detectsGraphqlForLowercaseAndUppercaseGqlFiles() {
        MockMultipartFile lower = new MockMultipartFile(
                "spec", "orders.gql", null, "type Query { find: String }".getBytes(StandardCharsets.UTF_8));
        MockMultipartFile upper = new MockMultipartFile(
                "spec", "orders.GQL", null, "type Query { find: String }".getBytes(StandardCharsets.UTF_8));

        assertEquals(OperationProtocol.GRAPHQL, service.getOperationProtocol(List.of(lower)));
        assertEquals(OperationProtocol.GRAPHQL, service.getOperationProtocol(List.of(upper)));
    }

    private byte[] readResourceBytes(String path) throws IOException {
        try (InputStream is = getClass().getClassLoader().getResourceAsStream(path)) {
            assertNotNull(is, "Resource not found: " + path);
            return is.readAllBytes();
        }
    }
}
