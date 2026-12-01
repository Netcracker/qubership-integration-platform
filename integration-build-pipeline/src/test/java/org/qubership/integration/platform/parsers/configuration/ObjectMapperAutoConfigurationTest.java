package org.qubership.integration.platform.parsers.configuration;

import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.io.configuration.ObjectMapperAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

class ObjectMapperAutoConfigurationTest {
    @Test
    void providesOpenApiMapperForSpecificationParsers() {
        try (AnnotationConfigApplicationContext context =
                     new AnnotationConfigApplicationContext(ObjectMapperAutoConfiguration.class)) {
            ObjectMapper mapper = assertInstanceOf(ObjectMapper.class, context.getBean("openApiObjectMapper"));
            assertFalse(mapper.isEnabled(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES));
        }
    }
}
