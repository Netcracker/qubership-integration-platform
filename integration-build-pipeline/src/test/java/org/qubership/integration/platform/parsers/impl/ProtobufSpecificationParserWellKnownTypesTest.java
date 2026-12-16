package org.qubership.integration.platform.parsers.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.parsers.SpecificationSource;
import org.qubership.integration.platform.parsers.model.ParsedOperation;
import org.qubership.integration.platform.parsers.model.ParsedSystemModel;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProtobufSpecificationParserWellKnownTypesTest {

    private static final String SERVICE_PROTO = """
            syntax = "proto3";
            package billing;
            import "google/protobuf/timestamp.proto";
            import "google/protobuf/field_mask.proto";

            service BillingService {
              rpc GetInvoice (GetInvoiceRequest) returns (GetInvoiceResponse);
            }

            message GetInvoiceRequest {
              google.protobuf.FieldMask mask = 1;
            }

            message GetInvoiceResponse {
              google.protobuf.Timestamp created_at = 1;
            }
            """;

    private final ProtobufSpecificationParser parser = new ProtobufSpecificationParser(new ObjectMapper());

    @Test
    void usesProtoJsonShapesWhenWellKnownProtosAreUploadedInBundle() throws Exception {
        SpecificationSource service = new SpecificationSource("billing.proto", SERVICE_PROTO, true);
        ParsedSystemModel builtIn = parser.parseSpecification("group", List.of(service), ignored -> { });

        SpecificationSource timestamp = new SpecificationSource("google/protobuf/timestamp.proto",
                readClasspathResource("/google/protobuf/timestamp.proto"), false);
        SpecificationSource fieldMask = new SpecificationSource("google/protobuf/field_mask.proto",
                readClasspathResource("/google/protobuf/field_mask.proto"), false);
        ParsedSystemModel uploaded = parser.parseSpecification("group", List.of(service, timestamp, fieldMask), ignored -> { });

        JsonNode builtInResponse = builtIn.getOperations().getFirst().getResponseSchemas().get("200").get("application/json");
        JsonNode uploadedResponse = uploaded.getOperations().getFirst().getResponseSchemas().get("200").get("application/json");
        JsonNode uploadedRequest = uploaded.getOperations().getFirst().getRequestSchema().get("application/json");

        assertAll(
                () -> assertEquals("string", builtInResponse.at("/definitions/google.protobuf.Timestamp/type").asText()),
                () -> assertEquals("date-time", builtInResponse.at("/definitions/google.protobuf.Timestamp/format").asText()),
                () -> assertEquals("string", uploadedResponse.at("/definitions/google.protobuf.Timestamp/type").asText()),
                () -> assertEquals("date-time", uploadedResponse.at("/definitions/google.protobuf.Timestamp/format").asText()),
                () -> assertEquals("string", uploadedRequest.at("/definitions/google.protobuf.FieldMask/type").asText()));
    }

    @Test
    void acceptsStandardTypeResponseFieldNamesWithBundledOrUploadedDescriptors() throws Exception {
        SpecificationSource source = new SpecificationSource("types.proto", """
                syntax = "proto3";
                import "google/protobuf/type.proto";
                service Types { rpc GetType (google.protobuf.Type) returns (google.protobuf.Type); }
                """, true);
        SpecificationSource descriptor = new SpecificationSource("google/protobuf/type.proto",
                readClasspathResource("/google/protobuf/type.proto"), false);

        for (List<SpecificationSource> sources : List.of(List.of(source), List.of(source, descriptor))) {
            ParsedOperation operation = parser.parseSpecification("types", sources, ignored -> { }).getOperations().getFirst();
            JsonNode response = operation.getResponseSchemas().get("200").get("application/json");
            assertAll(
                    () -> assertTrue(response.at("/definitions/google.protobuf.Type/properties").has("sourceContext"), response::toString),
                    () -> assertEquals("string", response.at("/definitions/google.protobuf.SourceContext/properties/fileName/type").asText()),
                    () -> assertEquals("string", response.at("/definitions/google.protobuf.Field/properties/jsonName/type").asText()));
        }
    }

    private static String readClasspathResource(String resource) throws Exception {
        try (InputStream stream = Objects.requireNonNull(
                ProtobufSpecificationParser.class.getResourceAsStream(resource))) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
