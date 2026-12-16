package org.qubership.integration.platform.parsers.impl;

import com.graphql_java_generator.plugin.conf.GenerateCodeCommonConfiguration;
import com.graphql_java_generator.plugin.conf.PluginMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.qubership.integration.platform.chain.model.ImportSpecificationSource;
import org.qubership.integration.platform.chain.model.ImportSystem;
import org.qubership.integration.platform.codegen.graphql.GraphqlCodeDocumentParser;
import org.qubership.integration.platform.codegen.graphql.GraphqlRuntimePojoGenerator;
import org.qubership.integration.platform.codegen.graphql.configuration.GraphQLCodegenConfiguration;
import org.qubership.integration.platform.codegen.model.CodegenSpecificationSource;
import org.qubership.integration.platform.codegen.model.CodegenSystemModel;
import org.qubership.integration.platform.io.model.exportimport.system.OperationProtocol;
import org.qubership.integration.platform.io.readers.migrations.FileMigrationService;
import org.qubership.integration.platform.io.readers.migrations.revert.V101RevertMigration;
import org.qubership.integration.platform.io.readers.migrations.system.ServiceDocuments;
import org.qubership.integration.platform.io.readers.migrations.system.ServiceFormatException;
import org.qubership.integration.platform.io.readers.migrations.system.V103ServiceFileMigration;
import org.qubership.integration.platform.io.readers.migrations.system.V103ServiceFileRevert;
import org.qubership.integration.platform.io.readers.migrations.versions.VersionsGetterService;
import org.qubership.integration.platform.io.readers.system.ApiDocumentReader;
import org.qubership.integration.platform.io.readers.system.IntegrationSystemReader;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.SpecificationSource;
import org.qubership.integration.platform.parsers.model.ParsedOperation;
import org.qubership.integration.platform.parsers.model.ParsedSystemModel;
import org.qubership.integration.platform.parsers.resolvers.SwaggerSchemaResolver;
import org.qubership.integration.platform.parsers.resolvers.wsdl.WsdlVersionParser;
import org.qubership.integration.platform.parsers.schemas.SchemaProcessor;
import org.qubership.integration.platform.parsers.schemas.impl.ArraySchemaProcessor;
import org.qubership.integration.platform.parsers.schemas.impl.DefaultSchemaProcessor;
import org.qubership.integration.platform.parsers.schemas.impl.FileSchemaProcessor;
import org.qubership.integration.platform.parsers.schemas.impl.ObjectSchemaProcessor;
import org.qubership.integration.platform.parsers.schemas.impl.StringSchemaProcessor;
import org.qubership.integration.platform.parsers.schemas.impl.UUIDSchemaProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.xml.parsers.SAXParserFactory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class Round8PipelineRegressionTest {

    private final YAMLMapper yamlMapper = new YAMLMapper();
    private final ObjectMapper jsonMapper = new ObjectMapper();

    @Test
    void revertsGraphqlWithoutSavedSdlFromTheDeclaredQueryRoot() throws Exception {
        ServiceDocuments archive = serviceDocuments("GRAPHQL", "schema.graphql",
                "schema { query: Root } type Root { sendOrder: String }", "query");
        ((ObjectNode) archive.versions().getFirst().at("/content/operations/0")).remove("path");
        ObjectNode legacy = revertApi(archive);
        assertEquals("sendOrder: String", legacy.at("/operations/0/path").asText());
        assertEquals("sendOrder: String", legacy.at("/operations/0/specification/operation").asText());
        assertFalse(legacy.at("/operations/0").has("requestSchema"));
    }

    @Test
    void revertsProtobufWithDifferentJavaAndWirePackages() throws Exception {
        ServiceDocuments archive = serviceDocuments("GRPC", "orders.proto", """
                syntax = "proto3";
                package wire;
                option java_package = "example.orders";
                message Order { string id = 1; }
                service Orders { rpc Send(Order) returns (Order); }
                """, "Send");
        ((ObjectNode) archive.versions().getFirst().at("/content/operations/0"))
                .put("path", "example.orders.Orders").put("name", "Orders.Send");
        ObjectNode legacy = revertApi(archive);
        assertEquals("example.orders.Orders", legacy.at("/operations/0/path").asText());
        assertEquals("Send", legacy.at("/operations/0/method").asText());
        assertTrue(legacy.at("/operations/0/requestSchema/application~1json").isObject());
        assertTrue(legacy.at("/operations/0/responseSchemas/200/application~1json").isObject());
    }

    private ObjectNode revertApi(ServiceDocuments archive) {
        new V103ServiceFileMigration(yamlMapper).migrate(archive);
        FileMigrationService migrations = new FileMigrationService(yamlMapper,
                mock(VersionsGetterService.class), List.of(new V101RevertMigration()));
        return new V103ServiceFileRevert(migrations).revert(archive).versions().getFirst();
    }

    @Test
    void revertsAnApiDocumentWithItsSourceAndResponseSchema() throws Exception {
        ServiceDocuments archive = serviceDocuments("HTTP", "orders.yaml", """
                openapi: 3.0.3
                info: {title: Orders, version: '1'}
                paths:
                  /orders:
                    get:
                      operationId: sendOrder
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema: {type: string}
                """, "GET");
        ((ObjectNode) archive.versions().getFirst().at("/content/operations/0")).put("path", "/orders");
        new V103ServiceFileMigration(yamlMapper).migrate(archive);
        FileMigrationService migrations = new FileMigrationService(yamlMapper,
                mock(VersionsGetterService.class), List.of(new V101RevertMigration()));

        ServiceDocuments legacy = new V103ServiceFileRevert(migrations).revert(archive);

        ObjectNode version = legacy.versions().getFirst();
        assertEquals("orders-events", version.path("parentId").stringValue(null));
        assertEquals("s1", version.at("/specificationSources/0/id").stringValue(null));
        assertEquals("orders.yaml", version.at("/specificationSources/0/fileName").stringValue(null));
        assertTrue(version.at("/specificationSources/0/mainSource").asBoolean());
        assertFalse(version.has("specifications"));
        assertFalse(legacy.groups().getFirst().has("apis"));
        assertEquals("op-1", version.at("/operations/0/id").stringValue(null));
        assertEquals("GET", version.at("/operations/0/method").stringValue(null));
        assertFalse(version.at("/operations/0").has("type"));
        assertEquals("string", version.at("/operations/0/responseSchemas/200/application~1json/type").stringValue(null));
    }

    @Test
    void f325TypedApiResolvesResourceFilesStrictlyInsideResourcesDirectory(@TempDir Path dir) throws Exception {
        FileMigrationService migrationService = mock(FileMigrationService.class);
        when(migrationService.migrate(any(ObjectNode.class), any())).thenAnswer(inv -> inv.getArgument(0));
        VersionsGetterService versionsGetterService = mock(VersionsGetterService.class);
        IntegrationSystemReader reader = new IntegrationSystemReader(
                yamlMapper, migrationService, versionsGetterService, List.of(), graphqlParser());

        String serviceDoc = """
                $schema: http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/external-service
                id: orders
                name: Orders
                content:
                  protocol: HTTP
                """;
        String groupDoc = """
                $schema: http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/api-group
                id: orders-http
                name: Orders HTTP
                content:
                  parentId: orders
                  apis:
                    - orders-http-1.0
                """;
        String apiDoc = """
                $schema: http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/api
                id: orders-http-1.0
                name: '1.0'
                content:
                  version: '1.0'
                  specificationType: openapi
                  specifications:
                    - id: s1
                      name: orders.service.cip.yaml
                      filePath: orders.service.cip.yaml
                      isRoot: true
                    - id: s2
                      name: orders-http-1.0.api.cip.yaml
                      filePath: orders-http-1.0.api.cip.yaml
                      isRoot: false
                    - id: s3
                      name: explicit.yaml
                      filePath: resources/explicit.yaml
                      isRoot: false
                  operations: []
                """;
        String openApiRoot = "openapi: 3.0.3\ninfo:\n  title: Orders\n  version: '1.0'\npaths: {}\n";
        String companion = "type: object\nproperties:\n  id:\n    type: string\n";

        Files.writeString(dir.resolve("orders.service.cip.yaml"), serviceDoc);
        Files.writeString(dir.resolve("orders-http.api-group.cip.yaml"), groupDoc);
        Files.writeString(dir.resolve("orders-http-1.0.api.cip.yaml"), apiDoc);
        Path resourcesDir = dir.resolve("resources");
        Files.createDirectories(resourcesDir);
        Files.writeString(resourcesDir.resolve("orders.service.cip.yaml"), openApiRoot);
        Files.writeString(resourcesDir.resolve("orders-http-1.0.api.cip.yaml"), companion);
        Files.writeString(resourcesDir.resolve("explicit.yaml"), companion);

        ImportSystem system = reader.read(dir.resolve("orders.service.cip.yaml").toFile());
        List<ImportSpecificationSource> sources = system.getSpecificationGroups().iterator().next()
                .getSystemModels().iterator().next().getSpecificationSources();
        assertEquals(openApiRoot, sources.get(0).getSource());
        assertEquals(companion, sources.get(1).getSource());
        assertEquals(companion, sources.get(2).getSource());
    }

    @Test
    void f330V103MigrationAllowsHistoricalUnrestrictedAsyncApiAndRejectsConflictingRestrictedChannels() throws Exception {
        String mixedUnrestricted = """
                asyncapi: '2.6.0'
                info:
                  title: Orders
                  version: '1.0.0'
                servers:
                  first:
                    url: kafka.example.test:9092
                    protocol: kafka
                  second:
                    url: amqp.example.test:5672
                    protocol: amqp
                channels:
                  orders:
                    publish:
                      operationId: sendOrder
                """;
        ApiDocumentReader apiReader = new ApiDocumentReader(ApiDocumentReader.defaultWsdlParser());
        ServiceDocuments historical = serviceDocuments("KAFKA", "orders.yaml", mixedUnrestricted, "publish");
        new V103ServiceFileMigration(yamlMapper).migrate(historical);
        List<ImportSpecificationSource> imported = apiReader.readApi(
                historical.versions().getFirst(), "KAFKA", path -> historical.resources().get(path));
        assertEquals(1, imported.size());

        String kafkaWithAmqpXProtocol = """
                asyncapi: '2.6.0'
                info:
                  title: Orders
                  version: '1.0.0'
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
        ServiceDocuments withXProtocol = serviceDocuments("KAFKA", "orders.yaml", kafkaWithAmqpXProtocol, "publish");
        new V103ServiceFileMigration(yamlMapper).migrate(withXProtocol);
        assertEquals(1, apiReader.readApi(
                withXProtocol.versions().getFirst(), "KAFKA", path -> withXProtocol.resources().get(path)).size());

        String conflictingReply = """
                asyncapi: 3.0.0
                info:
                  title: Orders
                  version: '1.0.0'
                servers:
                  amqpBroker:
                    host: amqp.example.test:5672
                    protocol: amqp
                  kafkaBroker:
                    host: kafka.example.test:9092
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
                  sendReq:
                    action: send
                    channel:
                      $ref: '#/channels/req'
                    reply:
                      channel:
                        $ref: '#/channels/rep'
                """;
        ServiceDocuments conflicting = serviceDocuments("AMQP", "orders.yaml", conflictingReply, "send");
        ServiceFormatException error = assertThrows(
                ServiceFormatException.class,
                () -> new V103ServiceFileMigration(yamlMapper).migrate(conflicting));
        assertTrue(error.getMessage().contains("orders"));
        assertTrue(error.getMessage().contains("orders-events"));
        assertTrue(error.getMessage().contains("orders-events-1.0.0"));
    }

    @Test
    void f328F329F342F352F356GraphqlCompositionFilteringCaseSensitivityAndSyntaxErrors() throws Exception {
        GraphqlSpecificationParser parser = graphqlParser();
        String querySchema = "type Query { payment: Payment }\ntype Payment { id: ID! }";
        String companionTypes = "type Audit { createdBy: String }";
        String readme = "# Published API\nThis is markdown documentation.";

        // F328: historical multi-main falls back to first marked source instead of throwing.
        String historicalComposed = GraphqlSources.composeSources(List.of(
                new SpecificationSource("orders.graphql", querySchema, true),
                new SpecificationSource("types.graphql", companionTypes, true)));
        assertEquals(querySchema, historicalComposed);

        // F328 + F329: unique marked root composes companion SDL and excludes README.md.
        String typedComposed = GraphqlSources.composeSources(List.of(
                new SpecificationSource("orders.graphql", querySchema, true),
                new SpecificationSource("types.gql", companionTypes, false),
                new SpecificationSource("docs/README.md", readme, false)));
        assertTrue(typedComposed.contains("type Query"));
        assertTrue(typedComposed.contains("type Audit"));
        assertFalse(typedComposed.contains("Published API"));

        // F329 + F352: stored parser and DTO generator ignore README.md and accept .gql/.GQL.
        ParsedSystemModel parsed = parser.parseStoredSpecification(List.of(
                new SpecificationSource("orders.GQL", querySchema, true),
                new SpecificationSource("docs/README.md", readme, false)));
        assertEquals(1, parsed.getOperations().size());
        assertEquals("payment", parsed.getOperations().getFirst().getName());

        GenerateCodeCommonConfiguration config = mock(GenerateCodeCommonConfiguration.class);
        when(config.getMode()).thenReturn(PluginMode.client);
        when(config.getPackageName()).thenReturn("org.example.graphql");
        when(config.getTemplates()).thenReturn(Map.of());
        when(config.getCustomScalars()).thenReturn(List.of());
        when(config.getMaxTokens()).thenReturn(Integer.MAX_VALUE);
        GraphqlRuntimePojoGenerator pojoGenerator = new GraphqlRuntimePojoGenerator(
                new GraphqlCodeDocumentParser(
                        GraphQLCodegenConfiguration.graphqlParser(),
                        GraphQLCodegenConfiguration.graphqlOperationParserOptions(),
                        config),
                config);
        CodegenSystemModel codegenModel = mock(CodegenSystemModel.class);
        when(codegenModel.getId()).thenReturn("m1");
        when(codegenModel.getProtocol()).thenReturn(OperationProtocol.GRAPHQL);
        when(codegenModel.getSpecificationSources()).thenReturn(List.of(
                codegenSource("orders.graphql", querySchema, true),
                codegenSource("README.md", readme, false)));
        Map<String, String> generated = pojoGenerator.generateCode(codegenModel);
        assertTrue(generated.containsKey("org.example.graphql.Payment"));

        // F342: case-sensitive Query root detection.
        String queryRoot = "type Query { find: query }";
        String lowercaseQueryType = "type query { id: ID }";
        String uppercaseQueryType = "type QUERY { id: ID }";
        assertEquals("root.graphql", GraphqlSources.selectUploadRoot(List.of(
                new SpecificationSource("types.graphql", lowercaseQueryType, true),
                new SpecificationSource("root.graphql", queryRoot, true))));
        assertEquals("root.graphql", GraphqlSources.selectUploadRoot(List.of(
                new SpecificationSource("upper.graphql", uppercaseQueryType, true),
                new SpecificationSource("root.graphql", queryRoot, true))));

        // F356: syntax error identifies failing companion filename and line/column.
        SpecificationParserException syntaxError = assertThrows(
                SpecificationParserException.class,
                () -> parser.parseStoredSpecification(List.of(
                        new SpecificationSource("root.graphql", querySchema, true),
                        new SpecificationSource("types.graphql", "type Broken {\n  field:\n}", false))));
        assertTrue(syntaxError.getMessage().contains("types.graphql"));
        assertTrue(syntaxError.getMessage().contains("line 3"));
    }

    @Test
    void f339F344F355WsdlRelativeIncludesNumericBoundsAndMissingLocationMessage() {
        WsdlSpecificationParser parser = new WsdlSpecificationParser(
                new WsdlVersionParser(SAXParserFactory.newInstance()));
        String wsdl = """
                <wsdl:definitions xmlns:wsdl="http://schemas.xmlsoap.org/wsdl/"
                                  xmlns:soap="http://schemas.xmlsoap.org/wsdl/soap/"
                                  xmlns:xs="http://www.w3.org/2001/XMLSchema"
                                  xmlns:tns="http://example.com/orders"
                                  targetNamespace="http://example.com/orders">
                  <wsdl:types>
                    <xs:schema targetNamespace="http://example.com/orders">
                      <xs:import namespace="http://example.com/types" schemaLocation="a/b/order.xsd"/>
                    </xs:schema>
                  </wsdl:types>
                  <wsdl:message name="OrderRequest">
                    <wsdl:part name="body" element="t:Order" xmlns:t="http://example.com/types"/>
                  </wsdl:message>
                  <wsdl:message name="OrderResponse">
                    <wsdl:part name="body" element="t:Order" xmlns:t="http://example.com/types"/>
                  </wsdl:message>
                  <wsdl:portType name="OrderPortType">
                    <wsdl:operation name="GetOrder">
                      <wsdl:input message="tns:OrderRequest"/>
                      <wsdl:output message="tns:OrderResponse"/>
                    </wsdl:operation>
                  </wsdl:portType>
                  <wsdl:binding name="OrderBinding" type="tns:OrderPortType">
                    <soap:binding style="document" transport="http://schemas.xmlsoap.org/soap/http"/>
                    <wsdl:operation name="GetOrder">
                      <soap:operation soapAction="getOrder"/>
                      <wsdl:input><soap:body use="literal"/></wsdl:input>
                      <wsdl:output><soap:body use="literal"/></wsdl:output>
                    </wsdl:operation>
                  </wsdl:binding>
                  <wsdl:service name="OrderService">
                    <wsdl:port name="OrderPort" binding="tns:OrderBinding">
                      <soap:address location="http://example.com/orders"/>
                    </wsdl:port>
                  </wsdl:service>
                </wsdl:definitions>
                """;
        String orderXsd = """
                <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema"
                           xmlns:t="http://example.com/types"
                           targetNamespace="http://example.com/types"
                           elementFormDefault="qualified">
                  <xs:include schemaLocation="../common/base.xsd"/>
                  <xs:element name="Order">
                    <xs:complexType>
                      <xs:sequence>
                        <xs:element name="id" type="t:OrderId"/>
                        <xs:element name="orderDate" type="t:OrderDate"/>
                        <xs:element name="createdAt" type="t:CreatedAt"/>
                        <xs:element name="score" type="t:UnboundedScore"/>
                      </xs:sequence>
                    </xs:complexType>
                  </xs:element>
                </xs:schema>
                """;
        String baseXsd = """
                <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema"
                           targetNamespace="http://example.com/types"
                           elementFormDefault="qualified">
                  <xs:simpleType name="OrderId">
                    <xs:restriction base="xs:integer">
                      <xs:maxInclusive value="999"/>
                    </xs:restriction>
                  </xs:simpleType>
                  <xs:simpleType name="OrderDate">
                    <xs:restriction base="xs:date">
                      <xs:minInclusive value="2024-01-01"/>
                    </xs:restriction>
                  </xs:simpleType>
                  <xs:simpleType name="CreatedAt">
                    <xs:restriction base="xs:dateTime">
                      <xs:maxInclusive value="2030-01-01T10:00:00Z"/>
                    </xs:restriction>
                  </xs:simpleType>
                  <xs:simpleType name="UnboundedScore">
                    <xs:restriction base="xs:double">
                      <xs:maxInclusive value="INF"/>
                    </xs:restriction>
                  </xs:simpleType>
                </xs:schema>
                """;

        ParsedSystemModel model = parser.parseStoredSpecification(List.of(
                new SpecificationSource("orders.wsdl", wsdl, true),
                new SpecificationSource("a/b/order.xsd", orderXsd, false),
                new SpecificationSource("a/common/base.xsd", baseXsd, false)));
        ParsedOperation op = model.getOperations().getFirst();
        JsonNode schema = op.getRequestSchema().get("application/xml");
        assertNotNull(schema);
        String schemaJson = schema.toString();
        assertTrue(schemaJson.contains("\"maximum\":999"), schemaJson);
        assertTrue(schemaJson.contains("\"format\":\"date\""), schemaJson);
        assertTrue(schemaJson.contains("\"format\":\"date-time\""), schemaJson);
        assertFalse(schemaJson.contains("\"minimum\":null"), schemaJson);
        assertFalse(schemaJson.contains("\"maximum\":null"), schemaJson);

        // F339 + F355: removing the exact relative target fails with the resolved location, not object identity.
        SpecificationParserException missing = assertThrows(
                SpecificationParserException.class,
                () -> parser.parseStoredSpecification(List.of(
                        new SpecificationSource("orders.wsdl", wsdl, true),
                        new SpecificationSource("a/b/order.xsd", orderXsd, false))));
        assertTrue(missing.getMessage().contains("a/common/base.xsd"));
        assertFalse(missing.getMessage().contains("com.predic8."));
    }

    @Test
    void f337F346F347F348OpenApiScopedFragmentsOptionalExamplesInvalidSiblingIdAndRedaction() {
        SwaggerSpecificationParser parser = swaggerParser();

        // F337: resource-scoped fragment alias reaching external file amount.yaml.
        String openApi31 = """
                openapi: 3.1.0
                info:
                  title: Orders
                  version: '1.0'
                paths:
                  /orders:
                    get:
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema:
                                $ref: './order.yaml#/properties/amount'
                """;
        String orderSchema = """
                $id: https://example.com/schemas/order.yaml
                type: object
                properties:
                  amount:
                    $ref: '#/$defs/Alias'
                $defs:
                  Alias:
                    $ref: '#/$defs/Amount'
                  Amount:
                    $ref: './amount.yaml'
                """;
        String amountSchema = """
                $id: https://example.com/schemas/amount.yaml
                type: integer
                minimum: 1
                """;
        ParsedSystemModel f337Model = parser.parseOperation(
                List.of(
                        new SpecificationSource("openapi.yaml", openApi31, true),
                        new SpecificationSource("order.yaml", orderSchema, false),
                        new SpecificationSource("amount.yaml", amountSchema, false)),
                "/orders", "GET", ignored -> { });
        JsonNode amountResponse = f337Model.getOperations().getFirst().getResponseSchemas().get("200").get("application/json");
        assertEquals("integer", amountResponse.path("type").asText());
        assertEquals(1, amountResponse.path("minimum").asInt());

        ParsedSystemModel fullResource = parser.parseOperation(
                List.of(
                        new SpecificationSource("openapi.yaml", openApi31.replace("#/properties/amount", ""), true),
                        new SpecificationSource("order.yaml", orderSchema, false),
                        new SpecificationSource("amount.yaml", amountSchema, false)),
                "/orders", "GET", ignored -> { });
        JsonNode fullSchema = fullResource.getOperations().getFirst().getResponseSchemas().get("200").get("application/json");
        assertEquals(1, fullSchema.at("/$defs/Alias/minimum").asInt());
        assertEquals("#/$defs/Alias", fullSchema.at("/$defs/Amount/$ref").asText());
        assertEquals("#/$defs/Alias", fullSchema.at("/properties/amount/$ref").asText());
        assertEquals(List.of("https://example.com/schemas/order.yaml", "https://example.com/schemas/amount.yaml"),
                fullSchema.findValuesAsString("$id"));

        // F346: malformed optional example YAML is skipped; structural ref to same file still fails.
        String openApiWithExample = """
                openapi: 3.0.3
                info:
                  title: Orders
                  version: '1.0'
                paths:
                  /orders:
                    get:
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema:
                                type: integer
                                minimum: 1
                              examples:
                                sample:
                                  $ref: './bad-example.yaml'
                """;
        String malformedYaml = "value: [1, 2\n";
        ParsedSystemModel f346Model = parser.parseOperation(
                List.of(
                        new SpecificationSource("openapi.yaml", openApiWithExample, true),
                        new SpecificationSource("bad-example.yaml", malformedYaml, false)),
                "/orders", "GET", ignored -> { });
        JsonNode f346Schema = f346Model.getOperations().getFirst().getResponseSchemas().get("200").get("application/json");
        assertEquals("integer", f346Schema.path("type").asText());
        assertEquals(1, f346Schema.path("minimum").asInt());

        String structuralRefToBadYaml = """
                openapi: 3.0.3
                info:
                  title: Orders
                  version: '1.0'
                paths:
                  /orders:
                    get:
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema:
                                $ref: './bad-example.yaml'
                """;
        assertThrows(RuntimeException.class, () -> parser.parseOperation(
                List.of(
                        new SpecificationSource("openapi.yaml", structuralRefToBadYaml, true),
                        new SpecificationSource("bad-example.yaml", malformedYaml, false)),
                "/orders", "GET", ignored -> { }));

        // F347: invalid $id under /other does not prevent reading healthy /orders with external schema.
        String openApiInvalidSiblingId = """
                openapi: 3.1.0
                info:
                  title: Orders
                  version: '1.0'
                paths:
                  /orders:
                    get:
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema:
                                $ref: './amount.yaml'
                  /other:
                    get:
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema:
                                $id: 'http://[invalid'
                                type: string
                """;
        ParsedSystemModel healthyOrders = parser.parseOperation(
                List.of(
                        new SpecificationSource("openapi.yaml", openApiInvalidSiblingId, true),
                        new SpecificationSource("amount.yaml", amountSchema, false)),
                "/orders", "GET", ignored -> { });
        assertEquals("integer", healthyOrders.getOperations().getFirst()
                .getResponseSchemas().get("200").get("application/json").path("type").asText());

        assertThrows(RuntimeException.class, () -> parser.parseOperation(
                List.of(
                        new SpecificationSource("openapi.yaml", openApiInvalidSiblingId, true),
                        new SpecificationSource("amount.yaml", amountSchema, false)),
                "/other", "GET", ignored -> { }));

        // F348: unresolved external URL redacts userinfo and query parameters.
        String openApiSecretUrl = """
                openapi: 3.0.3
                info:
                  title: Orders
                  version: '1.0'
                paths:
                  /orders:
                    get:
                      responses:
                        '200':
                          description: OK
                          content:
                            application/json:
                              schema:
                                $ref: 'https://alice:s3cr3t@api.example.com/order.yaml?token=topsecret#/Order'
                """;
        SpecificationParserException urlError = assertThrows(
                SpecificationParserException.class,
                () -> parser.parseOperation(
                        List.of(new SpecificationSource("openapi.yaml", openApiSecretUrl, true)),
                        "/orders", "GET", ignored -> { }));
        String urlDiagnostic = urlError.getCause() != null ? urlError.getCause().getMessage() : urlError.getMessage();
        assertFalse(urlDiagnostic.contains("s3cr3t"));
        assertFalse(urlDiagnostic.contains("topsecret"));
        assertTrue(urlDiagnostic.contains("https://api.example.com/order.yaml#/Order"));
        assertNull(OpenApiSchemaResources.sanitizeReferenceForMessage(null));
    }

    private GraphqlSpecificationParser graphqlParser() {
        return new GraphqlSpecificationParser(
                GraphQLCodegenConfiguration.graphqlParser(),
                GraphQLCodegenConfiguration.graphqlOperationParserOptions(),
                jsonMapper);
    }

    private SwaggerSpecificationParser swaggerParser() {
        ObjectMapper mapper = JsonMapper.shared();
        List<SchemaProcessor> leafProcessors = List.of(
                new DefaultSchemaProcessor(mapper),
                new ObjectSchemaProcessor(mapper),
                new StringSchemaProcessor(mapper),
                new UUIDSchemaProcessor(mapper),
                new FileSchemaProcessor(mapper)
        );
        List<SchemaProcessor> allProcessors = new ArrayList<>(leafProcessors);
        allProcessors.add(new ArraySchemaProcessor(leafProcessors, mapper));
        return new SwaggerSpecificationParser(new SwaggerSchemaResolver(), allProcessors, new OpenApiMapperResolver());
    }

    private static CodegenSpecificationSource codegenSource(String name, String source, boolean main) {
        return new CodegenSpecificationSource() {
            @Override
            public String getName() {
                return name;
            }

            @Override
            public String getSource() {
                return source;
            }

            @Override
            public boolean isMainSource() {
                return main;
            }
        };
    }

    private ServiceDocuments serviceDocuments(String protocol, String file, String sourceText, String method) throws IOException {
        ObjectNode service = (ObjectNode) yamlMapper.readTree("""
                id: orders
                name: Orders
                content:
                  protocol: %s
                """.formatted(protocol));
        ObjectNode group = (ObjectNode) yamlMapper.readTree("""
                id: orders-events
                name: Orders Events
                content:
                  parentId: orders
                """);
        ObjectNode version = (ObjectNode) yamlMapper.readTree("""
                id: orders-events-1.0.0
                name: '1.0.0'
                content:
                  parentId: orders-events
                  version: '1.0.0'
                  specificationSources:
                    - id: s1
                      name: %s
                      fileName: %s
                      mainSource: true
                  operations:
                    - id: op-1
                      name: sendOrder
                      path: orders
                      method: %s
                """.formatted(file, file, method));
        return new ServiceDocuments(service, List.of(group), List.of(version), Map.of(file, sourceText));
    }
}
