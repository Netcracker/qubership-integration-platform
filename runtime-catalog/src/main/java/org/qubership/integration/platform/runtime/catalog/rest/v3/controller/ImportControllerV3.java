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

package org.qubership.integration.platform.runtime.catalog.rest.v3.controller;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.extensions.Extension;
import io.swagger.v3.oas.annotations.extensions.ExtensionProperty;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.SchemaProperty;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.BadRequestException;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.ChainDifferenceClientException;
import org.qubership.integration.platform.runtime.catalog.model.dto.chain.EntityDifferenceResponse;
import org.qubership.integration.platform.runtime.catalog.model.exportimport.ImportResult;
import org.qubership.integration.platform.runtime.catalog.model.mapper.mapping.EntityDiffResponseMapper;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.ImportSession;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.Chain;
import org.qubership.integration.platform.runtime.catalog.rest.v1.dto.chain.ChainDTO;
import org.qubership.integration.platform.runtime.catalog.rest.v1.dto.exportimport.remoteimport.ChainCommitRequest;
import org.qubership.integration.platform.runtime.catalog.rest.v1.mapper.ChainMapper;
import org.qubership.integration.platform.runtime.catalog.rest.v3.dto.exportimport.*;
import org.qubership.integration.platform.runtime.catalog.rest.v3.mapper.ImportSessionMapper;
import org.qubership.integration.platform.runtime.catalog.service.difference.ChainDifferenceRequest;
import org.qubership.integration.platform.runtime.catalog.service.difference.EntityDifferenceResult;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.GeneralImportService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

@Slf4j
@RestController
@RequestMapping(value = {"/v3/import", "/api/cip/v3/import"}, produces = MediaType.APPLICATION_JSON_VALUE)
@CrossOrigin(origins = "*")
@Tag(name = "import-controller-v-3", description = "Import Controller V3")
public class ImportControllerV3 {

    public static final String SR_PACKAGE_NAME_HEADER = "X-SR-Package-Name";
    public static final String SR_PACKAGE_VERSION_HEADER = "X-SR-Package-Version";
    public static final String SR_PACKAGE_PART_OF_HEADER = "X-SR-Part-Of";
    private static final String SR_DEFAULT_VALUE = "not implemented";

    private final ObjectMapper objectMapper;
    private final GeneralImportService importService;
    private final ImportSessionMapper importSessionMapper;
    private final EntityDiffResponseMapper entityDiffResponseMapper;
    private final ChainMapper chainMapper;

    public ImportControllerV3(
        @Qualifier("primaryObjectMapper") ObjectMapper objectMapper,
        GeneralImportService importService,
        ImportSessionMapper importSessionMapper,
        EntityDiffResponseMapper entityDiffResponseMapper,
        ChainMapper chainMapper
    ) {
        this.objectMapper = objectMapper;
        this.importService = importService;
        this.importSessionMapper = importSessionMapper;
        this.entityDiffResponseMapper = entityDiffResponseMapper;
        this.chainMapper = chainMapper;
    }

