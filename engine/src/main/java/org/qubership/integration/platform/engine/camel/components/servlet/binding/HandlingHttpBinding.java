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

import com.arakelian.json.ImmutableJsonFilterOptions;
import com.arakelian.json.JsonFilter;
import com.arakelian.json.JsonReader;
import com.arakelian.json.JsonWriter;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.apache.camel.Exchange;
import org.apache.camel.Message;
import org.apache.camel.http.common.DefaultHttpBinding;
import org.apache.camel.http.common.HttpConstants;
import org.apache.commons.lang3.StringUtils;
import org.qubership.integration.platform.engine.camel.components.servlet.ServletCustomFilterStrategy;
import org.qubership.integration.platform.engine.model.constants.CamelConstants;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

@Component
@Slf4j
public class HandlingHttpBinding extends DefaultHttpBinding {
    private final ObjectMapper objectMapper;

    @Autowired
    public HandlingHttpBinding(ServletCustomFilterStrategy servletCustomFilterStrategy,
                               HttpResponseObjectMapperConfiguration responseMapperConfiguration) {
        super();
        setHeaderFilterStrategy(servletCustomFilterStrategy);
        this.objectMapper = responseMapperConfiguration.objectMapper();
    }

    HandlingHttpBinding(ServletCustomFilterStrategy servletCustomFilterStrategy, ObjectMapper objectMapper) {
        super();
        setHeaderFilterStrategy(servletCustomFilterStrategy);
        this.objectMapper = new HttpResponseObjectMapperConfiguration(objectMapper).objectMapper();
    }

    @Override
    public void writeResponse(Exchange exchange, HttpServletResponse response) throws IOException {
        Message target = exchange.getMessage();
        if (exchange.isFailed()) {
            if (exchange.getException() != null) {
                doWriteExceptionResponse(exchange.getException(), response, exchange);
            } else {
                // it must be a fault, no need to check for the fault flag on the message
                doWriteFaultResponse(target, response, exchange);
            }
        } else {
            if (exchange.hasOut()) {
                // just copy the protocol relates header if we do not have them
                copyProtocolHeaders(exchange.getIn(), exchange.getOut());
            }
            doWriteResponse(target, response, exchange);
        }
    }

    private void copyProtocolHeaders(Message request, Message response) {
        if (request.getHeader(Exchange.CONTENT_ENCODING) != null) {
            String contentEncoding = request.getHeader(Exchange.CONTENT_ENCODING, String.class);
            response.setHeader(Exchange.CONTENT_ENCODING, contentEncoding);
        }
        if (checkChunked(response, response.getExchange())) {
            response.setHeader(Exchange.TRANSFER_ENCODING, "chunked");
        }
    }

    @Override
    public void doWriteExceptionResponse(Throwable exception, HttpServletResponse response) throws IOException {
        doWriteExceptionResponse(exception, response, null);
    }

    public void doWriteExceptionResponse(Throwable exception, HttpServletResponse response, Exchange exchange) throws IOException {
        if (exchange != null) {
            doWriteResponse(exchange.getMessage(), response, exchange);
            return;
        }

        sendInternalException(exception, response);
    }

    @Override
    public void doWriteResponse(Message message, HttpServletResponse response, Exchange exchange) throws IOException {
        prepareResponseBody(message, exchange);
        super.doWriteResponse(message, response, exchange);
    }

