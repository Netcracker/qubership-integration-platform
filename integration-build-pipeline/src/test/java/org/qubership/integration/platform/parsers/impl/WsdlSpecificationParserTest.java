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

package org.qubership.integration.platform.parsers.impl;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.SpecificationSource;
import org.qubership.integration.platform.parsers.model.ParsedOperation;
import org.qubership.integration.platform.parsers.model.ParsedSystemModel;
import org.qubership.integration.platform.parsers.model.wsdl.WsdlEndpoint;
import org.qubership.integration.platform.parsers.model.wsdl.WsdlParseResult;
import org.qubership.integration.platform.parsers.resolvers.wsdl.WsdlVersionParser;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import javax.xml.XMLConstants;
import javax.xml.parsers.SAXParserFactory;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WsdlSpecificationParserTest {

    private static final String ORDER_CODE_XSD = """
            <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema" targetNamespace="urn:codes" xmlns:tns="urn:codes">
              <xs:simpleType name="OrderCode">
                <xs:restriction base="xs:string">
                  <xs:pattern value="A[0-9]+"/>
                  <xs:pattern value="B[0-9]+"/>
                </xs:restriction>
              </xs:simpleType>
              <xs:element name="code" type="tns:OrderCode"/>
            </xs:schema>
            """;
    private static final String ORDER_CODE_WSDL = """
            <definitions xmlns="http://schemas.xmlsoap.org/wsdl/" xmlns:soap="http://schemas.xmlsoap.org/wsdl/soap/"
              xmlns:tns="urn:codes" targetNamespace="urn:codes">
              <types>%s</types>
              <message name="LookupRequest"><part name="request" element="tns:code"/></message>
              <portType name="CodesPortType">
                <operation name="Lookup"><input message="tns:LookupRequest"/></operation>
              </portType>
              <binding name="CodesBinding" type="tns:CodesPortType">
                <soap:binding style="document" transport="http://schemas.xmlsoap.org/soap/http"/>
                <operation name="Lookup"><soap:operation soapAction="Lookup"/><input><soap:body use="literal"/></input></operation>
              </binding>
              <service name="CodesService"><port name="CodesPort" binding="tns:CodesBinding">
                <soap:address location="http://example.org/codes"/>
              </port></service>
            </definitions>
            """.formatted(ORDER_CODE_XSD);

    private static final String HELLO_WSDL = """
            <?xml version="1.0" encoding="UTF-8"?>
            <definitions xmlns="http://schemas.xmlsoap.org/wsdl/"
                         xmlns:soap="http://schemas.xmlsoap.org/wsdl/soap/"
                         xmlns:tns="http://example.com/hello"
                         xmlns:xsd="http://www.w3.org/2001/XMLSchema"
                         targetNamespace="http://example.com/hello"
                         name="HelloService">
              <message name="sayHelloRequest">
                <part name="firstName" type="xsd:string"/>
              </message>
              <message name="sayHelloResponse">
                <part name="greeting" type="xsd:string"/>
              </message>
              <portType name="HelloPortType">
                <operation name="sayHello">
                  <input message="tns:sayHelloRequest"/>
                  <output message="tns:sayHelloResponse"/>
                </operation>
              </portType>
              <binding name="HelloBinding" type="tns:HelloPortType">
                <soap:binding style="document" transport="http://schemas.xmlsoap.org/soap/http"/>
                <operation name="sayHello">
                  <soap:operation soapAction="sayHello"/>
                  <input><soap:body use="literal"/></input>
                  <output><soap:body use="literal"/></output>
                </operation>
              </binding>
              <service name="HelloService">
                <port name="HelloPort" binding="tns:HelloBinding">
                  <soap:address location="http://example.com/hello"/>
                </port>
              </service>
            </definitions>
            """;

    private WsdlSpecificationParser parser;

    @BeforeEach
    void setUp() throws Exception {
        SAXParserFactory factory = SAXParserFactory.newDefaultInstance();
        factory.setValidating(false);
        factory.setXIncludeAware(false);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        parser = new WsdlSpecificationParser(new WsdlVersionParser(factory));
    }

    @Test
    void readsTransitiveSchemaWithXmlBaseOnUploadAndReopen() {
        WsdlSpecificationParser parser = new WsdlSpecificationParser(new WsdlVersionParser(SAXParserFactory.newDefaultInstance()));
        List<SpecificationSource> sources = List.of(
                new SpecificationSource("codes.wsdl", """
                        <definitions xmlns="http://schemas.xmlsoap.org/wsdl/" xmlns:soap="http://schemas.xmlsoap.org/wsdl/soap/"
                          xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:tns="urn:codes" targetNamespace="urn:codes">
                          <types>
                            <xs:schema targetNamespace="urn:codes">
                              <xs:include schemaLocation="types/outer.xsd"/>
                            </xs:schema>
                          </types>
                          <message name="LookupRequest"><part name="request" element="tns:lookup"/></message>
                          <portType name="CodesPortType">
                            <operation name="Lookup"><input message="tns:LookupRequest"/></operation>
                          </portType>
                          <binding name="CodesBinding" type="tns:CodesPortType">
                            <soap:binding style="document" transport="http://schemas.xmlsoap.org/soap/http"/>
                            <operation name="Lookup"><soap:operation soapAction="Lookup"/><input><soap:body use="literal"/></input></operation>
                          </binding>
                          <service name="CodesService"><port name="CodesPort" binding="tns:CodesBinding">
                            <soap:address location="http://example.org/codes"/>
                          </port></service>
                        </definitions>
                        """, true),
                new SpecificationSource("types/outer.xsd", """
                        <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:tns="urn:codes" targetNamespace="urn:codes">
                          <xs:include xml:base="nested/" schemaLocation="field%20types.xsd"/>
                          <xs:element name="lookup" type="tns:Lookup"/>
                        </xs:schema>
                        """, false),
                new SpecificationSource("types/nested/field types.xsd", """
                        <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema" targetNamespace="urn:codes">
                          <xs:complexType name="Lookup">
                            <xs:sequence><xs:element name="code" type="xs:string"/></xs:sequence>
                          </xs:complexType>
                        </xs:schema>
                        """, false),
                new SpecificationSource("README.md", "Example WSDL", false));
        ParsedOperation uploaded = parser.parseSpecification("codes", sources, ignored -> { }).getOperations().getFirst();
        ParsedOperation reopened = parser.parseStoredSpecification(sources).getOperations().getFirst();
        String codeType = "/definitions/Type_urn_codes_Lookup/properties/code/type";

        assertEquals("string", uploaded.getRequestSchema().get("application/xml").at(codeType).asText());
        assertEquals("string", reopened.getRequestSchema().get("application/xml").at(codeType).asText());
    }

    @Test
    @Disabled("SOAP conversion still copies XML-only patterns into JSON Schema")
    void doesNotCopyXmlOnlyPatternsIntoJsonSchema() {
        String wsdl = ORDER_CODE_WSDL.replace("A[0-9]+", "\\i\\c*").replace("B[0-9]+", "[a-z-[aeiou]]+");
        List<SpecificationSource> sources = List.of(new SpecificationSource("codes.wsdl", wsdl, true));
        JsonNode schema = parser.parseStoredSpecification(sources).getOperations().getFirst()
                .getRequestSchema().get("application/xml");
        JsonNode code = schema.at("/definitions/Type_urn_codes_OrderCode");
        assertTrue(code.isObject());
        assertTrue(code.findValuesAsText("pattern").stream()
                .noneMatch(List.of("\\i\\c*", "[a-z-[aeiou]]+")::contains));
    }

    @Test
    void exposesBothAlternativePatternsFromOneXsdRestriction() {
        List<SpecificationSource> sources = List.of(new SpecificationSource("codes.wsdl", ORDER_CODE_WSDL, true));
        JsonNode schema = parser.parseStoredSpecification(sources).getOperations().getFirst()
                .getRequestSchema().get("application/xml");

        assertEquals(List.of("A[0-9]+", "B[0-9]+"),
                schema.at("/definitions/Type_urn_codes_OrderCode/anyOf").findValuesAsText("pattern"));
    }

    @Test
    void extractsOperationsFromWsdlV1() {
        SpecificationSource mainSource = new SpecificationSource("hello.wsdl", HELLO_WSDL);

        WsdlParseResult result = parser.parse(List.of(mainSource), mainSource);

        List<ParsedOperation> operations = result.systemModel().getOperations();
        assertEquals(1, operations.size());
        assertEquals("sayHello", operations.get(0).getName());
        assertEquals("POST", operations.get(0).getMethod());
        assertEquals("string", operations.getFirst().getRequestSchema().get("application/xml")
                .at("/properties/firstName/type").asText());
        assertEquals("string", operations.getFirst().getResponseSchemas().get("200")
                .at("/application~1xml/properties/greeting/type").asText());
    }

    @Test
    void retainsRequiredFieldsThroughAnEmptyBaseExtension() {
        SpecificationSource wsdl = new SpecificationSource("hello.wsdl", HELLO_WSDL.replace(
                "<message name=\"sayHelloRequest\">",
                """
                 <types>
                  <xsd:schema targetNamespace="http://example.com/hello">
                    <xsd:include schemaLocation="request.xsd"/>
                  </xsd:schema>
                 </types>
                 <message name="sayHelloRequest">
                 """).replace("<part name=\"firstName\" type=\"xsd:string\"/>",
                "<part name=\"request\" type=\"tns:DerivedRequest\"/>"), true);
        SpecificationSource schema = new SpecificationSource("request.xsd", """
                <xsd:schema xmlns:xsd="http://www.w3.org/2001/XMLSchema"
                            xmlns:tns="http://example.com/hello" targetNamespace="http://example.com/hello">
                  <xsd:complexType name="BaseRequest">
                    <xsd:sequence><xsd:element name="accountId" type="xsd:int"/></xsd:sequence>
                  </xsd:complexType>
                  <xsd:complexType name="IntermediateRequest">
                    <xsd:complexContent><xsd:extension base="tns:BaseRequest"/></xsd:complexContent>
                  </xsd:complexType>
                  <xsd:complexType name="DerivedRequest">
                    <xsd:complexContent><xsd:extension base="tns:IntermediateRequest">
                      <xsd:sequence><xsd:element name="displayName" type="xsd:string"/></xsd:sequence>
                    </xsd:extension></xsd:complexContent>
                  </xsd:complexType>
                </xsd:schema>
                """);

        JsonNode request = parser.parseStoredSpecification(List.of(wsdl, schema)).getOperations().getFirst()
                .getRequestSchema().get("application/xml");
        JsonNode derived = request.at(request.at("/properties/request/$ref").asText().substring(1));

        assertEquals("integer", derived.at("/properties/accountId/type").asText());
        assertEquals("string", derived.at("/properties/displayName/type").asText());
        assertTrue(derived.path("required").valueStream().anyMatch(name -> "accountId".equals(name.asText())));
    }

    @Test
    void readsRequiredAndOptionalFieldsFromNamedGroups() {
        String schema = """
                <types>
                  <xsd:schema targetNamespace="http://example.com/hello">
                    <xsd:group name="CustomerFields">
                      <xsd:sequence><xsd:element name="firstName" type="xsd:string"/></xsd:sequence>
                    </xsd:group>
                    <xsd:group name="OptionalFields">
                      <xsd:sequence><xsd:element name="age" type="xsd:int"/></xsd:sequence>
                    </xsd:group>
                    <xsd:element name="Customer">
                      <xsd:complexType><xsd:sequence>
                        <xsd:group ref="tns:CustomerFields"/>
                        <xsd:group ref="tns:OptionalFields" minOccurs="0"/>
                      </xsd:sequence></xsd:complexType>
                    </xsd:element>
                  </xsd:schema>
                </types>
                """;
        SpecificationSource source = new SpecificationSource("hello.wsdl", HELLO_WSDL
                .replace("<message name=\"sayHelloRequest\">", schema + "<message name=\"sayHelloRequest\">")
                .replace("<part name=\"firstName\" type=\"xsd:string\"/>", "<part name=\"customer\" element=\"tns:Customer\"/>"), true);

        JsonNode request = parser.parseStoredSpecification(List.of(source)).getOperations().getFirst()
                .getRequestSchema().get("application/xml");
        String ref = request.at("/properties/Customer/$ref").asText();
        JsonNode customer = request.at(ref.substring(1));
        assertEquals("string", customer.at("/properties/firstName/type").asText());
        assertEquals("integer", customer.at("/properties/age/type").asText());
        assertEquals("firstName", customer.at("/required/0").asText());
        assertEquals(1, customer.path("required").size());
    }

    @Test
    void importsWsdlWithAnUnrelatedReadme() {
        SpecificationSource wsdl = new SpecificationSource("hello.wsdl", HELLO_WSDL, true);
        SpecificationSource readme = new SpecificationSource("README.md", "Hello service");
        ParsedSystemModel model = parser.parseSpecification("hello", List.of(wsdl, readme), ignored -> { });
        assertEquals(List.of("sayHello"), model.getOperations().stream().map(ParsedOperation::getName).toList());
    }

    @Test
    void importsWsdlWithAnEncodedSoapActionBesideAReadme() {
        SpecificationSource wsdl = new SpecificationSource("hello.wsdl", HELLO_WSDL.replace("soapAction=\"sayHello\"", "soapAction=\"say%20Hello\""), true);
        List<SpecificationSource> sources = List.of(wsdl, new SpecificationSource("README.md", "Hello service"));

        ParsedSystemModel model = assertDoesNotThrow(() -> parser.parseStoredSpecification(sources));

        assertEquals(List.of("sayHello"), model.getOperations().stream().map(ParsedOperation::getName).toList());
    }

    @Test
    void readsStoredWsdlWithAnUnusedMissingSchema() {
        SpecificationSource wsdl = new SpecificationSource("hello.wsdl", HELLO_WSDL, true);
        SpecificationSource unused = new SpecificationSource("unused.xsd", null);
        ParsedOperation operation = parser.parseStoredSpecification(List.of(wsdl, unused)).getOperations().getFirst();
        assertEquals("string", operation.getRequestSchema().get("application/xml").at("/properties/firstName/type").asText());
    }

    @Test
    void readsStoredWsdlV2WithAnUnusedMissingSchema() {
        SpecificationSource wsdl = new SpecificationSource("hello.wsdl", """
                <description xmlns="http://www.w3.org/ns/wsdl"
                             xmlns:soap="http://www.w3.org/ns/wsdl/soap"
                             xmlns:xsd="http://www.w3.org/2001/XMLSchema"
                             xmlns:tns="http://example.com/hello"
                             targetNamespace="http://example.com/hello">
                  <types>
                    <xsd:schema targetNamespace="http://example.com/hello">
                      <xsd:element name="firstName" type="xsd:string"/>
                    </xsd:schema>
                  </types>
                  <interface name="HelloInterface">
                    <operation name="sayHello" pattern="http://www.w3.org/ns/wsdl/in-only">
                      <input messageLabel="In" element="tns:firstName"/>
                    </operation>
                  </interface>
                  <binding name="HelloBinding" interface="tns:HelloInterface"
                           type="http://www.w3.org/ns/wsdl/soap"
                           soap:protocol="http://www.w3.org/2003/05/soap/bindings/HTTP/">
                    <operation ref="tns:sayHello"/>
                  </binding>
                  <service name="HelloService" interface="tns:HelloInterface">
                    <endpoint name="HelloEndpoint" binding="tns:HelloBinding" address="http://example.com/hello"/>
                  </service>
                </description>
                """, true);
        SpecificationSource unused = new SpecificationSource("unused.xsd", null);

        ParsedOperation operation = parser.parseStoredSpecification(List.of(wsdl, unused)).getOperations().getFirst();

        JsonNode requestSchema = operation.getRequestSchema().get("application/xml");
        assertEquals("string", requestSchema.at("/definitions/Element_http_example_com_hello_firstName/type").asText());
    }

    @Test
    void surfacesServiceEndpointsForEnvironmentResolution() {
        SpecificationSource mainSource = new SpecificationSource("hello.wsdl", HELLO_WSDL);

        WsdlParseResult result = parser.parse(List.of(mainSource), mainSource);

        assertEquals(1, result.endpoints().size());
        WsdlEndpoint endpoint = result.endpoints().get(0);
        assertEquals("HelloPort", endpoint.name());
        assertEquals("http://example.com/hello", endpoint.address());
    }

    @Test
    void leavesEndpointAddressUnvalidated() {
        SpecificationSource mainSource = new SpecificationSource("hello.wsdl", HELLO_WSDL);

        WsdlParseResult result = parser.parse(List.of(mainSource), mainSource);

        assertTrue(result.endpoints().stream().allMatch(endpoint -> endpoint.address() != null));
    }

    @Test
    void materializesSourceWithNormalNameInsideWorkingDirectory() throws Exception {
        Path workingDir = Files.createTempDirectory("wsdl-test-");
        try {
            SpecificationSource source = new SpecificationSource("greeting.wsdl", HELLO_WSDL);

            Map<SpecificationSource, URI> materialized = WsdlSourceFiles.materializeSources(List.of(source), workingDir);

            assertEquals(1, materialized.size());
            Path written = Path.of(materialized.get(source));
            assertTrue(written.startsWith(workingDir));
            assertEquals(HELLO_WSDL, Files.readString(written));
        } finally {
            deleteRecursively(workingDir);
        }
    }

    @Test
    void wsdlV2ResolvesIncludedXsdFromRelativeAbsoluteAndFileUriLocations() {
        String xsd = """
                <?xml version="1.0" encoding="UTF-8"?>
                <xsd:schema xmlns:xsd="http://www.w3.org/2001/XMLSchema"
                            targetNamespace="http://example.com/hello"
                            xmlns:tns="http://example.com/hello"
                            elementFormDefault="qualified">
                  <xsd:element name="SayHelloRequest">
                    <xsd:complexType>
                      <xsd:sequence>
                        <xsd:element name="firstName" type="xsd:string"/>
                        <xsd:element name="lastName" type="xsd:string"/>
                      </xsd:sequence>
                    </xsd:complexType>
                  </xsd:element>
                  <xsd:element name="SayHelloResponse">
                    <xsd:complexType>
                      <xsd:sequence>
                        <xsd:element name="greeting" type="xsd:string"/>
                      </xsd:sequence>
                    </xsd:complexType>
                  </xsd:element>
                </xsd:schema>
                """;
        for (String schemaLocation : List.of(
                "message-types.xsd",
                "/contract-assets/message-types.xsd",
                "file:///contract-assets/message-types.xsd")) {
            String wsdl2 = """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <description xmlns="http://www.w3.org/ns/wsdl"
                                 xmlns:wsoap="http://www.w3.org/ns/wsdl/soap"
                                 xmlns:tns="http://example.com/hello"
                                 xmlns:xsd="http://www.w3.org/2001/XMLSchema"
                                 targetNamespace="http://example.com/hello">
                      <types>
                        <xsd:schema targetNamespace="http://example.com/hello">
                          <xsd:include schemaLocation="%s"/>
                        </xsd:schema>
                      </types>
                      <interface name="HelloInterface">
                        <operation name="sayHello" pattern="http://www.w3.org/ns/wsdl/in-out">
                          <input element="tns:SayHelloRequest"/>
                          <output element="tns:SayHelloResponse"/>
                        </operation>
                      </interface>
                      <binding name="HelloBinding" interface="tns:HelloInterface"
                               type="http://www.w3.org/ns/wsdl/soap"
                               wsoap:protocol="http://www.w3.org/2003/05/soap/bindings/HTTP/">
                        <operation ref="tns:sayHello"/>
                      </binding>
                      <service name="HelloService" interface="tns:HelloInterface">
                        <endpoint name="HelloEndpoint" binding="tns:HelloBinding"
                                  address="http://example.com/hello"/>
                      </service>
                    </description>
                    """.formatted(schemaLocation);
            SpecificationSource main = new SpecificationSource("hello.wsdl", wsdl2, true);
            SpecificationSource types = new SpecificationSource("message-types.xsd", xsd, false);

            ParsedSystemModel result = parser.parseStoredSpecification(List.of(main, types));
            ParsedOperation operation = result.getOperations().getFirst();

            JsonNode request = operation.getRequestSchema().get("application/xml");
            String requestRef = request.at("/properties/SayHelloRequest/$ref").asText();
            JsonNode requestBody = requestRef.isEmpty() ? request.at("/properties/SayHelloRequest") : request.at(requestRef.substring(1));
            assertEquals("object", requestBody.at("/type").asText(), schemaLocation);
            assertEquals("string", requestBody.at("/properties/firstName/type").asText(), schemaLocation);
            assertEquals("string", requestBody.at("/properties/lastName/type").asText(), schemaLocation);

            JsonNode response = operation.getResponseSchemas().get("200").get("application/xml");
            String responseRef = response.at("/properties/SayHelloResponse/$ref").asText();
            JsonNode responseBody = responseRef.isEmpty() ? response.at("/properties/SayHelloResponse") : response.at(responseRef.substring(1));
            assertEquals("object", responseBody.at("/type").asText(), schemaLocation);
            assertEquals("string", responseBody.at("/properties/greeting/type").asText(), schemaLocation);
        }
    }

    @Test
    void rejectsSourceNameThatEscapesWorkingDirectory() throws Exception {
        Path workingDir = Files.createTempDirectory("wsdl-test-");
        try {
            SpecificationSource escaping = new SpecificationSource("../evil.wsdl", HELLO_WSDL);

            SpecificationParserException thrown = assertThrows(SpecificationParserException.class,
                    () -> WsdlSourceFiles.materializeSources(List.of(escaping), workingDir));

            assertTrue(thrown.getMessage().contains("evil.wsdl"));
            assertTrue(Files.notExists(workingDir.getParent().resolve("evil.wsdl")));
        } finally {
            deleteRecursively(workingDir);
        }
    }

    @Test
    void omitsDisabledNamedGroupAndInlineParticlesWithMaxOccursZero() {
        String wsdl = """
                <wsdl:definitions xmlns:wsdl="http://schemas.xmlsoap.org/wsdl/"
                                  xmlns:soap="http://schemas.xmlsoap.org/wsdl/soap/"
                                  xmlns:xsd="http://www.w3.org/2001/XMLSchema"
                                  xmlns:tns="http://example.com/payments"
                                  targetNamespace="http://example.com/payments">
                  <wsdl:types>
                    <xsd:schema targetNamespace="http://example.com/payments">
                      <xsd:group name="DisabledFields">
                        <xsd:sequence>
                          <xsd:element name="disabledAmount" type="xsd:int"/>
                        </xsd:sequence>
                      </xsd:group>
                      <xsd:group name="EnabledFields">
                        <xsd:sequence>
                          <xsd:element name="enabledAmount" type="xsd:int"/>
                        </xsd:sequence>
                      </xsd:group>
                      <xsd:element name="Payment">
                        <xsd:complexType>
                          <xsd:sequence>
                            <xsd:group ref="tns:DisabledFields" minOccurs="0" maxOccurs="0"/>
                            <xsd:group ref="tns:EnabledFields" minOccurs="1" maxOccurs="1"/>
                            <xsd:sequence minOccurs="0" maxOccurs="0">
                              <xsd:element name="disabledInline" type="xsd:string"/>
                            </xsd:sequence>
                            <xsd:element name="disabledElement" type="xsd:string" minOccurs="0" maxOccurs="0"/>
                          </xsd:sequence>
                        </xsd:complexType>
                      </xsd:element>
                    </xsd:schema>
                  </wsdl:types>
                  <wsdl:message name="PayRequest">
                    <wsdl:part name="body" element="tns:Payment"/>
                  </wsdl:message>
                  <wsdl:portType name="PaymentsPortType">
                    <wsdl:operation name="Pay">
                      <wsdl:input message="tns:PayRequest"/>
                    </wsdl:operation>
                  </wsdl:portType>
                  <wsdl:binding name="PaymentsBinding" type="tns:PaymentsPortType">
                    <soap:binding style="document" transport="http://schemas.xmlsoap.org/soap/http"/>
                    <wsdl:operation name="Pay">
                      <soap:operation soapAction="Pay"/>
                      <wsdl:input><soap:body use="literal"/></wsdl:input>
                    </wsdl:operation>
                  </wsdl:binding>
                  <wsdl:service name="PaymentsService">
                    <wsdl:port name="PaymentsPort" binding="tns:PaymentsBinding">
                      <soap:address location="http://example.com/payments"/>
                    </wsdl:port>
                  </wsdl:service>
                </wsdl:definitions>
                """;
        ParsedSystemModel parsed = parser.parseStoredSpecification(List.of(new SpecificationSource("payments.wsdl", wsdl, true)));
        JsonNode request = parsed.getOperations().getFirst().getRequestSchema().get("application/xml");
        String ref = request.at("/properties/Payment/$ref").asText();
        JsonNode paymentBody = ref.isEmpty() ? request.at("/properties/Payment") : request.at(ref.substring(1));

        assertEquals("integer", paymentBody.at("/properties/enabledAmount/type").asText());
        assertTrue(paymentBody.at("/properties/disabledAmount").isMissingNode());
        assertTrue(paymentBody.at("/properties/disabledInline").isMissingNode());
        assertTrue(paymentBody.at("/properties/disabledElement").isMissingNode());
    }

    @Test
    void representsRepeatedNamedGroupsAndInlineSequencesAsArrays() {
        String wsdl = """
                <wsdl:definitions xmlns:wsdl="http://schemas.xmlsoap.org/wsdl/"
                                  xmlns:soap="http://schemas.xmlsoap.org/wsdl/soap/"
                                  xmlns:xsd="http://www.w3.org/2001/XMLSchema"
                                  xmlns:tns="http://example.com/payments"
                                  targetNamespace="http://example.com/payments">
                  <wsdl:types>
                    <xsd:schema targetNamespace="http://example.com/payments">
                      <xsd:group name="PaymentFields">
                        <xsd:sequence>
                          <xsd:element name="groupAmount" type="xsd:int"/>
                        </xsd:sequence>
                      </xsd:group>
                      <xsd:group name="NestedFields">
                        <xsd:sequence>
                          <xsd:element name="nestedAmount" type="xsd:int"/>
                        </xsd:sequence>
                      </xsd:group>
                      <xsd:element name="Payment">
                        <xsd:complexType>
                          <xsd:sequence>
                            <xsd:group ref="tns:PaymentFields" maxOccurs="2"/>
                            <xsd:sequence maxOccurs="2">
                              <xsd:element name="inlineAmount" type="xsd:int"/>
                            </xsd:sequence>
                            <xsd:sequence maxOccurs="2">
                              <xsd:group ref="tns:NestedFields" maxOccurs="3"/>
                            </xsd:sequence>
                            <xsd:element name="elementAmount" type="xsd:int" maxOccurs="2"/>
                          </xsd:sequence>
                        </xsd:complexType>
                      </xsd:element>
                    </xsd:schema>
                  </wsdl:types>
                  <wsdl:message name="PayRequest">
                    <wsdl:part name="body" element="tns:Payment"/>
                  </wsdl:message>
                  <wsdl:portType name="PaymentsPortType">
                    <wsdl:operation name="Pay">
                      <wsdl:input message="tns:PayRequest"/>
                    </wsdl:operation>
                  </wsdl:portType>
                  <wsdl:binding name="PaymentsBinding" type="tns:PaymentsPortType">
                    <soap:binding style="document" transport="http://schemas.xmlsoap.org/soap/http"/>
                    <wsdl:operation name="Pay">
                      <soap:operation soapAction="Pay"/>
                      <wsdl:input><soap:body use="literal"/></wsdl:input>
                    </wsdl:operation>
                  </wsdl:binding>
                  <wsdl:service name="PaymentsService">
                    <wsdl:port name="PaymentsPort" binding="tns:PaymentsBinding">
                      <soap:address location="http://example.com/payments"/>
                    </wsdl:port>
                  </wsdl:service>
                </wsdl:definitions>
                """;
        ParsedSystemModel parsed = parser.parseStoredSpecification(List.of(new SpecificationSource("payments.wsdl", wsdl, true)));
        JsonNode request = parsed.getOperations().getFirst().getRequestSchema().get("application/xml");
        String ref = request.at("/properties/Payment/$ref").asText();
        JsonNode paymentBody = ref.isEmpty() ? request.at("/properties/Payment") : request.at(ref.substring(1));

        for (String field : List.of("groupAmount", "inlineAmount", "elementAmount")) {
            JsonNode schema = paymentBody.at("/properties/" + field);
            assertEquals("array", schema.at("/type").asText(), field);
            assertEquals("integer", schema.at("/items/type").asText(), field);
            assertEquals(1, schema.at("/minItems").asInt(), field);
            assertEquals(2, schema.at("/maxItems").asInt(), field);
        }
        JsonNode nestedSchema = paymentBody.at("/properties/nestedAmount");
        assertEquals("array", nestedSchema.at("/type").asText());
        assertEquals("integer", nestedSchema.at("/items/type").asText());
        assertEquals(1, nestedSchema.at("/minItems").asInt());
        assertEquals(6, nestedSchema.at("/maxItems").asInt());
    }

    private static void deleteRecursively(Path directory) throws Exception {
        if (Files.notExists(directory)) {
            return;
        }
        try (var paths = Files.walk(directory)) {
            paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (java.io.IOException ignored) {
                    // best-effort cleanup of the temporary directory
                }
            });
        }
    }
}