    @PostMapping(value = "/preview")
    @Operation(description = "Get preview on what will be imported from file",
        requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
            mediaType = MediaType.MULTIPART_FORM_DATA_VALUE,
            schema = @Schema(type = "object", requiredProperties = {"file"}),
            schemaProperties = @SchemaProperty(name = "file", schema = @Schema(type = "string", format = "binary", description = "File"))
        )))
    public ResponseEntity<ImportPreviewResponse> preview(@RequestParam("file") MultipartFile file) {
        log.info("Request to preview file: {}", file.getOriginalFilename());

        ImportPreviewResponse response = importService.getImportPreview(file);

        return ResponseEntity.ok(response);
    }

    @Operation(extensions = @Extension(properties = {@ExtensionProperty(name = "x-api-kind", value = "bwc")}),
        description = "Import chains and related to them services and variables from an archive file",
        requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
            mediaType = MediaType.MULTIPART_FORM_DATA_VALUE,
            schema = @Schema(type = "object", requiredProperties = {"file"}),
            schemaProperties = {
                @SchemaProperty(name = "file", schema = @Schema(
                    type = "string",
                    format = "binary",
                    description = "Archive file"
                )),
                @SchemaProperty(name = "importRequest", schema = @Schema(
                    type = "string",
                    description = "Import request, as a JSON-encoded ImportRequest object",
                    contentMediaType = MediaType.APPLICATION_JSON_VALUE,
                    contentSchema = ImportRequest.class
                )),
                @SchemaProperty(name = "validateByHash", schema = @Schema(
                    implementation = Boolean.class,
                    defaultValue = "false",
                    description = "Check chain hash during import"
                ))
            }
        )),
        responses = @ApiResponse(responseCode = "202", description = "Accepted",
            content = @Content(schema = @Schema(implementation = ImportCommitResponse.class))))
    @PostMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ImportCommitResponse> importFile(
        @RequestParam("file") MultipartFile file,
        @RequestParam(name = "importRequest", required = false)
        @Parameter(description = "ImportRequest object encoded as JSON. Send in the query or multipart form.")
        String importRequest,
        @RequestParam(name = "validateByHash", required = false, defaultValue = "false")
        @Parameter(description = "Check the chain hash during import. Send in the query or multipart form.")
        boolean validateByHash,
        @RequestHeader(required = false, value = "chain-labels") @Parameter(description = "List of chain labels that should be added on importing chains") List<String> technicalLabels,
        @RequestHeader(required = false, value = SR_PACKAGE_NAME_HEADER) @Parameter(description = "Package name samples repository header") String packageName,
        @RequestHeader(required = false, value = SR_PACKAGE_VERSION_HEADER) @Parameter(description = "Package version samples repository header") String packageVersion,
        @RequestHeader(required = false, value = SR_PACKAGE_PART_OF_HEADER) @Parameter(description = "Package part of samples repository header") String packagePartOf
    ) {
        log.info("Request to import file: {}", file.getOriginalFilename());
        technicalLabels = addSamplesRepoTechnicalLabels(technicalLabels, packagePartOf, packageName, packageVersion);

        ImportRequest importRequestObject = StringUtils.isNotBlank(importRequest)
            ? readImportParameter(objectMapper, "importRequest", importRequest, ImportRequest.class)
            : new ImportRequest();
        requireChainIds(importRequestObject.getChainCommitRequests());

        String importId = importService.importFileAsync(file, importRequestObject, new HashSet<>(technicalLabels), validateByHash);

        log.info("File {} imported successfully", file.getOriginalFilename());
        return ResponseEntity.accepted().body(new ImportCommitResponse(importId));
    }

    @Operation(description = "Get import sessions")
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<List<ImportSessionSummaryResponse>> getImportSessions() {
        List<ImportSession> importSession = importService.getImportSessions();
        List<ImportSessionSummaryResponse> importSessionResponse = importSessionMapper.toImportSessionSummary(importSession);
        return ResponseEntity.status(HttpStatus.OK).body(importSessionResponse);
    }

    @Operation(extensions = @Extension(properties = {@ExtensionProperty(name = "x-api-kind", value = "bwc")}),
        description = "Get import status")
    @GetMapping(value = "/{importId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ImportSessionResponse> getImportStatus(@PathVariable @Parameter(description = "Import id") String importId) {
        ImportSession importSession = importService.getImportSession(importId);

        if (importSession == null) {
            return ResponseEntity.notFound().build();
        }

        ImportSessionResponse importSessionResponse = importSessionMapper.toImportSessionResponse(importSession);
        HttpStatus responseStatus = HttpStatus.OK;
        if (importSessionResponse.getResult() != null) {
            ImportResult importResult = importSessionResponse.getResult();

            if (importResult.hasErrors()) {
                responseStatus = HttpStatus.MULTI_STATUS;
            }
        }

        return ResponseEntity.status(responseStatus).body(importSessionResponse);
    }

    @Operation(description = "Find differences between the chain stored in the CIP database and the imported one",
        requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
            mediaType = MediaType.MULTIPART_FORM_DATA_VALUE,
            schema = @Schema(type = "object", requiredProperties = {"file", "diffRequest"}),
            schemaProperties = {
                @SchemaProperty(name = "file", schema = @Schema(
                    type = "string",
                    format = "binary",
                    description = "Archive file"
                )),
                @SchemaProperty(name = "diffRequest", schema = @Schema(
                    type = "string",
                    description = "Chain difference request, as a JSON-encoded ChainDifferenceRequest object",
                    contentMediaType = MediaType.APPLICATION_JSON_VALUE,
                    contentSchema = ChainDifferenceRequest.class,
                    examples = {"{\"leftChainId\":\"string\",\"leftSnapshotId\":\"string\",\"rightChainId\":\"string\"}"}
                ))
            }
        )))
    @PostMapping(value = "/chains/diff", consumes = MediaType.MULTIPART_FORM_DATA_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<EntityDifferenceResponse> difference(
        @RequestParam("file") MultipartFile file,
        @RequestParam("diffRequest") @Parameter(hidden = true) String diffRequest
    ) {
        ChainDifferenceRequest chainDiffRequest;
        try {
            chainDiffRequest = objectMapper.readValue(diffRequest, ChainDifferenceRequest.class);
        } catch (IOException e) {
            throw new RuntimeException("Unable to deserialize diffRequest field value: " + diffRequest);
        }

        List<String> validationMessages = new ArrayList<>();
        if (chainDiffRequest.getLeftChainId() == null) {
            validationMessages.add("The leftChainId must not be null");
        }
        if (chainDiffRequest.getRightChainId() == null) {
            validationMessages.add("The rightChainId must not be null");
        }
        if (!validationMessages.isEmpty()) {
            throw new ChainDifferenceClientException("Diff request validation failed: " + validationMessages);
        }

        EntityDifferenceResult diffResult = importService.compareImportEntities(file, chainDiffRequest);
        return ResponseEntity.ok(entityDiffResponseMapper.asResponse(diffResult));
    }

    @Operation(description = "Extracts end returns chain from the archive",
        requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
            mediaType = MediaType.MULTIPART_FORM_DATA_VALUE,
            schema = @Schema(type = "object", requiredProperties = {"file", "chainId"}),
            schemaProperties = {
                @SchemaProperty(name = "file", schema = @Schema(
                    type = "string",
                    format = "binary",
                    description = "Archive file"
                )),
                @SchemaProperty(name = "chainId", schema = @Schema(
                    type = "string",
                    description = "Chain ID"
                ))
            }
        )))
    @PostMapping(value = "/chains/extract", consumes = MediaType.MULTIPART_FORM_DATA_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ChainDTO> extractChain(
        @RequestParam("file") MultipartFile file,
        @RequestParam("chainId") @Parameter(hidden = true) String chainId
    ) {
        Chain chain = importService.extractChain(file, chainId);
        ChainDTO chainDTO = chainMapper.asDTO(chain);
        return ResponseEntity.ok(chainDTO);
    }

    // The primary mapper reads an unknown action as null, which deploys a chain as its archive says
    public static <T> T readImportParameter(ObjectMapper objectMapper, String name, String value, Class<T> type) {
        try {
            return objectMapper.readerFor(type)
                .without(DeserializationFeature.READ_UNKNOWN_ENUM_VALUES_AS_NULL)
                .readValue(value);
        } catch (IOException e) {
            throw new BadRequestException("Unable to deserialize " + name + " field value: " + e.getMessage());
        }
    }

    public static void requireChainIds(List<ChainCommitRequest> chainCommitRequests) {
        if (CollectionUtils.emptyIfNull(chainCommitRequests).stream()
                .anyMatch(request -> request == null || StringUtils.isBlank(request.getId()))) {
            throw new BadRequestException("Every chainCommitRequests entry must have an id");
        }
    }

    public static List<String> addSamplesRepoTechnicalLabels(List<String> technicalLabels, String... labels) {
        List<String> result = technicalLabels == null ? new ArrayList<>() : new ArrayList<>(technicalLabels);

        for (String label : labels) {
            if (StringUtils.isNotBlank(label) && !SR_DEFAULT_VALUE.equals(label)) {
                result.add(label);
            }
        }
        return result;
    }

}
