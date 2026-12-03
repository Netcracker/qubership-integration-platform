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

package org.qubership.integration.platform.runtime.catalog.configuration;

import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import lombok.extern.slf4j.Slf4j;
import org.qubership.integration.platform.runtime.catalog.rest.v3.dto.exportimport.ImportRequest;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.utils.SpringDocUtils;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.JsonNode;

import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

@Slf4j
@AutoConfiguration
public class SwaggerAutoConfiguration {

    static {
        Schema<Object> jsonValue = new Schema<>();
        jsonValue.setTypes(new LinkedHashSet<>(List.of("object", "array", "string", "number", "boolean", "null")));
        jsonValue.setItems(new Schema<>());
        SpringDocUtils.getConfig().replaceWithSchema(JsonNode.class, jsonValue);
    }

    private static final String BEARER_AUTH = "BearerAuth";

    @Bean
    public OpenApiCustomizer sortTagsAlphabetically() {
        return openApi -> {
            if (openApi.getTags() != null) {
                openApi.setTags(openApi.getTags()
                    .stream()
                    .sorted(Comparator.comparing(tag -> tag.getName().toLowerCase()))
                    .toList());
            }
        };
    }

    // springdoc does not add a schema that only a contentSchema references to the components.
    @Bean
    public OpenApiCustomizer registerContentSchemas() {
        return openApi -> ModelConverters.getInstance(true).readAll(ImportRequest.class)
            .forEach(openApi.getComponents()::addSchemas);
    }

    @Bean
    @ConditionalOnMissingBean
    public OpenAPI getApi() {
        return new OpenAPI()
            .addServersItem(new Server().url("/"))
            .info(getInfo())
            .schemaRequirement(BEARER_AUTH, securityScheme())
            .addSecurityItem(new SecurityRequirement().addList(BEARER_AUTH));
    }

    @Bean
    public OpenApiCustomizer hidePublicRoutes() {
        return openApi -> {
            if (openApi.getPaths() != null) {
                openApi.getPaths().keySet().removeIf(path ->
                    path.startsWith("/api/v1/cip")
                        || path.startsWith("/api/cip/v1")
                        || path.startsWith("/api/v2/cip")
                        || path.startsWith("/api/cip/v2")
                        || path.startsWith("/cip/catalog/api/v2")
                        || path.startsWith("/api/cip/v3"));
            }
        };
    }

    private Info getInfo() {
        return new Info()
            .title("Cloud Integration Platform Catalog")
            .description("REST API of Cloud Integration Platform Catalog microservice")
            .extensions(Map.of("x-api-kind", "no-bwc"))
            .version("v1")
            .contact(getContact());
    }

    private Contact getContact() {
        return new Contact()
            .name("Netcracker Opensource Group")
            .email("opensourcegroup@netcracker.com");
    }

    private static SecurityScheme securityScheme() {
        return new SecurityScheme()
            .type(SecurityScheme.Type.HTTP)
            .scheme("bearer")
            .bearerFormat("JWT");
    }
}