    private void prepareResponseBody(Message message, Exchange exchange) throws IOException {
        Object body = message.getBody();
        boolean javaSerialized = HttpConstants.CONTENT_TYPE_JAVA_SERIALIZED_OBJECT.equals(
                message.getHeader(Exchange.CONTENT_TYPE, String.class));
        String contentType = explicitlySelectedContentType(message, exchange);
        if (body instanceof char[] chars && !javaSerialized) {
            body = new String(chars);
        }
        if (body instanceof ByteBuffer buffer && !javaSerialized) {
            ByteBuffer remaining = buffer.slice();
            byte[] bytes = new byte[remaining.remaining()];
            remaining.get(bytes);
            body = bytes;
        }
        boolean structured = isStructuredBody(body, javaSerialized, exchange);
        if (structured) {
            body = objectMapper.writeValueAsString(body);
        }
        message.setBody(body);
        if (!exchange.isFailed()) {
            filterFieldsInResponse(message, exchange);
        }
        body = message.getBody();
        if (body instanceof String text && !javaSerialized) {
            String selectedContentType = contentType;
            if (selectedContentType == null) {
                selectedContentType = structured ? "application/json" : "text/plain";
            }
            org.springframework.http.MediaType mediaType = org.springframework.http.MediaType.parseMediaType(
                    selectedContentType);
            Charset charset = mediaType.getCharset();
            if (charset == null) {
                charset = StandardCharsets.UTF_8;
                mediaType = new org.springframework.http.MediaType(mediaType, Map.of("charset", charset.name()));
            }
            message.setHeader(Exchange.CONTENT_TYPE, mediaType.toString());
            message.setBody(text.getBytes(charset));
        }
    }

    private boolean isStructuredBody(Object body, boolean javaSerialized, Exchange exchange) {
        return body != null && !javaSerialized && (body instanceof Map<?, ?>
                || (!(body instanceof String) && !(body instanceof InputStream) && !(body instanceof byte[])
                && !(body instanceof ByteBuffer)
                && exchange.getContext().getTypeConverterRegistry().lookup(InputStream.class, body.getClass()) == null));
    }

    private String explicitlySelectedContentType(Message message, Exchange exchange) {
        Object responseContentType = message.getHeader(Exchange.CONTENT_TYPE);
        if (responseContentType == null) {
            return null;
        }
        Object requestContentType = exchange.getIn().getHeader(Exchange.CONTENT_TYPE);
        if (requestContentType == null || requestContentType != responseContentType) {
            return String.valueOf(responseContentType);
        }
        return null;
    }

    private void sendInternalException(Throwable e, HttpServletResponse response) throws IOException {
        log.error("Unable to respond from chain http trigger due to exception", e);
        response.sendError(500);
    }

    private void filterFieldsInResponse(Message message, Exchange exchange) {
        String filterIncludeFields = exchange.getProperty(CamelConstants.Properties.RESPONSE_FILTER_INCLUDE_FIELDS, String.class);
        String filterExcludeFields = exchange.getProperty(CamelConstants.Properties.RESPONSE_FILTER_EXCLUDE_FIELDS, String.class);

        ImmutableJsonFilterOptions.Builder filterOptionsBuilder = null;
        if (filterIncludeFields != null) {
            filterOptionsBuilder = getJsonFilterBuilder(filterOptionsBuilder)
                    .addAllIncludes(parseResponseFilterFields(filterIncludeFields));
        }
        if (filterExcludeFields != null) {
            filterOptionsBuilder = getJsonFilterBuilder(filterOptionsBuilder)
                    .addAllExcludes(parseResponseFilterFields(filterExcludeFields));
        }

        if (filterOptionsBuilder != null) {
            StringReader sr;
            StringWriter sw;
            try {
                String body = message.getBody(String.class);
                message.setBody(body);
                sr = new StringReader(body);
                sw = new StringWriter();
            } catch (Exception e) {
                log.warn("Unable to convert body for response filter", e);
                return;
            }
            JsonFilter filter = new JsonFilter(new JsonReader(sr), new JsonWriter(sw), filterOptionsBuilder.build());
            try {
                filter.process();
                message.setBody(sw.toString());
            } catch (IOException e) {
                log.warn("Failed to filter response", e);
                return;
            }
        }
    }

    private ImmutableJsonFilterOptions.Builder getJsonFilterBuilder(ImmutableJsonFilterOptions.Builder filterOptionsBuilder) {
        return filterOptionsBuilder == null ? ImmutableJsonFilterOptions.builder() : filterOptionsBuilder;
    }

    private List<String> parseResponseFilterFields(String filterFields) {
        return List.of(StringUtils.stripAll(filterFields.replace('.', '/').split(",")));
    }

}
