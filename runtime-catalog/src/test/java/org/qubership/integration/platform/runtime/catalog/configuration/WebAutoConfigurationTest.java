package org.qubership.integration.platform.runtime.catalog.configuration;

import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.runtime.catalog.rest.v1.dto.folder.StringToFolderContentFilterConverter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.ByteArrayHttpMessageConverter;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.ResourceHttpMessageConverter;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.mock.http.MockHttpOutputMessage;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

class WebAutoConfigurationTest {

    @Test
    void stringAndBinaryConvertersStayAheadOfCustomMapperInMvc() throws Exception {
        JsonMapper primaryObjectMapper = JsonMapper.builder().build();
        WebAutoConfiguration configuration = new WebAutoConfiguration(
                new StringToFolderContentFilterConverter(primaryObjectMapper), primaryObjectMapper);
        List<HttpMessageConverter<?>> converters = new ArrayList<>(List.of(
                new StringHttpMessageConverter(),
                new ByteArrayHttpMessageConverter(),
                new ResourceHttpMessageConverter()));

        configuration.extendMessageConverters(converters);

        assertInstanceOf(ByteArrayHttpMessageConverter.class, converters.get(0));
        assertInstanceOf(StringHttpMessageConverter.class, converters.get(1));
        assertInstanceOf(ResourceHttpMessageConverter.class, converters.get(2));
        JacksonJsonHttpMessageConverter mapperConverter = assertInstanceOf(
                JacksonJsonHttpMessageConverter.class, converters.get(3));
        assertEquals(4, converters.size());

        HttpMessageConverter<String> selectedConverter = converters.stream()
                .filter(converter -> converter.canWrite(String.class, MediaType.APPLICATION_JSON))
                .map(converter -> (HttpMessageConverter<String>) converter)
                .findFirst()
                .orElseThrow();
        MockHttpOutputMessage output = new MockHttpOutputMessage();
        selectedConverter.write("100", MediaType.APPLICATION_JSON, output);

        assertArrayEquals("100".getBytes(StandardCharsets.UTF_8), output.getBodyAsBytes());
    }
}
