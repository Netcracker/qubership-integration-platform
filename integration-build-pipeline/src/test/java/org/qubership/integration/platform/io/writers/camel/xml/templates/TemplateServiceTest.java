/*
 * Copyright 2024-2025 NetCracker Technology Corporation
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.qubership.integration.platform.io.writers.camel.xml.templates;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.chain.model.Element;
import org.qubership.integration.platform.chain.model.ImportChain;
import org.qubership.integration.platform.io.model.exportimport.chain.ChainExternalEntity;
import org.qubership.integration.platform.io.readers.chain.ChainElementPropertiesSubstitutor;
import org.qubership.integration.platform.io.readers.chain.ChainModelMapper;
import org.qubership.integration.platform.library.components.ElementDescriptorHelper;
import org.qubership.integration.platform.library.components.LibraryElementsService;
import org.qubership.integration.platform.library.components.LibraryResourceLoader;
import org.qubership.integration.platform.library.configuration.DescriptorPropertiesConfiguration;
import org.qubership.integration.platform.mapper.build.MappingDescriptionValidator;
import org.qubership.integration.platform.mapper.build.atlasmap.AtlasMapInterpreter;
import org.qubership.integration.platform.testutils.TestUtils;
import org.qubership.integration.platform.testutils.configuration.TestConfig;
import org.qubership.integration.platform.testutils.dto.ChainDTO;
import org.qubership.integration.platform.testutils.mapper.ChainElementsMapper;
import org.qubership.integration.platform.testutils.mapper.ChainMapper;
import org.qubership.integration.platform.testutils.mapper.ServiceEnvironmentMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.w3c.dom.Node;
import org.xmlunit.builder.Input;
import org.xmlunit.matchers.CompareMatcher;
import org.xmlunit.xpath.JAXPXPathEngine;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ContextConfiguration(
        classes = {
                TestConfig.class,
                YAMLMapper.class,
                DescriptorPropertiesConfiguration.class,
                AtlasMapInterpreter.class,
                LibraryElementsService.class,
                LibraryResourceLoader.class,
                TemplateService.class,
                ChainElementsMapper.class,
                ChainMapper.class,
                MappingDescriptionValidator.class,
                ServiceEnvironmentMapper.class
        }
)
@TestPropertySource(properties = {
        "cip.gateway.egress.protocol=http",
        "cip.gateway.egress.url=egress-gateway:8080"
})
@ExtendWith(SpringExtension.class)
@ExtendWith(MockitoExtension.class)
public class TemplateServiceTest {
    private static final String ELEMENT_ID = "dcfd578c-9321-4e9c-b000-6c19550bc6c5";

    private final TemplateService templateService;
    private final ChainMapper chainMapper;
    private final LibraryElementsService libraryElementsService;
    private final YAMLMapper yamlMapper;

    @Autowired
    public TemplateServiceTest(
            TemplateService templateService,
            ChainMapper chainMapper,
            LibraryElementsService libraryElementsService,
            @Qualifier("defaultYamlMapper") YAMLMapper yamlMapper
    ) {
        this.templateService = templateService;
        this.chainMapper = chainMapper;
        this.libraryElementsService = libraryElementsService;
        this.yamlMapper = yamlMapper;
    }

    private static Stream<Arguments> applyTemplateTestData() {
        return Stream.of(
                Arguments.of(
                        "Condition element",
                        "/testData/input/builder/templates/condition.yml",
                        "/testData/output/builder/templates/condition.xml"
                ),
                Arguments.of(
                        "Async API Trigger element",
                        "/testData/input/builder/templates/async_api_trigger.yml",
                        "/testData/output/builder/templates/async_api_trigger.xml"
                ),
                Arguments.of(
                        "Chain Call 2 element",
                        "/testData/input/builder/templates/chain_call_2.yml",
                        "/testData/output/builder/templates/chain_call_2.xml"
                ),
                Arguments.of(
                        "Chain Trigger 2 element",
                        "/testData/input/builder/templates/chain_trigger_2.yml",
                        "/testData/output/builder/templates/chain_trigger_2.xml"
                ),
                Arguments.of(
                        "Circuit Breaker-2 element",
                        "/testData/input/builder/templates/circuit_breaker_2.yml",
                        "/testData/output/builder/templates/circuit_breaker_2.xml"
                ),
                Arguments.of(
                        "File Read element",
                        "/testData/input/builder/templates/file_read.yml",
                        "/testData/output/builder/templates/file_read.xml"
                ),
                Arguments.of(
                        "File Write element",
                        "/testData/input/builder/templates/file_write.yml",
                        "/testData/output/builder/templates/file_write.xml"
                ),
                Arguments.of(
                        "GraphQL Sender element",
                        "/testData/input/builder/templates/graphql_sender.yml",
                        "/testData/output/builder/templates/graphql_sender.xml"
                ),
                Arguments.of(
                        "GraphQL Service Call element",
                        "/testData/input/builder/templates/service_call_graphql.yml",
                        "/testData/output/builder/templates/service_call_graphql.xml"
                ),
                Arguments.of(
                        "GraphQL Service Call element without before",
                        "/testData/input/builder/templates/service_call_graphql_no_before.yml",
                        "/testData/output/builder/templates/service_call_graphql_no_before.xml"
                ),
                Arguments.of(
                        "GraphQL Service Call element to an external service",
                        "/testData/input/builder/templates/service_call_graphql_external.yml",
                        "/testData/output/builder/templates/service_call_graphql_external.xml"
                ),
                Arguments.of(
                        "External HTTP Sender element",
                        "/testData/input/builder/templates/http_sender_external.yml",
                        "/testData/output/builder/templates/http_sender_external.xml"
                ),
                Arguments.of(
                        "Internal HTTP Sender element",
                        "/testData/input/builder/templates/http_sender_internal.yml",
                        "/testData/output/builder/templates/http_sender_internal.xml"
                ),
                Arguments.of(
                        "Custom HTTP Trigger element",
                        "/testData/input/builder/templates/http_trigger_custom.yml",
                        "/testData/output/builder/templates/http_trigger_custom.xml"
                ),
                Arguments.of(
                        "Implemented Service HTTP Trigger element",
                        "/testData/input/builder/templates/http_trigger_implemented_service.yml",
                        "/testData/output/builder/templates/http_trigger_implemented_service.xml"
                ),
                Arguments.of(
                        "Kafka Trigger 2 element",
                        "/testData/input/builder/templates/kafka_trigger_2.yml",
                        "/testData/output/builder/templates/kafka_trigger_2.xml"
                ),
                Arguments.of(
                        "Kafka Sender 2 element",
                        "/testData/input/builder/templates/kafka_sender_2.yml",
                        "/testData/output/builder/templates/kafka_sender_2.xml"
                ),
                Arguments.of(
                        "Loop-2 element",
                        "/testData/input/builder/templates/loop_2.yml",
                        "/testData/output/builder/templates/loop_2.xml"
                ),
                Arguments.of(
                        "Mail Sender element",
                        "/testData/input/builder/templates/mail_sender.yml",
                        "/testData/output/builder/templates/mail_sender.xml"
                ),
                // TODO: update test data
                // Arguments.of(
                //         "Mapper-2 element",
                //         "/testData/input/builder/templates/mapper_2.yml",
                //         "/testData/output/builder/templates/mapper_2.xml"
                // ),
                Arguments.of(
                        "PubSub Sender element",
                        "/testData/input/builder/templates/pubsub_sender.yml",
                        "/testData/output/builder/templates/pubsub_sender.xml"
                ),
                Arguments.of(
                        "PubSub Sender element with message ordering",
                        "/testData/input/builder/templates/pubsub_sender_ordering.yml",
                        "/testData/output/builder/templates/pubsub_sender_ordering.xml"
                ),
                Arguments.of(
                        "Quartz Scheduler element",
                        "/testData/input/builder/templates/quartz_scheduler.yml",
                        "/testData/output/builder/templates/quartz_scheduler.xml"
                ),
                Arguments.of(
                        "RabbitMQ Trigger 2 element",
                        "/testData/input/builder/templates/rabbitmq_trigger_2.yml",
                        "/testData/output/builder/templates/rabbitmq_trigger_2.xml"
                ),
                Arguments.of(
                        "RabbitMQ Sender 2 element",
                        "/testData/input/builder/templates/rabbitmq_sender_2.yml",
                        "/testData/output/builder/templates/rabbitmq_sender_2.xml"
                ),
                Arguments.of(
                        "Script element",
                        "/testData/input/builder/templates/script.yml",
                        "/testData/output/builder/templates/script.xml"
                ),
                Arguments.of(
                        "Kafka Service Call element",
                        "/testData/input/builder/templates/service_call_kafka.yml",
                        "/testData/output/builder/templates/service_call_kafka.xml"
                ),
                Arguments.of(
                        "HTTP Service Call element",
                        "/testData/input/builder/templates/service_call_http.yml",
                        "/testData/output/builder/templates/service_call_http.xml"
                ),
                Arguments.of(
                        "AMQP MaaS Service Call element",
                        "/testData/input/builder/templates/service_call_amqp_maas.yml",
                        "/testData/output/builder/templates/service_call_amqp_maas.xml"
                ),
                Arguments.of(
                        "HTTP Service Call element with several response handlers",
                        "/testData/input/builder/templates/service_call_multi_response_handlers.yml",
                        "/testData/output/builder/templates/service_call_multi_response_handlers.xml"
                ),
                Arguments.of(
                        "Service Call element without response handlers",
                        "/testData/input/builder/templates/service_call_no_after.yml",
                        "/testData/output/builder/templates/service_call_no_after.xml"
                ),
                Arguments.of(
                        "Service Call element with a validation handler and no Default handler",
                        "/testData/input/builder/templates/service_call_validation_handler_no_default.yml",
                        "/testData/output/builder/templates/service_call_validation_handler_no_default.xml"
                ),
                Arguments.of(
                        "Service Call element with a response validation and no validation handler",
                        "/testData/input/builder/templates/service_call_validation_without_handler.yml",
                        "/testData/output/builder/templates/service_call_validation_without_handler.xml"
                ),
                Arguments.of(
                        "Service Call element with null response handlers",
                        "/testData/input/builder/templates/service_call_after_null.yml",
                        "/testData/output/builder/templates/service_call_after_null.xml"
                ),
                Arguments.of(
                        "Service Call element with the Default handler",
                        "/testData/input/builder/templates/service_call_default_handler_error_throwing_true.yml",
                        "/testData/output/builder/templates/service_call_default_handler_error_throwing_true.xml"
                ),
                Arguments.of(
                        "Service Call element with a single response handler object",
                        "/testData/input/builder/templates/service_call_single_object_after.yml",
                        "/testData/output/builder/templates/service_call_single_object_after.xml"
                ),
                Arguments.of(
                        "HTTP Trigger element with a chain call failure handler",
                        "/testData/input/builder/templates/http_trigger_chain_failure_chain_call.yml",
                        "/testData/output/builder/templates/http_trigger_chain_failure_chain_call.xml"
                ),
                Arguments.of(
                        "HTTP Trigger element with idempotency",
                        "/testData/input/builder/templates/http_trigger_idempotency.yml",
                        "/testData/output/builder/templates/http_trigger_idempotency.xml"
                ),
                Arguments.of(
                        "SFTP Download element",
                        "/testData/input/builder/templates/sftp_download.yml",
                        "/testData/output/builder/templates/sftp_download.xml"
                ),
                Arguments.of(
                        "SFTP Trigger 2 element",
                        "/testData/input/builder/templates/sftp_trigger_2.yml",
                        "/testData/output/builder/templates/sftp_trigger_2.xml"
                ),
                Arguments.of(
                        "SFTP Upload element",
                        "/testData/input/builder/templates/sftp_upload.yml",
                        "/testData/output/builder/templates/sftp_upload.xml"
                ),
                Arguments.of(
                        "Split-2 element",
                        "/testData/input/builder/templates/split_2.yml",
                        "/testData/output/builder/templates/split_2.xml"
                ),
                Arguments.of(
                        "Split Async-2 element",
                        "/testData/input/builder/templates/split_async_2.yml",
                        "/testData/output/builder/templates/split_async_2.xml"
                ),
                Arguments.of(
                        "Try-Catch-Finally-2 element",
                        "/testData/input/builder/templates/try_catch_finally_2.yml",
                        "/testData/output/builder/templates/try_catch_finally_2.xml"
                ),
                Arguments.of(
                        "XSLT element",
                        "/testData/input/builder/templates/xslt.yml",
                        "/testData/output/builder/templates/xslt.xml"
                )
        );
    }

    private static Stream<Arguments> applyCompositeTriggerTemplateTestData() {
        return Stream.of(
                Arguments.of(
                        "Checkpoint Trigger element",
                        "/testData/input/builder/templates/checkpoint_trigger.yml",
                        "/testData/output/builder/templates/checkpoint_trigger.xml"
                ),
                Arguments.of(
                        "Checkpoint Module element",
                        "/testData/input/builder/templates/checkpoint_module.yml",
                        "/testData/output/builder/templates/checkpoint_module.xml"
                )
        );
    }

    @DisplayName("Test of building xml from template")
    @ParameterizedTest(name = "#{index} => {0}")
    @MethodSource("applyTemplateTestData")
    public void applyTemplateTest(String scenario, String inputPath, String outputPath) throws IOException {
        String expected = TestUtils.getResourceFileContent(outputPath);

        String actual = wrap(templateService.applyTemplate(readRootElement(inputPath)));

        assertThat(actual, CompareMatcher.isIdenticalTo(expected).ignoreWhitespace());
    }

    @DisplayName("Test of building composite trigger xml from template")
    @ParameterizedTest(name = "#{index} => {0}")
    @MethodSource("applyCompositeTriggerTemplateTestData")
    public void applyCompositeTriggerTemplateTest(String scenario, String inputPath, String outputPath) throws IOException {
        String expected = TestUtils.getResourceFileContent(outputPath);

        Collection<Element> testData = chainMapper.toEntity(yamlMapper.readValue(
                        TestUtils.getResourceFileContent(inputPath),
                        ChainDTO.class
                ))
                .getElements();

        StringBuilder actualBuilder = new StringBuilder();
        for (Element element : testData) {
            actualBuilder
                    .append("<step>\n")
                    .append(templateService.applyTemplate(element))
                    .append("</step>");
        }
        String actual = wrap(actualBuilder.toString());

        assertThat(actual, CompareMatcher.isIdenticalTo(expected).ignoreWhitespace());
    }

    @DisplayName("Test that node ids are unique within a route")
    @ParameterizedTest(name = "#{index} => {0}")
    @MethodSource("applyTemplateTestData")
    public void nodeIdUniquenessTest(String scenario, String inputPath, String outputPath) throws IOException {
        String route = wrap(templateService.applyTemplate(readRootElement(inputPath)));

        List<String> duplicates = findDuplicateNodeIds(route);

        assertTrue(duplicates.isEmpty(), "Duplicate node ids in a single route: " + duplicates);
    }

    private static Stream<Arguments> graphQlSenderUriTestData() {
        return Stream.of(
                Arguments.of("#{GRAPHQL_URL}/test/graphQL?tenant=blue&limit=2", true, "GetTicket",
                        "http://egress-gateway:8080%%{route-dedf8fa3-06e4-41e1-9e60-0fe5e8aedf3f}"
                                + "/test/graphQL?tenant=blue&limit=2&operationName=GetTicket"),
                Arguments.of("#{GRAPHQL_URL}?include=owner", true, null,
                        "http://egress-gateway:8080%%{route-dedf8fa3-06e4-41e1-9e60-0fe5e8aedf3f}?include=owner"),
                Arguments.of("http://localhost:8080/test/graphQL?tenant=blue", false, "GetTicket",
                        "http://localhost:8080/test/graphQL?tenant=blue&operationName=GetTicket")
        );
    }

    @ParameterizedTest
    @MethodSource("graphQlSenderUriTestData")
    void preservesGraphQlSenderQueryParameters(String uri, boolean external, String operation, String expectedUri)
            throws IOException {
        Element element = readRootElement("/testData/input/builder/templates/graphql_sender.yml");
        element.getProperties().put("uri", uri);
        element.getProperties().put("isExternalCall", external);
        element.getProperties().put("operationName", operation);

        String route = wrap(templateService.applyTemplate(element));
        var xml = Input.fromString(route).build();
        var xpath = new JAXPXPathEngine();
        String expected = "graphql-custom:" + expectedUri + "&queryHeader=CamelGraphQLQuery"
                + "&variablesHeader=CamelGraphQLVariables&httpClientConfigurer=#" + element.getId();

        assertAll(
                () -> assertEquals(expected, xpath.evaluate("string(//toD/@uri)", xml)),
                () -> assertEquals(expected, xpath.evaluate(
                        "string(//setProperty[@name='internalProperty_graphQLEndpointUri']/simple)", xml))
        );
    }

    @ParameterizedTest
    @ValueSource(strings = {"customer<&>1", "${exchangeProperty.orderingKey}"})
    void shouldSetAndRemovePubSubOrderingHeaderWhenOrderingKeyIsConfigured(String orderingKey) throws IOException {
        Element element = readRootElement("/testData/input/builder/templates/pubsub_sender.yml");
        element.getProperties().put("messageOrderingEnabled", true);
        element.getProperties().put("orderingKey", orderingKey);

        String route = wrap(templateService.applyTemplate(element));

        JAXPXPathEngine xpath = new JAXPXPathEngine();
        assertEquals("1", xpath.evaluate(
                "count(//setHeader[@name='CamelGooglePubsubOrderingKey'])",
                Input.fromString(route).build()));
        assertEquals(orderingKey, xpath.evaluate(
                "string(//setHeader[@name='CamelGooglePubsubOrderingKey'][following-sibling::toD]/simple)",
                Input.fromString(route).build()));
        assertEquals("1", xpath.evaluate(
                "count(//removeHeader[@name='CamelGooglePubsubOrderingKey'])",
                Input.fromString(route).build()));
        assertEquals("1", xpath.evaluate(
                "count(//doFinally/removeHeader[@name='CamelGooglePubsubOrderingKey'])",
                Input.fromString(route).build()));
    }

    @ParameterizedTest
    @NullAndEmptySource
    void shouldLeavePubSubOrderingHeaderUnchangedWhenOrderingKeyIsNotConfigured(String orderingKey) throws IOException {
        Element element = readRootElement("/testData/input/builder/templates/pubsub_sender.yml");
        element.getProperties().put("messageOrderingEnabled", true);
        if (orderingKey == null) {
            element.getProperties().remove("orderingKey");
        } else {
            element.getProperties().put("orderingKey", orderingKey);
        }

        String route = wrap(templateService.applyTemplate(element));

        assertEquals("0", new JAXPXPathEngine().evaluate(
                "count(//*[@name='CamelGooglePubsubOrderingKey'])", Input.fromString(route).build()));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(booleans = false)
    void shouldLeavePubSubOrderingHeaderUnchangedWhenOrderingIsNotEnabled(Boolean orderingEnabled) throws IOException {
        Element element = readRootElement("/testData/input/builder/templates/pubsub_sender.yml");
        element.getProperties().put("orderingKey", "${exchangeProperty.orderingKey}");
        if (orderingEnabled == null) {
            element.getProperties().remove("messageOrderingEnabled");
        } else {
            element.getProperties().put("messageOrderingEnabled", orderingEnabled);
        }

        String route = wrap(templateService.applyTemplate(element));

        assertEquals("0", new JAXPXPathEngine().evaluate(
                "count(//*[@name='CamelGooglePubsubOrderingKey'])", Input.fromString(route).build()));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/testData/input/builder/templates/rabbitmq_sender_2.yml",
            "/testData/input/builder/templates/rabbitmq_sender.yml"
    })
    void shouldNotDumpRabbitMqContextWhenContextPropagationIsDisabled(String inputPath) throws IOException {
        Element element = readRootElement(inputPath);
        element.getProperties().put("propagateContext", false);

        String route = wrap(templateService.applyTemplate(element));

        JAXPXPathEngine xpath = new JAXPXPathEngine();
        assertEquals("0", xpath.evaluate(
                "count(//process[@ref='contextPropagationProcessor'])",
                Input.fromString(route).build()));
        assertEquals("0", xpath.evaluate(
                "count(//process[@ref='rabbitMqSenderProcessor'])",
                Input.fromString(route).build()));
        assertEquals("1", xpath.evaluate(
                "count(//removeHeader[@name='Authorization'][following-sibling::toD])",
                Input.fromString(route).build()));
    }

    @Test
    void shouldPropagateRabbitMqContextWhenDeprecatedSenderPropagationIsEnabled() throws IOException {
        Element element = readRootElement("/testData/input/builder/templates/rabbitmq_sender.yml");

        String route = wrap(templateService.applyTemplate(element));

        assertEquals("1", new JAXPXPathEngine().evaluate(
                "count(//process[@ref='rabbitMqSenderProcessor'][following-sibling::toD])",
                Input.fromString(route).build()));
    }

    @DisplayName("Imported YAML-object inline validation schemas compile to valid JSON in Camel XML")
    @Test
    void shouldCompileImportedInlineValidationSchemasToValidJson() {
        String chainYaml = """
                id: chain-inline-xml
                name: Inline XML
                content:
                  elements:
                    - id: ht-1
                      name: HTTP Trigger
                      type: http-trigger
                      properties:
                        contextPath: /inline-http
                        httpMethodRestrict: POST
                        validationSchema:
                          type: object
                          description: A & B < C
                          properties:
                            nullableField:
                              const: null
                    - id: at-1
                      name: AsyncAPI Trigger
                      type: async-api-trigger
                      serviceEnvironment:
                        id: env-async
                        name: Kafka
                        address: kafka:9092
                        systemId: sys-async
                      properties:
                        integrationSystemId: sys-async
                        integrationOperationProtocolType: kafka
                        integrationOperationPath: orders.created
                        integrationOperationMethod: subscribe
                        integrationOperationAsyncProperties:
                          groupId: qip
                        after:
                          - code: OrderCreated
                            label: OrderCreated
                            schema:
                              type: object
                              description: A & B < C
                              properties:
                                orderId:
                                  type: string
                          - code: OrderUpdated
                            label: OrderUpdated
                            schema:
                              type: object
                              description: D & E < F
                              properties:
                                updated:
                                  type: boolean
                    - id: sc-1
                      name: Service Call
                      type: service-call
                      serviceEnvironment:
                        id: env-1
                        name: Orders
                        address: http://orders:8080
                        systemId: sys-1
                      properties:
                        integrationSystemId: sys-1
                        integrationOperationProtocolType: http
                        integrationOperationMethod: GET
                        integrationOperationPath: /orders
                        systemType: EXTERNAL
                        afterValidation:
                          - id: 200-application/json
                            code: "200"
                            label: 200-application/json
                            contentType: application/json
                            type: responseValidation
                            schema:
                              type: object
                              description: before ]]> after
                              properties:
                                status:
                                  type: string
                """;
        ImportChain chain = mapImportedChain(chainYaml);
        Map<String, Element> byId = chain.getElements().stream()
                .collect(Collectors.toMap(Element::getId, element -> element));

        String httpXml = wrap(templateService.applyTemplate(byId.get("ht-1")));
        String asyncXml = wrap(templateService.applyTemplate(byId.get("at-1")));
        String serviceCallXml = wrap(templateService.applyTemplate(byId.get("sc-1")));

        JAXPXPathEngine xpath = new JAXPXPathEngine();
        String httpConstant = xpath.evaluate(
                "//setProperty[@name='internalProperty_validationSchema']/constant", Input.fromString(httpXml).build());
        String asyncConstant = xpath.evaluate(
                "//setProperty[@name='internalProperty_asyncValidationSchema']/constant", Input.fromString(asyncXml).build());
        String serviceCallConstant = xpath.evaluate(
                "//setProperty[@name='internalProperty_validationSchema']/constant", Input.fromString(serviceCallXml).build()).trim();

        assertAll(
                () -> assertEquals(
                        "{\"type\":\"object\",\"description\":\"A & B < C\","
                                + "\"properties\":{\"nullableField\":{\"const\":null}}}",
                        httpConstant,
                        "http-trigger compiled validationSchema"),
                () -> assertEquals(
                        "{\"$schema\":\"http://json-schema.org/draft-07/schema#\","
                                + "\"oneOf\":[{\"type\":\"object\",\"description\":\"A & B < C\","
                                + "\"properties\":{\"orderId\":{\"type\":\"string\"}}},"
                                + "{\"type\":\"object\",\"description\":\"D & E < F\","
                                + "\"properties\":{\"updated\":{\"type\":\"boolean\"}}}]}",
                        asyncConstant,
                        "async-api-trigger compiled oneOf validationSchema"),
                () -> assertEquals(
                        "{\"type\":\"object\",\"description\":\"before ]]> after\","
                                + "\"properties\":{\"status\":{\"type\":\"string\"}}}",
                        serviceCallConstant,
                        "service-call compiled validationSchema"));
    }

    @DisplayName("Imported single-schema AsyncAPI validation compiles to valid JSON in Camel XML")
    @Test
    void shouldCompileImportedSingleInlineAsyncApiSchemaToValidJson() throws IOException {
        String chainYaml = """
                id: chain-inline-async-single
                name: Inline AsyncAPI schema
                content:
                  elements:
                    - id: at-single-1
                      name: AsyncAPI Trigger
                      type: async-api-trigger
                      serviceEnvironment:
                        id: env-async-single
                        name: Kafka
                        address: kafka:9092
                        systemId: sys-async-single
                      properties:
                        integrationSystemId: sys-async-single
                        integrationOperationProtocolType: kafka
                        integrationOperationPath: orders.created
                        integrationOperationMethod: subscribe
                        integrationOperationAsyncProperties:
                          groupId: qip
                        after:
                          - code: OrderCreated
                            label: OrderCreated
                            schema:
                              type: object
                              description: A & B < C
                """;
        ImportChain chain = mapImportedChain(chainYaml);
        Element trigger = chain.getElements().stream()
                .filter(element -> "at-single-1".equals(element.getId()))
                .findFirst()
                .orElseThrow();

        String xml = wrap(templateService.applyTemplate(trigger));
        String compiledSchema = new JAXPXPathEngine().evaluate(
                "//setProperty[@name='internalProperty_asyncValidationSchema']/constant",
                Input.fromString(xml).build());
        JsonNode expectedSchema = new ObjectMapper().readTree(
                "{\"type\":\"object\",\"description\":\"A & B < C\"}");

        assertEquals(expectedSchema, new ObjectMapper().readTree(compiledSchema));
    }

    private static Stream<Arguments> asyncApiValidationSchemaTestData() {
        String schemaWithXmlCharacters = "{\"type\":\"string\",\"description\":\"A & B < C\"}";
        String secondSchemaWithXmlCharacters = "{\"type\":\"object\",\"description\":\"D & E < F\"}";
        String schemaWithEntityText = "{\"type\":\"string\",\"description\":\"A &amp; B\"}";
        return Stream.of(
                Arguments.of("kafka", List.of(schemaWithXmlCharacters), List.of("A & B < C")),
                Arguments.of("amqp", List.of(schemaWithXmlCharacters), List.of("A & B < C")),
                Arguments.of("kafka", List.of(schemaWithXmlCharacters, secondSchemaWithXmlCharacters),
                        List.of("A & B < C", "D & E < F")),
                Arguments.of("amqp", List.of(schemaWithXmlCharacters, secondSchemaWithXmlCharacters),
                        List.of("A & B < C", "D & E < F")),
                Arguments.of("kafka", List.of(schemaWithEntityText), List.of("A &amp; B"))
        );
    }

    @ParameterizedTest
    @MethodSource("asyncApiValidationSchemaTestData")
    void preservesXmlCharactersInAsyncApiValidationSchemas(
            String protocol,
            List<String> schemas,
            List<String> descriptions
    ) throws IOException {
        Element element = readRootElement("/testData/input/builder/templates/async_api_trigger.yml");
        element.getProperties().put("integrationOperationProtocolType", protocol);
        element.getProperties().put("after", schemas.stream()
                .map(schema -> Map.of("schema", schema))
                .toList());

        String xml = wrap(templateService.applyTemplate(element));
        String compiledSchema = new JAXPXPathEngine().evaluate(
                "//setProperty[@name='internalProperty_asyncValidationSchema']/constant",
                Input.fromString(xml).build());
        JsonNode schemaNode = new ObjectMapper().readTree(compiledSchema);
        List<String> actualDescriptions = new ArrayList<>();
        if (schemas.size() == 1) {
            actualDescriptions.add(schemaNode.path("description").asText());
        } else {
            for (JsonNode schema : schemaNode.path("oneOf")) {
                actualDescriptions.add(schema.path("description").asText());
            }
        }

        assertEquals(descriptions, actualDescriptions);
    }

    @Test
    void preservesCdataTerminatorInServiceCallValidationSchema() throws IOException {
        Element element = readRootElement(
                "/testData/input/builder/templates/service_call_validation_without_handler.yml");
        element.getProperties().put("afterValidation", List.of(Map.of(
                "id", "200-application/json",
                "code", "200",
                "label", "200-application/json",
                "contentType", "application/json",
                "type", "responseValidation",
                "schema", "{\"type\":\"string\",\"description\":\"before ]]> between ]]> after\"}"
        )));

        String xml = wrap(templateService.applyTemplate(element));
        String compiledSchema = new JAXPXPathEngine().evaluate(
                "//setProperty[@name='internalProperty_validationSchema']/constant",
                Input.fromString(xml).build()).trim();

        assertEquals("before ]]> between ]]> after", new ObjectMapper().readTree(compiledSchema)
                .path("description").asText());
    }

    @Test
    void preservesCdataTerminatorInLegacyMapperMapping() throws IOException {
        Element element = readRootElement("/testData/input/builder/templates/mapper_cdata.yml");

        String xml = wrap(templateService.applyTemplate(element));
        String compiledMapping = new JAXPXPathEngine().evaluate(
                "//setProperty[@name='internalProperty_mappingConfig']/constant",
                Input.fromString(xml).build()).trim();

        assertEquals("before ]]> between ]]> after", new ObjectMapper().readTree(compiledMapping)
                .path("description").asText());
    }

    private Element readRootElement(String inputPath) throws IOException {
        return chainMapper.toEntity(yamlMapper.readValue(
                        TestUtils.getResourceFileContent(inputPath),
                        ChainDTO.class
                ))
                .getElements().stream()
                .filter(element -> element.getParent().isEmpty())
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Incorrect test data"));
    }

    private ImportChain mapImportedChain(String chainYaml) {
        ChainExternalEntity externalChain = yamlMapper.readValue(chainYaml, ChainExternalEntity.class);
        ChainModelMapper modelMapper = new ChainModelMapper(
                new ElementDescriptorHelper(libraryElementsService),
                new ChainElementPropertiesSubstitutor(new ObjectMapper()));
        return modelMapper.map(externalChain, null);
    }

    private static List<String> findDuplicateNodeIds(String routeXml) {
        Set<String> seen = new HashSet<>();
        List<String> duplicates = new ArrayList<>();
        for (Node id : new JAXPXPathEngine().selectNodes("//@id", Input.fromString(routeXml).build())) {
            if (!seen.add(id.getNodeValue())) {
                duplicates.add(id.getNodeValue());
            }
        }
        return duplicates;
    }

    private String wrap(String xml) {
        return new StringBuilder()
                .append("<route>")
                .append("\n")
                .append(xml)
                .append("</route>")
                .toString();
    }
}
