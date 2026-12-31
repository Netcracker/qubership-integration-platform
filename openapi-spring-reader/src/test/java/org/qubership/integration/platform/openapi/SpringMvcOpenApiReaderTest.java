package org.qubership.integration.platform.openapi;

import io.swagger.v3.core.util.Yaml31;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.extensions.Extension;
import io.swagger.v3.oas.annotations.extensions.ExtensionProperty;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.SchemaProperty;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.integration.SwaggerConfiguration;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class SpringMvcOpenApiReaderTest {

    @Test
    void readsControllersMetadataExtensionsAndMultipartSchemaProperties() {
        SwaggerConfiguration config = new SwaggerConfiguration()
            .openAPI31(true)
            .resourceClasses(Set.of(SampleOpenApiConfig.class.getName(), SampleController.class.getName()));

        SpringMvcOpenApiScanner scanner = new SpringMvcOpenApiScanner();
        scanner.setConfiguration(config);

        SpringMvcOpenApiReader reader = new SpringMvcOpenApiReader();
        reader.setConfiguration(config);

        OpenAPI spec = reader.read(scanner.classes(), scanner.resources());

        assertThat(spec.getOpenapi()).isEqualTo("3.1.0");
        assertThat(spec.getInfo().getTitle()).isEqualTo("Sample API");
        assertThat(spec.getInfo().getExtensions()).containsEntry("x-api-kind", "no-bwc");
        assertThat(spec.getComponents().getSecuritySchemes()).containsKey("BearerAuth");
        assertThat(spec.getTags()).extracting(io.swagger.v3.oas.models.tags.Tag::getName)
            .containsExactly("sample-controller");

        PathItem itemPath = spec.getPaths().get("/v1/items/{id}");
        assertThat(itemPath).isNotNull();
        assertThat(itemPath.getGet().getOperationId()).isEqualTo("getItem");
        assertThat(itemPath.getGet().getExtensions()).containsEntry("x-api-kind", "bwc");
        assertThat(itemPath.getGet().getParameters()).hasSize(3);
        assertThat(itemPath.getGet().getParameters().get(1).getSchema().getDefault()).isEqualTo(false);
        assertThat(itemPath.getGet().getResponses()).containsKey("200");
        assertThat(spec.getComponents().getSchemas()).containsKey("ItemDto");

        PathItem exportPath = spec.getPaths().get("/v1/items/export");
        assertThat(exportPath.getGet().getOperationId()).isEqualTo("exportItems");
        assertThat(exportPath.getPost().getOperationId()).isEqualTo("exportItems_1");

        PathItem importPath = spec.getPaths().get("/v1/items/import");
        assertThat(importPath.getPost().getRequestBody().getContent()).containsKey(MediaType.MULTIPART_FORM_DATA_VALUE);
        assertThat(importPath.getPost().getParameters())
            .extracting(io.swagger.v3.oas.models.parameters.Parameter::getName)
            .containsExactly("validate");
        assertThat(importPath.getPost().getResponses()).containsKey("202");

        PathItem packagePrivatePath = spec.getPaths().get("/v1/items/internal");
        assertThat(packagePrivatePath).isNotNull();
        assertThat(packagePrivatePath.getGet().getOperationId()).isEqualTo("getPackagePrivate");

        String yaml = Yaml31.pretty(spec);
        assertThat(yaml).contains("type: object");
        assertThat(yaml).contains("type: string");
    }

    public static class SampleOpenApiConfig {

        public OpenAPI getApi() {
            return new OpenAPI()
                .info(new Info()
                    .title("Sample API")
                    .version("v1")
                    .extensions(Map.of("x-api-kind", "no-bwc")))
                .schemaRequirement("BearerAuth", new SecurityScheme()
                    .type(SecurityScheme.Type.HTTP)
                    .scheme("bearer")
                    .bearerFormat("JWT"))
                .addSecurityItem(new SecurityRequirement().addList("BearerAuth"));
        }
    }

    @RestController
    @RequestMapping(value = "/v1/items", produces = MediaType.APPLICATION_JSON_VALUE)
    @Tag(name = "sample-controller", description = "Sample Controller")
    public static class SampleController {

        @GetMapping("/{id}")
        @Operation(
            description = "Get item by ID",
            extensions = @Extension(properties = @ExtensionProperty(name = "x-api-kind", value = "bwc"))
        )
        public ResponseEntity<ItemDto> getItem(
            @PathVariable @Parameter(description = "Item ID") String id,
            @RequestParam(required = false, defaultValue = "false") boolean includeMeta,
            @RequestHeader(name = "X-Trace", required = false) String traceId
        ) {
            return ResponseEntity.ok(new ItemDto(id));
        }

        @RequestMapping(value = "/export", method = {RequestMethod.GET, RequestMethod.POST})
        @Operation(description = "Export items")
        public ResponseEntity<String> exportItems(@RequestBody List<String> ids) {
            return ResponseEntity.ok("");
        }

        @PostMapping("/import")
        @Operation(
            description = "Import items",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
                required = true,
                content = @Content(
                    mediaType = MediaType.MULTIPART_FORM_DATA_VALUE,
                    schema = @Schema(type = "object", requiredProperties = {"files"}),
                    schemaProperties = @SchemaProperty(
                        name = "files",
                        array = @ArraySchema(schema = @Schema(type = "string", format = "binary"))
                    )
                )
            ),
            responses = @ApiResponse(responseCode = "202", description = "Accepted")
        )
        public ResponseEntity<Void> importItems(
            @RequestParam MultipartFile[] files,
            @RequestParam(required = false, defaultValue = "false") boolean validate
        ) {
            return ResponseEntity.accepted().build();
        }

        @GetMapping("/internal")
        @Operation(description = "Package-private handler")
        ResponseEntity<Object> getPackagePrivate() {
            return ResponseEntity.ok().build();
        }
    }

    public record ItemDto(String id) {
    }
}
