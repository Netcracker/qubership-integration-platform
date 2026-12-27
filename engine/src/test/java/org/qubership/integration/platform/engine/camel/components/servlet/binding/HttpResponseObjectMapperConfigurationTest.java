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

import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.support.DefaultExchange;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.engine.camel.components.servlet.ServletCustomFilterStrategy;
import org.qubership.integration.platform.engine.camel.context.propagation.ContextPropsProvider;
import org.qubership.integration.platform.engine.configuration.MapperConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.ObjectMapper;

import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

class HttpResponseObjectMapperConfigurationTest {

    @Test
    void keepsGeneralMapperAndUsesResponseMapperForServletBinding() throws Exception {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.register(MapperConfiguration.class, HttpResponseObjectMapperConfiguration.class);
            context.registerBean(HandlingHttpBinding.class, () -> new HandlingHttpBinding(
                    new ServletCustomFilterStrategy(new ContextPropsProvider()),
                    context.getBean(HttpResponseObjectMapperConfiguration.class)));
            context.refresh();

            ObjectMapper generalMapper = context.getBean("jsonMapper", ObjectMapper.class);
            HttpResponseObjectMapperConfiguration responseConfiguration =
                    context.getBean(HttpResponseObjectMapperConfiguration.class);
            assertSame(generalMapper, context.getBean("objectMapper", ObjectMapper.class));
            assertNotSame(generalMapper, responseConfiguration.objectMapper());
            assertEquals("\"en-US\"", generalMapper.writeValueAsString(Locale.US));

            DefaultExchange exchange = new DefaultExchange(new DefaultCamelContext());
            exchange.getMessage().setBody(Map.of("locale", Locale.US));
            MockHttpServletResponse response = new MockHttpServletResponse();
            context.getBean(HandlingHttpBinding.class).writeResponse(exchange, response);

            assertEquals("{%n  \"locale\" : \"en_US\"%n}".formatted(), response.getContentAsString());
        }
    }
}
