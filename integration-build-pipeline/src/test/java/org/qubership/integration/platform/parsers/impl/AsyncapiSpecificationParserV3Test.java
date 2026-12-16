package org.qubership.integration.platform.parsers.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.SpecificationSource;
import org.qubership.integration.platform.parsers.asyncapi.AsyncApiV3Normalizer;
import org.qubership.integration.platform.parsers.model.ParsedEnvironment;
import org.qubership.integration.platform.parsers.model.ParsedOperation;
import org.qubership.integration.platform.parsers.model.ParsedSystemModel;
import org.qubership.integration.platform.parsers.model.asyncapi.AsyncapiSpecification;
import org.qubership.integration.platform.parsers.model.asyncapi.Channel;
import org.qubership.integration.platform.parsers.model.asyncapi.Info;
import org.qubership.integration.platform.parsers.model.asyncapi.OperationObject;
import org.qubership.integration.platform.parsers.model.asyncapi.Server;
import org.qubership.integration.platform.parsers.resolvers.async.AsyncApiSchemaResolver;
import org.qubership.integration.platform.parsers.resolvers.async.AsyncApiSpecificationResolver;
import org.qubership.integration.platform.parsers.resolvers.async.impl.AMQPSpecificationResolver;
import org.qubership.integration.platform.parsers.resolvers.async.impl.KafkaSpecificationResolver;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AsyncapiSpecificationParserV3Test {

    private AsyncapiSpecificationParser parser;

    @BeforeEach
    void setUp() {
        ObjectMapper jsonMapper = new ObjectMapper();
        YAMLMapper yamlMapper = new YAMLMapper();
        AsyncApiV3Normalizer normalizer = new AsyncApiV3Normalizer(jsonMapper);
        parser = new AsyncapiSpecificationParser(
                normalizer, jsonMapper, yamlMapper, Collections.emptyList());
    }

    @ParameterizedTest
    @ValueSource(strings = {"#/channels/", "#/components/channels/"})
    void resolvesReusableReplyChannels(String prefix) {
        AsyncapiSpecificationParser kafka = parserWith(new KafkaSpecificationResolver(new AsyncApiSchemaResolver()));
        SpecificationSource source = new SpecificationSource("orders.yaml", """
                asyncapi: '3.0.0'
                info: { title: Orders, version: '1.0' }
                servers: { main: { host: 'orders.example.test:9092', protocol: kafka } }
                channels:
                  orders: { address: orders.created }
                  confirmations: { $ref: '#/components/channels/confirmations' }
                operations:
                  sendOrder:
                    action: send
                    channel: { $ref: '#/channels/orders' }
                    reply: { $ref: '#/components/replies/orderReply' }
                components:
                  replies:
                    orderReply:
                      channel: { $ref: '%sconfirmations' }
                      messages: [{ $ref: '%sconfirmations/messages/confirmed' }]
                  channels:
                    confirmations:
                      address: orders.confirmed
                      messages:
                        confirmed: { payload: { type: integer, minimum: 3 } }
                """.formatted(prefix, prefix), true);

        ParsedSystemModel model = kafka.parseSpecification(List.of(source), "kafka");
        ParsedOperation reply = model.getOperations().stream().filter(op -> "sendOrderReply".equals(op.getName())).findFirst().orElseThrow();

        assertEquals("orders.confirmed", reply.getPath());
        assertEquals("orders.confirmed", reply.getSpecification().path("topic").asText());
        assertEquals(3, reply.getResponseSchemas().get("payload").path("minimum").asInt());
    }

    @Test
    void readV3YamlSpec() throws Exception {
        String data = readResource("asyncapi/v3/kafka-v3-simple.yaml");
        AsyncapiSpecification spec = parser.read(data);

        assertNotNull(spec.getChannels());
        assertTrue(spec.getChannels().containsKey("user/signedup"));
        assertNotNull(spec.getChannels().get("user/signedup").getPublish());
    }

    @ParameterizedTest
    @ValueSource(strings = {"kafka", "amqp"})
    void readsAddressFromAnAliasedServer(String protocol) throws Exception {
        AsyncapiSpecification spec = parser.read("""
                asyncapi: 3.0.0
                info: { title: Orders, version: '1' }
                servers:
                  production: { $ref: '#/components/servers/broker' }
                components:
                  servers:
                    broker: { host: broker.example.org:9092, pathname: /orders, protocol: %s }
                """.formatted(protocol));
        Server server = spec.getServers().get("production");

        assertEquals(protocol, server.getProtocol());
        assertEquals("broker.example.org:9092/orders", server.getUrl());
    }

    @Test
    void readsAddressFromAnAliasedV2Server() throws Exception {
        AsyncapiSpecification spec = parser.read("""
                asyncapi: 2.6.0
                info: { title: Orders, version: '1' }
                servers:
                  production: { $ref: '#/components/servers/broker' }
                components:
                  servers:
                    broker: { url: 'broker.example.org:9092', protocol: kafka }
                """);
        Server server = spec.getServers().get("production");
        assertEquals("broker.example.org:9092", server.getUrl());
    }

    @Test
    void readsAliasedOperationAndChannelWithAnEscapedKey() throws Exception {
        AsyncapiSpecification spec = parser.read("""
                asyncapi: 3.0.0
                info: { title: Orders, version: '1' }
                channels:
                  orders/eu: { $ref: '#/components/channels/Orders' }
                operations:
                  sendOrder: { $ref: '#/components/operations/Send' }
                components:
                  channels:
                    Orders:
                      address: orders.eu
                      messages:
                        Order: { payload: { type: string, minLength: 3 } }
                  operations:
                    Send:
                      action: send
                      channel: { $ref: '#/channels/orders~1eu' }
                """);
        OperationObject operation = spec.getChannels().get("orders.eu").getPublish();
        assertAll(
                () -> assertEquals("sendOrder", operation.getOperationId()),
                () -> assertEquals(3, operation.getMessage().getPayload().get("minLength")));
    }

    @Test
    void readV3JsonSpec() throws Exception {
        String data = readResource("asyncapi/v3/kafka-v3-no-servers.json");
        AsyncapiSpecification spec = parser.read(data);

        assertNotNull(spec.getChannels());
        assertTrue(spec.getChannels().containsKey("events/all"));
    }

    @Test
    void readV2SpecStillWorks() throws Exception {
        String v2Yaml = """
                asyncapi: 2.6.0
                info:
                  title: Test
                  version: 1.0.0
                channels:
                  test/topic:
                    publish:
                      operationId: testOp
                """;
        AsyncapiSpecification spec = parser.read(v2Yaml);

        assertNotNull(spec.getChannels());
        assertTrue(spec.getChannels().containsKey("test/topic"));
        Channel channel = spec.getChannels().get("test/topic");
        assertNotNull(channel.getPublish());
        assertEquals("testOp", channel.getPublish().getOperationId());
    }

    @Test
    void readV3MultiOperationSpec() throws Exception {
        String data = readResource("asyncapi/v3/kafka-v3-multi-operation.yaml");
        AsyncapiSpecification spec = parser.read(data);

        Channel channel = spec.getChannels().get("user/events");
        assertNotNull(channel);
        assertNotNull(channel.getPublish());
        assertNotNull(channel.getSubscribe());
    }

    @Test
    void readV3RequestReplySpec() throws Exception {
        String data = readResource("asyncapi/v3/kafka-v3-request-reply.yaml");
        AsyncapiSpecification spec = parser.read(data);

        assertTrue(spec.getChannels().containsKey("order/request"));
        assertTrue(spec.getChannels().containsKey("order/reply"));
    }

    @Test
    void resolveSpecificationResolverRejectsNullProtocol() {
        SpecificationParserException ex = assertThrows(SpecificationParserException.class,
                () -> parser.resolveSpecificationResolver(null));
        assertTrue(ex.getMessage().toLowerCase().contains("protocol is not set"));
    }

    @Test
    void resolveSpecificationResolverRejectsUnsupportedProtocol() {
        SpecificationParserException ex = assertThrows(SpecificationParserException.class,
                () -> parser.resolveSpecificationResolver("http"));
        assertTrue(ex.getMessage().contains("'http'"));
        assertTrue(ex.getMessage().toLowerCase().contains("not supported"));
    }

    @Test
    void resolveSpecificationResolverReturnsRegisteredResolver() {
        KafkaSpecificationResolver kafkaResolver = new KafkaSpecificationResolver(null);
        AsyncapiSpecificationParser parserWithResolvers = parserWith(kafkaResolver);

        assertSame(kafkaResolver, parserWithResolvers.resolveSpecificationResolver("kafka"));
    }

    @Test
    void resolveSpecificationResolverErrorListsKnownProtocols() {
        AsyncapiSpecificationParser parserWithResolvers = parserWith(new KafkaSpecificationResolver(null));

        SpecificationParserException ex = assertThrows(SpecificationParserException.class,
                () -> parserWithResolvers.resolveSpecificationResolver("http"));
        assertTrue(ex.getMessage().contains("kafka"));
    }

    @Test
    void toSystemModelMapsServersToEnvironmentsInOrder() {
        AsyncapiSpecificationParser parserWithResolvers = parserWith(new KafkaSpecificationResolver(null));

        Map<String, Server> servers = new LinkedHashMap<>();
        servers.put("production", new Server("kafka.prod:9092", "kafka", null));
        servers.put("staging", new Server("kafka.stage:9092", "kafka", null));
        AsyncapiSpecification spec = specWithServers(servers);

        ParsedSystemModel model = parserWithResolvers.toSystemModel(spec, "kafka");

        List<ParsedEnvironment> environments = model.getEnvironments();
        assertEquals(2, environments.size());
        assertEquals("production", environments.get(0).getName());
        assertEquals("kafka.prod:9092", environments.get(0).getAddress());
        assertEquals("staging", environments.get(1).getName());
        assertEquals("kafka.stage:9092", environments.get(1).getAddress());
    }

    @Test
    void toSystemModelWithoutServersLeavesEnvironmentsEmpty() {
        AsyncapiSpecificationParser parserWithResolvers = parserWith(new KafkaSpecificationResolver(null));

        ParsedSystemModel model = parserWithResolvers.toSystemModel(specWithServers(null), "kafka");

        assertTrue(model.getEnvironments().isEmpty());
    }

    @Test
    void resolveProtocolFollowsChannelReferencedServerRegardlessOfServerOrderOrAlias() throws IOException {
        YAMLMapper yamlMapper = new YAMLMapper();
        String kafkaBeforeAmqp = """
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
        String amqpBeforeKafka = """
                asyncapi: 3.0.0
                info:
                  title: Orders
                  version: 1.0.0
                servers:
                  ordersBroker:
                    host: rabbitmq:5672
                    protocol: amqp
                  unusedKafka:
                    host: kafka:9092
                    protocol: kafka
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

        assertEquals("amqp", AsyncapiSpecificationParser.resolveProtocol(yamlMapper.readTree(kafkaBeforeAmqp)));
        assertEquals("amqp", AsyncapiSpecificationParser.resolveProtocol(yamlMapper.readTree(amqpBeforeKafka)));
    }

    @Test
    void resolveProtocolSelectsFirstServerWhenMixedServersAreUnrestricted() throws IOException {
        YAMLMapper yamlMapper = new YAMLMapper();
        String mixed = """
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

        assertEquals("kafka", AsyncapiSpecificationParser.resolveProtocol(yamlMapper.readTree(mixed)));
    }

    @Test
    void resolveProtocolPrefersDeclaredServersOverInfoXProtocol() throws IOException {
        YAMLMapper yamlMapper = new YAMLMapper();
        String withXProtocol = """
                asyncapi: '2.6.0'
                info:
                  title: Orders
                  version: '1.0'
                  x-protocol: amqp
                servers:
                  first:
                    url: kafka.example.test:9092
                    protocol: kafka
                channels:
                  orders:
                    publish:
                      operationId: sendOrder
                """;
        String withUnsupportedXProtocol = withXProtocol.replace("x-protocol: amqp", "x-protocol: mqtt");
        String withoutServers = """
                asyncapi: '2.6.0'
                info:
                  title: Orders
                  version: '1.0'
                  x-protocol: amqps
                channels:
                  orders:
                    publish:
                      operationId: sendOrder
                """;

        assertEquals("kafka", AsyncapiSpecificationParser.resolveProtocol(yamlMapper.readTree(withXProtocol)));
        assertEquals("kafka", AsyncapiSpecificationParser.resolveProtocol(yamlMapper.readTree(withUnsupportedXProtocol)));
        assertEquals("amqp", AsyncapiSpecificationParser.resolveProtocol(yamlMapper.readTree(withoutServers)));
    }

    @Test
    void resolveProtocolCanonicalizesPlainAndTlsAmqpIndependentOfOrder() throws IOException {
        YAMLMapper yamlMapper = new YAMLMapper();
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
        String plainFirst = """
                asyncapi: 3.0.0
                info:
                  title: Orders
                  version: 1.0.0
                servers:
                  plain:
                    host: amqp.example.test:5672
                    protocol: amqp
                  tls:
                    host: amqps.example.test:5671
                    protocol: amqps
                channels:
                  orders:
                    address: orders.queue
                operations:
                  sendOrder:
                    action: send
                    channel:
                      $ref: '#/channels/orders'
                """;

        assertEquals("amqp", AsyncapiSpecificationParser.resolveProtocol(yamlMapper.readTree(tlsFirst)));
        assertEquals("amqp", AsyncapiSpecificationParser.resolveProtocol(yamlMapper.readTree(plainFirst)));
    }

    @Test
    void resolveProtocolRejectsConflictingReplyChannelTransport() throws IOException {
        YAMLMapper yamlMapper = new YAMLMapper();
        String conflictingReply = """
                asyncapi: 3.0.0
                info:
                  title: Orders
                  version: 1.0.0
                servers:
                  amqpBroker:
                    host: amqp.example.test:5672
                    protocol: amqp
                  kafkaBroker:
                    host: kafka.example.test:9092
                    protocol: kafka
                channels:
                  orderRequests:
                    address: orders.created
                    servers:
                      - $ref: '#/servers/amqpBroker'
                  orderReplies:
                    address: orders.replies
                    servers:
                      - $ref: '#/servers/kafkaBroker'
                operations:
                  requestOrder:
                    action: send
                    channel:
                      $ref: '#/channels/orderRequests'
                    reply:
                      channel:
                        $ref: '#/channels/orderReplies'
                """;

        SpecificationParserException error = assertThrows(
                SpecificationParserException.class,
                () -> AsyncapiSpecificationParser.resolveProtocol(yamlMapper.readTree(conflictingReply)));
        assertTrue(error.getMessage().contains("amqp"));
        assertTrue(error.getMessage().contains("kafka"));

        String matchingReply = conflictingReply.replace("#/servers/kafkaBroker", "#/servers/amqpBroker");
        assertEquals("amqp", AsyncapiSpecificationParser.resolveProtocol(yamlMapper.readTree(matchingReply)));
    }

    @Test
    void parseSpecificationUsesOnlyEligibleServersForEnvironments() {
        AsyncApiSchemaResolver schemaResolver = new AsyncApiSchemaResolver();
        AsyncapiSpecificationParser parser = parserWith(
                new AMQPSpecificationResolver(schemaResolver), new KafkaSpecificationResolver(schemaResolver));
        String amqpRestrictedWithKafkaFirst = """
                asyncapi: 3.0.0
                info:
                  title: Orders
                  version: 1.0.0
                servers:
                  other:
                    host: kafka.example.test:9092
                    protocol: kafka
                  amqpServer:
                    host: amqp.example.test:5672
                    protocol: amqp
                channels:
                  orders:
                    address: orders.created
                    servers:
                      - $ref: '#/servers/amqpServer'
                operations:
                  sendOrder:
                    action: send
                    channel:
                      $ref: '#/channels/orders'
                """;

        ParsedSystemModel model = parser.parseSpecification(
                List.of(new SpecificationSource("orders.yaml", amqpRestrictedWithKafkaFirst, true)), null);

        assertEquals(1, model.getEnvironments().size());
        assertEquals("amqpServer", model.getEnvironments().getFirst().getName());
        assertEquals("amqp.example.test:5672", model.getEnvironments().getFirst().getAddress());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "servers: { monitoring: { host: 'monitoring.example.test:5672', protocol: amqp } }"})
    void selectsTheReferencedComponentBroker(String servers) {
        AsyncapiSpecificationParser parser = parserWith(new KafkaSpecificationResolver(new AsyncApiSchemaResolver()));
        SpecificationSource source = new SpecificationSource("orders.yaml", """
                asyncapi: '3.0.0'
                info: { title: Orders, version: '1.0' }
                %s
                channels:
                  orders: { $ref: '#/components/channels/orders' }
                components:
                  channels:
                    orders: { address: orders.created, servers: [{ $ref: '#/components/servers/broker' }] }
                  servers:
                    broker: { host: 'orders.example.test:9092', protocol: kafka }
                operations:
                  sendOrder: { action: send, channel: { $ref: '#/channels/orders' } }
                """.formatted(servers), true);

        ParsedSystemModel model = parser.parseSpecification(List.of(source), null);

        assertEquals(1, model.getOperations().size());
        assertEquals(1, model.getEnvironments().size());
        assertEquals("orders.example.test:9092", model.getEnvironments().getFirst().getAddress());
    }

    @ParameterizedTest
    @ValueSource(strings = {"%", "%xy"})
    void identifiesAnInvalidServerReference(String suffix) {
        String definition = """
                asyncapi: '3.0.0'
                info: { title: Orders, version: '1.0' }
                servers: { main: { host: 'orders.example.test:9092', protocol: kafka } }
                channels:
                  orders: { address: orders.created, servers: [{ $ref: '#/servers/main%s' }] }
                operations:
                  sendOrder: { action: send, channel: { $ref: '#/channels/orders' } }
                """.formatted(suffix);
        AsyncapiSpecificationParser parser = parserWith(new KafkaSpecificationResolver(new AsyncApiSchemaResolver()));
        SpecificationSource source = new SpecificationSource("orders.yaml", definition, true);
        SpecificationParserException error = assertThrows(SpecificationParserException.class, () -> parser.parseSpecification(List.of(source), null));

        assertTrue(error.getMessage().contains("orders.yaml"));
        assertTrue(error.getMessage().contains("channels.orders.servers[0].$ref"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", ", servers: []"})
    void includesStagingForAnUnrestrictedChannelBesideAProductionOnlyChannel(String serverField) {
        AsyncApiSchemaResolver schemaResolver = new AsyncApiSchemaResolver();
        AsyncapiSpecificationParser parser = parserWith(new AMQPSpecificationResolver(schemaResolver));
        List<SpecificationSource> sources = List.of(new SpecificationSource("orders.yaml", """
                asyncapi: '3.0.0'
                info: { title: Orders, version: '1.0' }
                servers:
                  prod: { host: 'prod.example.test:5672', protocol: amqp }
                  stage: { host: 'stage.example.test:5672', protocol: amqp }
                channels:
                  orders: { address: orders, servers: [{ $ref: '#/servers/prod' }] }
                  refunds: { address: refunds%s }
                operations:
                  sendOrder: { action: send, channel: { $ref: '#/channels/orders' } }
                  sendRefund: { action: send, channel: { $ref: '#/channels/refunds' } }
                """.formatted(serverField), true));

        ParsedSystemModel model = parser.parseSpecification(sources, "amqp");

        assertEquals(2, model.getOperations().size());
        assertEquals(List.of("prod", "stage"), model.getEnvironments().stream().map(ParsedEnvironment::getName).toList());
    }

    @Test
    void publicParserReturnsAllDeclaredServerEnvironments() {
        AsyncApiSchemaResolver schemaResolver = new AsyncApiSchemaResolver();
        AsyncapiSpecificationParser parser = parserWith(new KafkaSpecificationResolver(schemaResolver), new AMQPSpecificationResolver(schemaResolver));
        List<SpecificationSource> sources = List.of(new SpecificationSource("orders.yaml", """
                asyncapi: '2.6.0'
                info: { title: Orders, version: '1.0' }
                servers:
                  kafka: { url: 'kafka.example.test:9092', protocol: kafka }
                  amqp: { url: 'amqp.example.test:5672', protocol: amqp }
                channels:
                  orders:
                    subscribe: { message: { payload: { type: string } } }
                """, true));

        ParsedSystemModel model = parser.parseSpecification("orders", sources, ignored -> { });

        assertEquals(List.of("kafka", "amqp"), model.getEnvironments().stream().map(environment -> environment.getName()).toList());
    }

    private AsyncapiSpecification specWithServers(Map<String, Server> servers) {
        Info info = new Info();
        info.setVersion("1.0.0");
        info.setDescription("test");
        AsyncapiSpecification spec = new AsyncapiSpecification();
        spec.setInfo(info);
        spec.setServers(servers);
        return spec;
    }

    private AsyncapiSpecificationParser parserWith(AsyncApiSpecificationResolver... resolvers) {
        ObjectMapper jsonMapper = new ObjectMapper();
        YAMLMapper yamlMapper = new YAMLMapper();
        AsyncApiV3Normalizer normalizer = new AsyncApiV3Normalizer(jsonMapper);
        return new AsyncapiSpecificationParser(
                normalizer, jsonMapper, yamlMapper, List.of(resolvers));
    }

    private String readResource(String path) throws IOException {
        try (InputStream is = getClass().getClassLoader().getResourceAsStream(path)) {
            assertNotNull(is, "Resource not found: " + path);
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
