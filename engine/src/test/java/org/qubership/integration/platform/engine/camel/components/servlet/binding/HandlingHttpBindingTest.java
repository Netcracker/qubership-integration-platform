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

package org.qubership.integration.platform.engine.camel.components.servlet.binding;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.apache.camel.Exchange;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.spring.SpringCamelContext;
import org.apache.camel.support.DefaultExchange;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.engine.camel.components.servlet.ServletCustomFilterStrategy;
import org.qubership.integration.platform.engine.camel.context.propagation.ContextPropsProvider;
import org.qubership.integration.platform.engine.camel.converters.JacksonFallbackDispatcher;
import org.qubership.integration.platform.engine.configuration.MapperConfiguration;
import org.qubership.integration.platform.engine.model.constants.CamelConstants;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.BeanProperty;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.annotation.JsonNaming;
import tools.jackson.databind.annotation.JsonSerialize;
import tools.jackson.databind.ser.std.StdSerializer;
import tools.jackson.databind.util.RawValue;

import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.sql.Time;
import java.sql.Timestamp;
import java.util.Calendar;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class HandlingHttpBindingTest {

    static class LegacyAcronymBean {
        public String getID() {
            return "id-value";
        }

        public String getURL() {
            return "url-value";
        }

        public String getNote() {
            return "kept";
        }
    }

    static class AccessorNamesBean {
        public String getURLValue() {
            return "url";
        }

        public String getFullName() {
            return "name";
        }

        @JsonProperty("ID")
        public String getID() {
            return "explicit";
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    static class SnakeCaseAccessorBean {
        public String getURLValueCode() {
            return "code";
        }
    }

    static class QuotedInvoiceSerializer extends StdSerializer<Long> {
        QuotedInvoiceSerializer() {
            super(Long.class);
        }

        @Override
        public void serialize(Long value, JsonGenerator generator, SerializationContext context) {
            generator.writeString(value.toString());
        }
    }

    static class ContextualStringSerializer extends StdSerializer<String> {
        private final String propertyName;

        ContextualStringSerializer() {
            this("uncontextualized");
        }

        private ContextualStringSerializer(String propertyName) {
            super(String.class);
            this.propertyName = propertyName;
        }

        @Override
        public ValueSerializer<?> createContextual(SerializationContext context, BeanProperty property) {
            return new ContextualStringSerializer(property.getName());
        }

        @Override
        public void serialize(String value, JsonGenerator generator, SerializationContext context) {
            generator.writeString(propertyName + ":" + value);
        }
    }

    static class ContextualResponse {
        @JsonSerialize(using = ContextualStringSerializer.class)
        public String primary = "value";

        @JsonSerialize(using = ContextualStringSerializer.class)
        public String secondary = "value";
    }

    static class ProviderResponseSerializer extends StdSerializer<Object> {
        ProviderResponseSerializer() {
            super(Object.class);
        }

        @Override
        public void serialize(Object value, JsonGenerator generator, SerializationContext context) {
            generator.writeStartObject();
            generator.writeName("nested");
            context.writeValue(generator, new SerializedResponse());
            generator.writeEndObject();
        }
    }

    @JsonSerialize(using = ProviderResponseSerializer.class)
    static class ProviderResponse {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    static class SerializedResponse {
        public String fullName = "Ada Lovelace";

        @JsonSerialize(using = QuotedInvoiceSerializer.class)
        public long invoiceId = 9007199254740993L;
    }

    enum NamedValue {
        @JsonProperty("custom")
        VALUE
    }

    @Test
    void writesDatesAsTimestampsExceptSqlTime() throws Exception {
        TimeZone original = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        try {
            HandlingHttpBinding binding = new HandlingHttpBinding(
                    new ServletCustomFilterStrategy(new ContextPropsProvider()), new MapperConfiguration().objectMapper());
            Calendar calendar = Calendar.getInstance();
            calendar.setTimeInMillis(1000);
            Time time = new Time(1000);
            Exchange exchange = new DefaultExchange(new DefaultCamelContext());
            exchange.getMessage().setBody(Map.of("date", new Date(1000), "timestamp", new Timestamp(1000),
                    "calendar", calendar, "time", time));
            MockHttpServletResponse response = new MockHttpServletResponse();
            binding.writeResponse(exchange, response);
            tools.jackson.databind.JsonNode json = new ObjectMapper().readTree(response.getContentAsString());
            assertEquals(1000, json.get("date").asLong());
            assertEquals(1000, json.get("timestamp").asLong());
            assertEquals(1000, json.get("calendar").asLong());
            assertEquals(new tools.jackson.databind.ObjectMapper().readTree(
                    new tools.jackson.databind.ObjectMapper().writeValueAsString(time)).asText(),
                    json.get("time").asString());
            assertEquals(true, json.get("time").isString());
        } finally {
            TimeZone.setDefault(original);
        }
    }

    @Test
    void writesEnumNamesAndFiltersEnumKeys() throws Exception {
        HandlingHttpBinding binding = new HandlingHttpBinding(
                new ServletCustomFilterStrategy(new ContextPropsProvider()), new MapperConfiguration().objectMapper());
        Map<Object, Object> body = new LinkedHashMap<>();
        body.put(HttpStatus.OK, "remove");
        body.put("status", HttpStatus.OK);
        body.put("annotated", NamedValue.VALUE);
        Exchange exchange = new DefaultExchange(new DefaultCamelContext());
        exchange.getMessage().setBody(body);
        MockHttpServletResponse response = new MockHttpServletResponse();
        binding.writeResponse(exchange, response);
        ObjectMapper parser = new ObjectMapper();
        assertEquals(parser.readTree("{\"OK\":\"remove\",\"status\":\"OK\",\"annotated\":\"custom\"}"),
                parser.readTree(response.getContentAsString()));
        exchange.getMessage().setBody(body);
        exchange.setProperty(CamelConstants.Properties.RESPONSE_FILTER_EXCLUDE_FIELDS, "OK");
        MockHttpServletResponse filtered = new MockHttpServletResponse();
        binding.writeResponse(exchange, filtered);
        assertEquals(parser.readTree("{\"status\":\"OK\",\"annotated\":\"custom\"}"),
                parser.readTree(filtered.getContentAsString()));
    }

    @Test
    void writesCharacterArraysLikeStrings() throws Exception {
        HandlingHttpBinding binding = new HandlingHttpBinding(
                new ServletCustomFilterStrategy(new ContextPropsProvider()), new MapperConfiguration().objectMapper());
        assertAll(List.of("plain text", "{\"id\":1,\"name\":\"A\"}").stream().map(text -> () -> {
            MockHttpServletResponse stringResponse = new MockHttpServletResponse();
            MockHttpServletResponse arrayResponse = new MockHttpServletResponse();
            Exchange stringExchange = new DefaultExchange(new DefaultCamelContext());
            Exchange arrayExchange = new DefaultExchange(new DefaultCamelContext());
            stringExchange.getMessage().setBody(text);
            arrayExchange.getMessage().setBody(text.toCharArray());
            if (text.startsWith("{")) {
                stringExchange.setProperty(CamelConstants.Properties.RESPONSE_FILTER_EXCLUDE_FIELDS, "id");
                arrayExchange.setProperty(CamelConstants.Properties.RESPONSE_FILTER_EXCLUDE_FIELDS, "id");
            }
            binding.writeResponse(stringExchange, stringResponse);
            binding.writeResponse(arrayExchange, arrayResponse);
            if (text.startsWith("{")) {
                ObjectMapper parser = new ObjectMapper();
                assertEquals(parser.readTree("{\"name\":\"A\"}"), parser.readTree(stringResponse.getContentAsString()));
                assertEquals(parser.readTree(stringResponse.getContentAsString()), parser.readTree(arrayResponse.getContentAsString()));
            } else {
                assertEquals(text, stringResponse.getContentAsString());
                assertEquals(stringResponse.getContentAsString(), arrayResponse.getContentAsString());
            }
        }));
    }

    @Test
    void writesRemainingBufferBytesForSuccessAndFailure() throws Exception {
        HandlingHttpBinding binding = new HandlingHttpBinding(
                new ServletCustomFilterStrategy(new ContextPropsProvider()), new MapperConfiguration().objectMapper());
        byte[] content = "secretHItrailing".getBytes(StandardCharsets.UTF_8);
        for (boolean direct : new boolean[]{false, true}) {
            for (boolean failed : new boolean[]{false, true}) {
                ByteBuffer buffer = direct ? ByteBuffer.allocateDirect(content.length) : ByteBuffer.allocate(content.length);
                buffer.put(content).position(6).limit(8);
                Exchange exchange = new DefaultExchange(new DefaultCamelContext());
                exchange.getMessage().setBody(buffer);
                if (failed) {
                    exchange.getMessage().setHeader(Exchange.HTTP_RESPONSE_CODE, 503);
                    exchange.setException(new IllegalStateException("script failure"));
                }
                MockHttpServletResponse response = new MockHttpServletResponse();
                binding.writeResponse(exchange, response);
                assertArrayEquals("HI".getBytes(StandardCharsets.UTF_8), response.getContentAsByteArray());
                assertEquals(failed ? 503 : 200, response.getStatus());
                assertEquals(6, buffer.position());
                assertEquals(8, buffer.limit());
            }
        }
    }

    @Test
    void writesEmptyRemainingBuffer() throws Exception {
        HandlingHttpBinding binding = new HandlingHttpBinding(
                new ServletCustomFilterStrategy(new ContextPropsProvider()), new MapperConfiguration().objectMapper());
        ByteBuffer buffer = ByteBuffer.wrap("secret".getBytes(StandardCharsets.UTF_8));
        buffer.position(buffer.limit());
        Exchange exchange = new DefaultExchange(new DefaultCamelContext());
        exchange.getMessage().setBody(buffer);
        MockHttpServletResponse response = new MockHttpServletResponse();
        binding.writeResponse(exchange, response);
        assertArrayEquals(new byte[0], response.getContentAsByteArray());
        assertEquals(6, buffer.position());
        assertEquals(6, buffer.limit());
    }

    @Test
    void writesMapBodyAsJson() throws Exception {
        HandlingHttpBinding binding = new HandlingHttpBinding(
                new ServletCustomFilterStrategy(new ContextPropsProvider()), new ObjectMapper());
        Exchange exchange = new DefaultExchange(new DefaultCamelContext());
        exchange.getMessage().setBody(Map.of("key", "value"));
        MockHttpServletResponse response = new MockHttpServletResponse();

        binding.writeResponse(exchange, response);

        assertEquals("{\"key\":\"value\"}", response.getContentAsString());
        assertNull(response.getContentType());
    }

    @Test
    void preservesResponseSerializationWithJackson3Types() throws Exception {
        HandlingHttpBinding binding = new HandlingHttpBinding(
                new ServletCustomFilterStrategy(new ContextPropsProvider()), new MapperConfiguration().objectMapper());
        ObjectMapper jackson3 = new ObjectMapper();
        Map<Object, Object> body = new LinkedHashMap<>();
        body.put("bean", new LegacyAcronymBean());
        body.put("beans", List.of(new LegacyAcronymBean()));
        body.put("nestedNull", null);
        body.put("localeKey", Locale.US);
        body.put("localeValue", Locale.US);
        body.put("wrappedLocale", new tools.jackson.databind.node.POJONode(Locale.US));
        body.put("raw", Map.of("value", new RawValue("{\"kept\":true}")));
        body.put("tree", jackson3.readTree("{\"node\":true}"));
        Map<Object, String> dateKeys = new LinkedHashMap<>();
        dateKeys.put(new Date(1000L), "date");
        dateKeys.put("1970-01-01T00:00:01.000Z", "string");
        body.put("dateKeys", dateKeys);
        body.put("dateValue", new Date(1000L));
        body.put("annotated", new SerializedResponse());
        body.put("annotations", Map.of("list", List.of(new SerializedResponse()),
                "map", Map.of("invoice", new SerializedResponse())));
        body.put("contextual", new ContextualResponse());
        body.put("provider", new ProviderResponse());
        body.put("jackson3Tree", new ObjectMapper().readTree("{\"native\":true}"));
        Exchange exchange = new DefaultExchange(new DefaultCamelContext());
        exchange.getMessage().setBody(body);
        MockHttpServletResponse response = new MockHttpServletResponse();

        binding.writeResponse(exchange, response);

        tools.jackson.databind.JsonNode json = jackson3.readTree(response.getContentAsString());
        assertAll("response serialization: " + json,
                () -> assertEquals("id-value", json.get("bean").get("id").asText()),
                () -> assertEquals("url-value", json.get("bean").get("url").asText()),
                () -> assertEquals("id-value", json.get("beans").get(0).get("id").asText()),
                () -> assertEquals("url-value", json.get("beans").get(0).get("url").asText()),
                () -> assertEquals(true, json.get("nestedNull").isNull()),
                () -> assertEquals(true, json.at("/raw/value/kept").asBoolean()),
                () -> assertEquals(true, json.get("tree").get("node").asBoolean()),
                () -> assertEquals(jackson3.readTree("{\"1970-01-01T00:00:01.000+00:00\":\"date\","
                        + "\"1970-01-01T00:00:01.000Z\":\"string\"}"), json.get("dateKeys")),
                () -> assertEquals(1000, json.get("dateValue").asLong()),
                () -> assertEquals("Ada Lovelace", json.get("annotated").get("full_name").asText()),
                () -> assertEquals("9007199254740993", json.get("annotated").get("invoice_id").asText()),
                () -> assertEquals("9007199254740993", json.get("annotations").get("list").get(0)
                        .get("invoice_id").asText()),
                () -> assertEquals("9007199254740993", json.get("annotations").get("map").get("invoice")
                        .get("invoice_id").asText()),
                () -> assertEquals("primary:value", json.get("contextual").get("primary").asText()),
                () -> assertEquals("secondary:value", json.get("contextual").get("secondary").asText()),
                () -> assertEquals("9007199254740993", json.get("provider").get("nested").get("invoice_id").asText()),
                () -> assertEquals(true, json.get("jackson3Tree").get("native").asBoolean()),
                () -> assertEquals("en_US", json.get("localeKey").asText()),
                () -> assertEquals("en_US", json.get("localeValue").asText()),
                () -> assertEquals("en_US", json.get("wrappedLocale").asText()));

        exchange.getMessage().setBody(new SerializedResponse());
        exchange.setProperty(CamelConstants.Properties.RESPONSE_FILTER_EXCLUDE_FIELDS, "full_name");
        MockHttpServletResponse filtered = new MockHttpServletResponse();
        binding.writeResponse(exchange, filtered);
        tools.jackson.databind.JsonNode filteredJson = jackson3.readTree(filtered.getContentAsString());
        assertEquals(false, filteredJson.has("full_name"));
        assertEquals(false, filteredJson.has("fullName"));
        assertEquals("9007199254740993", filteredJson.get("invoice_id").asText());

        exchange.getMessage().setBody(Map.of("raw", Map.of("value", new RawValue("{\"kept\":true}")),
                "bean", new SerializedResponse()));
        exchange.getMessage().setHeader(Exchange.HTTP_RESPONSE_CODE, 503);
        exchange.setProperty(CamelConstants.Properties.RESPONSE_FILTER_EXCLUDE_FIELDS, "invoice_id");
        exchange.setException(new IllegalStateException("script failure"));
        MockHttpServletResponse failed = new MockHttpServletResponse();
        binding.writeResponse(exchange, failed);
        assertEquals(503, failed.getStatus());
        tools.jackson.databind.JsonNode failedJson = jackson3.readTree(failed.getContentAsString());
        assertEquals(true, failedJson.get("raw").get("value").get("kept").asBoolean());
        assertEquals("9007199254740993", failedJson.get("bean").get("invoice_id").asText());
    }

    @Test
    void excludesAcronymPropertiesFromBeanAndList() throws Exception {
        HandlingHttpBinding binding = new HandlingHttpBinding(
                new ServletCustomFilterStrategy(new ContextPropsProvider()), new MapperConfiguration().objectMapper());
        ObjectMapper parser = new ObjectMapper();
        for (Object body : List.of(new LegacyAcronymBean(), List.of(new LegacyAcronymBean()))) {
            Exchange exchange = new DefaultExchange(new DefaultCamelContext());
            exchange.getMessage().setBody(body);
            exchange.setProperty(CamelConstants.Properties.RESPONSE_FILTER_EXCLUDE_FIELDS, "id,url");
            MockHttpServletResponse response = new MockHttpServletResponse();

            binding.writeResponse(exchange, response);

            String expected = body instanceof List<?> ? "[{\"note\":\"kept\"}]" : "{\"note\":\"kept\"}";
            assertEquals(parser.readTree(expected), parser.readTree(response.getContentAsString()));
        }
    }

    @Test
    void preservesAccessorNamesAndNamingAnnotations() throws Exception {
        HandlingHttpBinding binding = new HandlingHttpBinding(
                new ServletCustomFilterStrategy(new ContextPropsProvider()), new MapperConfiguration().objectMapper());
        Exchange exchange = new DefaultExchange(new DefaultCamelContext());
        exchange.getMessage().setBody(Map.of("plain", new AccessorNamesBean(), "snake", new SnakeCaseAccessorBean()));
        MockHttpServletResponse response = new MockHttpServletResponse();

        binding.writeResponse(exchange, response);

        ObjectMapper parser = new ObjectMapper();
        assertEquals(parser.readTree("{\"plain\":{\"urlvalue\":\"url\",\"fullName\":\"name\","
                        + "\"ID\":\"explicit\"},\"snake\":{\"urlvalue_code\":\"code\"}}"),
                parser.readTree(response.getContentAsString()));
    }

    @Test
    void preservesInheritedContentTypeAndUtf8BytesForJsonResponse() throws Exception {
        HandlingHttpBinding binding = new HandlingHttpBinding(
                new ServletCustomFilterStrategy(new ContextPropsProvider()), new MapperConfiguration().objectMapper());
        Exchange exchange = new DefaultExchange(new DefaultCamelContext());
        exchange.getMessage().setHeader(Exchange.CONTENT_TYPE, "text/plain; charset=ISO-8859-1");
        exchange.getMessage().setBody(Map.of("message", "é"));
        MockHttpServletResponse response = new MockHttpServletResponse();

        binding.writeResponse(exchange, response);

        assertEquals("text/plain; charset=ISO-8859-1", response.getContentType());
        String responseText = new String(response.getContentAsByteArray(), StandardCharsets.UTF_8);
        assertEquals("{%n  \"message\" : \"é\"%n}".formatted(), responseText);
        assertArrayEquals(responseText.getBytes(StandardCharsets.UTF_8), response.getContentAsByteArray());
    }

    @Test
    void declaresUtf8ForTextWithoutResponseContentType() throws Exception {
        HandlingHttpBinding binding = new HandlingHttpBinding(
                new ServletCustomFilterStrategy(new ContextPropsProvider()), new MapperConfiguration().objectMapper());
        Exchange exchange = new DefaultExchange(new DefaultCamelContext());
        exchange.getMessage().setBody("café".toCharArray());
        MockHttpServletResponse response = new MockHttpServletResponse();

        binding.writeResponse(exchange, response);

        assertArrayEquals("café".getBytes(StandardCharsets.UTF_8), response.getContentAsByteArray());
    }

    @Test
    void preservesExplicitContentTypeAndLegacyUtf8Bytes() throws Exception {
        HandlingHttpBinding binding = new HandlingHttpBinding(
                new ServletCustomFilterStrategy(new ContextPropsProvider()), new MapperConfiguration().objectMapper());
        String contentType = "text/plain; charset=ISO-8859-1";
        Exchange exchange = new DefaultExchange(new DefaultCamelContext());
        exchange.getIn().setHeader(Exchange.CONTENT_TYPE, new String(contentType));
        exchange.getOut().setHeader(Exchange.CONTENT_TYPE, new String(contentType));
        exchange.getOut().setBody(Map.of("message", "café"));
        MockHttpServletResponse response = new MockHttpServletResponse();

        binding.writeResponse(exchange, response);

        assertEquals("text/plain; charset=ISO-8859-1", response.getContentType());
        assertEquals("{%n  \"message\" : \"café\"%n}".formatted(),
                new String(response.getContentAsByteArray(), StandardCharsets.UTF_8));
    }

    @Test
    void compressesPreparedJsonBytes() throws Exception {
        HandlingHttpBinding binding = new HandlingHttpBinding(
                new ServletCustomFilterStrategy(new ContextPropsProvider()), new MapperConfiguration().objectMapper());
        Exchange exchange = new DefaultExchange(new DefaultCamelContext());
        exchange.getMessage().setBody(Map.of("message", "café"));
        exchange.getMessage().setHeader(Exchange.CONTENT_ENCODING, "gzip");
        MockHttpServletResponse response = new MockHttpServletResponse();

        binding.writeResponse(exchange, response);

        byte[] bytes = response.getContentAsByteArray();
        assertEquals("gzip", response.getHeader(Exchange.CONTENT_ENCODING));
        assertEquals(0x1f, bytes[0] & 0xff);
        assertEquals(0x8b, bytes[1] & 0xff);
        try (java.util.zip.GZIPInputStream input = new java.util.zip.GZIPInputStream(new ByteArrayInputStream(bytes))) {
            assertEquals("{%n  \"message\" : \"café\"%n}".formatted(), new String(input.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @Test
    void preservesNullsAndNestedJackson3Trees() throws Exception {
        HandlingHttpBinding binding = new HandlingHttpBinding(
                new ServletCustomFilterStrategy(new ContextPropsProvider()), new MapperConfiguration().objectMapper());
        Exchange exchange = new DefaultExchange(new DefaultCamelContext());
        tools.jackson.databind.ObjectMapper jackson3 = new tools.jackson.databind.ObjectMapper();
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("note", null);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", 3);
        body.put("note", null);
        body.put("nested", nested);
        body.put("trees", List.of(jackson3.readTree("{\"name\":\"value\"}"), jackson3.readTree("[1,2]")));
        exchange.getMessage().setBody(body);
        MockHttpServletResponse response = new MockHttpServletResponse();

        binding.writeResponse(exchange, response);

        assertEquals(jackson3.readTree("{\"id\":3,\"note\":null,\"nested\":{\"note\":null},"
                + "\"trees\":[{\"name\":\"value\"},[1,2]]}"), jackson3.readTree(response.getContentAsString()));
        assertEquals(200, response.getStatus());
        assertNull(response.getContentType());

        exchange.getMessage().setBody(body);
        exchange.setProperty(CamelConstants.Properties.RESPONSE_FILTER_EXCLUDE_FIELDS, "id");
        MockHttpServletResponse filtered = new MockHttpServletResponse();
        binding.writeResponse(exchange, filtered);
        assertEquals(jackson3.readTree("{\"note\":null,\"nested\":{\"note\":null},"
                + "\"trees\":[{\"name\":\"value\"},[1,2]]}"), jackson3.readTree(filtered.getContentAsString()));
        assertEquals(200, filtered.getStatus());
    }

    public static class ResponseBean {
        public String value = "one";
    }

    @Test
    void writesMissingNodesAsNullAndFiltersFields() throws Exception {
        HandlingHttpBinding binding = new HandlingHttpBinding(
                new ServletCustomFilterStrategy(new ContextPropsProvider()), new MapperConfiguration().objectMapper());
        Exchange exchange = new DefaultExchange(new DefaultCamelContext());
        tools.jackson.databind.ObjectMapper parser = new tools.jackson.databind.ObjectMapper();
        tools.jackson.databind.JsonNode missing = parser.readTree("{}").path("missing");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", 7);
        body.put("values", List.of(1, missing, 3));
        body.put("missing", missing);
        exchange.getMessage().setBody(body);
        MockHttpServletResponse response = new MockHttpServletResponse();

        binding.writeResponse(exchange, response);

        assertEquals(200, response.getStatus());
        assertEquals(parser.readTree("{\"id\":7,\"values\":[1,null,3],\"missing\":null}"),
                parser.readTree(response.getContentAsString()));

        exchange.getMessage().setBody(body);
        exchange.setProperty(CamelConstants.Properties.RESPONSE_FILTER_EXCLUDE_FIELDS, "id");
        MockHttpServletResponse filtered = new MockHttpServletResponse();
        binding.writeResponse(exchange, filtered);
        assertEquals(200, filtered.getStatus());
        assertEquals(parser.readTree("{\"values\":[1,null,3],\"missing\":null}"),
                parser.readTree(filtered.getContentAsString()));
    }

    @Test
    void writesStructuredAndTransportBodiesWithDefaultChunking() throws Exception {
        try (GenericApplicationContext spring = new GenericApplicationContext()) {
            spring.refresh();
            SpringCamelContext context = new SpringCamelContext(spring);
            context.getGlobalOptions().put("CamelJacksonEnableTypeConverter", "true");
            context.getGlobalOptions().put("CamelJacksonTypeConverterToPojo", "true");
            JacksonFallbackDispatcher.register(context);
            context.start();
            try {
                HandlingHttpBinding binding = new HandlingHttpBinding(
                        new ServletCustomFilterStrategy(new ContextPropsProvider()), new MapperConfiguration().objectMapper());
                tools.jackson.databind.ObjectMapper parser = new tools.jackson.databind.ObjectMapper();
                Object[] bodies = {List.of("one", "two"), Set.of("one"), new String[]{"one", "two"},
                    new int[]{1, 2}, new ResponseBean()};
                String[] expected = {"[\"one\",\"two\"]", "[\"one\"]", "[\"one\",\"two\"]",
                    "[1,2]", "{\"value\":\"one\"}"};
                for (int i = 0; i < bodies.length; i++) {
                    Exchange exchange = context.getEndpoint("direct:test").createExchange();
                    exchange.getMessage().setBody(bodies[i]);
                    MockHttpServletResponse response = new MockHttpServletResponse();
                    binding.writeResponse(exchange, response);
                    assertEquals(parser.readTree(expected[i]), parser.readTree(response.getContentAsString()));
                    assertEquals(200, response.getStatus());
                }
                for (Object body : List.of("plain text", "plain text".getBytes(StandardCharsets.UTF_8),
                        new ByteArrayInputStream("plain text".getBytes(StandardCharsets.UTF_8)))) {
                    Exchange exchange = context.getEndpoint("direct:test").createExchange();
                    exchange.getMessage().setBody(body);
                    MockHttpServletResponse response = new MockHttpServletResponse();
                    binding.writeResponse(exchange, response);
                    assertEquals("plain text", response.getContentAsString());
                }
            } finally {
                context.stop();
            }
        }
    }

    @Test
    void writesStructuredFailureBodyWithoutFilteringAndPreservesStatus() throws Exception {
        try (GenericApplicationContext spring = new GenericApplicationContext()) {
            spring.refresh();
            SpringCamelContext context = new SpringCamelContext(spring);
            context.getGlobalOptions().put("CamelJacksonEnableTypeConverter", "true");
            context.getGlobalOptions().put("CamelJacksonTypeConverterToPojo", "true");
            JacksonFallbackDispatcher.register(context);
            context.start();
            try {
                HandlingHttpBinding binding = new HandlingHttpBinding(
                        new ServletCustomFilterStrategy(new ContextPropsProvider()), new MapperConfiguration().objectMapper());
                Exchange exchange = context.getEndpoint("direct:test").createExchange();
                exchange.getMessage().setBody(Map.of("error", "invalid"));
                exchange.getMessage().setHeader(Exchange.HTTP_RESPONSE_CODE, 503);
                exchange.setProperty(CamelConstants.Properties.RESPONSE_FILTER_EXCLUDE_FIELDS, "error");
                exchange.setException(new IllegalStateException("script failure"));
                MockHttpServletResponse response = new MockHttpServletResponse();

                binding.writeResponse(exchange, response);

                tools.jackson.databind.ObjectMapper parser = new tools.jackson.databind.ObjectMapper();
                assertEquals(503, response.getStatus());
                assertEquals(parser.readTree("{\"error\":\"invalid\"}"), parser.readTree(response.getContentAsString()));
            } finally {
                context.stop();
            }
        }
    }

}
