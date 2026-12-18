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
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.sql.Time;
import java.sql.Timestamp;
import java.util.Calendar;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class HandlingHttpBindingTest {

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
            assertEquals(new com.fasterxml.jackson.databind.ObjectMapper().readTree(
                    new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(time)).asText(),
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
        assertEquals("application/json", response.getContentType());
    }

    @Test
    void preservesNullsAndNestedJackson2Trees() throws Exception {
        HandlingHttpBinding binding = new HandlingHttpBinding(
                new ServletCustomFilterStrategy(new ContextPropsProvider()), new MapperConfiguration().objectMapper());
        Exchange exchange = new DefaultExchange(new DefaultCamelContext());
        com.fasterxml.jackson.databind.ObjectMapper jackson2 = new com.fasterxml.jackson.databind.ObjectMapper();
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("note", null);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", 3);
        body.put("note", null);
        body.put("nested", nested);
        body.put("trees", List.of(jackson2.readTree("{\"name\":\"value\"}"), jackson2.readTree("[1,2]")));
        exchange.getMessage().setBody(body);
        MockHttpServletResponse response = new MockHttpServletResponse();

        binding.writeResponse(exchange, response);

        assertEquals(jackson2.readTree("{\"id\":3,\"note\":null,\"nested\":{\"note\":null},"
                + "\"trees\":[{\"name\":\"value\"},[1,2]]}"), jackson2.readTree(response.getContentAsString()));
        assertEquals(200, response.getStatus());
        assertEquals("application/json", response.getContentType());

        exchange.getMessage().setBody(body);
        exchange.setProperty(CamelConstants.Properties.RESPONSE_FILTER_EXCLUDE_FIELDS, "id");
        MockHttpServletResponse filtered = new MockHttpServletResponse();
        binding.writeResponse(exchange, filtered);
        assertEquals(jackson2.readTree("{\"note\":null,\"nested\":{\"note\":null},"
                + "\"trees\":[{\"name\":\"value\"},[1,2]]}"), jackson2.readTree(filtered.getContentAsString()));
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
        com.fasterxml.jackson.databind.ObjectMapper parser = new com.fasterxml.jackson.databind.ObjectMapper();
        com.fasterxml.jackson.databind.JsonNode missing = parser.readTree("{}").path("missing");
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
                com.fasterxml.jackson.databind.ObjectMapper parser = new com.fasterxml.jackson.databind.ObjectMapper();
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

                com.fasterxml.jackson.databind.ObjectMapper parser = new com.fasterxml.jackson.databind.ObjectMapper();
                assertEquals(503, response.getStatus());
                assertEquals(parser.readTree("{\"error\":\"invalid\"}"), parser.readTree(response.getContentAsString()));
            } finally {
                context.stop();
            }
        }
    }

}
