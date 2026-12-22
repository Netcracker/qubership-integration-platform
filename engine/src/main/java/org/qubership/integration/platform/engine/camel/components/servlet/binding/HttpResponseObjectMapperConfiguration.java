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

import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.cfg.EnumFeature;
import tools.jackson.databind.cfg.MapperConfig;
import tools.jackson.databind.introspect.AccessorNamingStrategy;
import tools.jackson.databind.introspect.AnnotatedClass;
import tools.jackson.databind.introspect.DefaultAccessorNamingStrategy;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.ser.std.StdSerializer;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Date;
import java.util.Locale;

@Component
public class HttpResponseObjectMapperConfiguration {
    private static final DateTimeFormatter DATE_KEY_FORMAT = DateTimeFormatter
            .ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSxxx")
            .withZone(ZoneOffset.UTC);

    private final ObjectMapper objectMapper;

    @Autowired
    public HttpResponseObjectMapperConfiguration(@Qualifier("jsonMapper") ObjectMapper jsonMapper) {
        SimpleModule responseCompatibility = new SimpleModule("http-response-compatibility");
        responseCompatibility.addSerializer(Locale.class, new StdSerializer<Locale>(Locale.class) {
            @Override
            public void serialize(Locale value, JsonGenerator generator, SerializationContext context) {
                generator.writeString(value.toString());
            }
        });
        responseCompatibility.addKeySerializer(Locale.class, new StdSerializer<Locale>(Locale.class) {
            @Override
            public void serialize(Locale value, JsonGenerator generator, SerializationContext context) {
                generator.writeName(value.toString());
            }
        });
        responseCompatibility.addKeySerializer(Date.class, new StdSerializer<Date>(Date.class) {
            @Override
            public void serialize(Date value, JsonGenerator generator, SerializationContext context) {
                generator.writeName(DATE_KEY_FORMAT.format(Instant.ofEpochMilli(value.getTime())));
            }
        });
        this.objectMapper = jsonMapper.rebuild()
                .accessorNaming(new DefaultAccessorNamingStrategy.Provider() {
                    @Override
                    public AccessorNamingStrategy forPOJO(MapperConfig<?> config, AnnotatedClass targetClass) {
                        return new DefaultAccessorNamingStrategy(config, targetClass, _setterPrefix, _getterPrefix,
                                _isGetterPrefix, _baseNameValidator) {
                            @Override
                            protected String stdManglePropertyName(String name, int offset) {
                                if (offset == name.length()
                                        || (_baseNameValidator != null
                                        && !_baseNameValidator.accept(name.charAt(offset), name, offset))) {
                                    return null;
                                }
                                StringBuilder result = new StringBuilder(name.length() - offset);
                                int i = offset;
                                while (i < name.length()) {
                                    char c = name.charAt(i);
                                    char lower = Character.toLowerCase(c);
                                    if (c == lower) {
                                        break;
                                    }
                                    result.append(lower);
                                    i++;
                                }
                                return result.append(name, i, name.length()).toString();
                            }
                        };
                    }
                })
                .enable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS)
                .disable(EnumFeature.WRITE_ENUMS_USING_TO_STRING)
                .changeDefaultPropertyInclusion(inclusion -> inclusion
                        .withValueInclusion(JsonInclude.Include.ALWAYS)
                        .withContentInclusion(JsonInclude.Include.ALWAYS))
                .addModule(responseCompatibility)
                .build();
    }

    public ObjectMapper objectMapper() {
        return objectMapper;
    }
}
