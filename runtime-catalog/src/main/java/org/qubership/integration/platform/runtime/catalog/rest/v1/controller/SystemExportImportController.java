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

package org.qubership.integration.platform.runtime.catalog.rest.v1.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.extensions.Extension;
import io.swagger.v3.oas.annotations.extensions.ExtensionProperty;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.SchemaProperty;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.qubership.integration.platform.runtime.catalog.exception.ExceptionDTO;
import org.qubership.integration.platform.runtime.catalog.model.exportimport.system.ImportSystemResult;
import org.qubership.integration.platform.runtime.catalog.rest.v1.dto.system.imports.ImportSystemStatus;
import org.qubership.integration.platform.runtime.catalog.rest.v3.controller.ImportControllerV3;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.SystemExportImportService;
import org.qubership.integration.platform.runtime.catalog.util.ExportImportUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.HashSet;
import java.util.List;

@Slf4j
@RestController
@CrossOrigin(origins = "*")
@RequestMapping({"/v1", "/api/v1/cip/systems-catalog"})
@Tag(name = "system-export-import-controller", description = "System Export Import Controller")
public class SystemExportImportController {
    private static final String MODEL_ID = "usedSystemModelId";
    private final SystemExportImportService systemExportImportService;

    @Autowired
    public SystemExportImportController(SystemExportImportService systemExportImportService) {
        this.systemExportImportService = systemExportImportService;
    }

    @RequestMapping(method = {RequestMethod.GET, RequestMethod.POST}, value = "/export/system",
            produces = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    @Operation(
            description = "Export services as an archive",
            parameters = @Parameter(name = MODEL_ID, in = ParameterIn.QUERY,
                    description = "Repeat this parameter once per API version to preserve commas in IDs. "
                            + "Overrides usedSystemModelIds when CIP_EXPORT_REMOVE_UNUSED_SPECS is enabled.",
                    array = @ArraySchema(schema = @Schema(type = "string"))),
            responses = {
                    @ApiResponse(responseCode = "200", description = "OK",
                            content = @Content(mediaType = MediaType.APPLICATION_OCTET_STREAM_VALUE,
                                    schema = @Schema(type = "object"))),
                    @ApiResponse(responseCode = "409",
                            description = "A selected service or API version cannot be represented in the requested export format",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                                    schema = @Schema(implementation = ExceptionDTO.class)))
            })
    public ResponseEntity<Object> exportSystems(@RequestParam(required = false) @Parameter(description = "List of service ids, separated by comma") List<String> systemIds,
                                                @RequestParam(required = false) @Parameter(description = "Exports only these specification version IDs when CIP_EXPORT_REMOVE_UNUSED_SPECS=true (the default). When CIP_EXPORT_REMOVE_UNUSED_SPECS=false, all versions of the selected services are exported regardless of this parameter.") List<String> usedSystemModelIds,
                                                @Parameter(hidden = true) @RequestParam MultiValueMap<String, String> parameters) {
        List<String> selectedIds = parameters.getOrDefault(MODEL_ID, usedSystemModelIds);
        byte[] zip = systemExportImportService.exportSystemsRequest(systemIds, selectedIds);
        if (zip == null) {
            return ResponseEntity.noContent().build();
        }

        return ExportImportUtils.convertFileToResponse(zip, ExportImportUtils.generateArchiveExportName());
    }

    @Operation(extensions = @Extension(properties = {@ExtensionProperty(name = "x-api-kind", value = "bwc")}),
    description = "Import service from a file",
    requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
        mediaType = MediaType.MULTIPART_FORM_DATA_VALUE,
        schema = @Schema(type = "object", requiredProperties = {"file"}),
        schemaProperties = {
            @SchemaProperty(name = "file", schema = @Schema(type = "string", format = "binary", description = "File")),
            @SchemaProperty(name = "systemIds", array = @ArraySchema(arraySchema = @Schema(description = "List of service ids, separated by comma"), schema = @Schema(type = "string"))),
            @SchemaProperty(name = "deployLabel", schema = @Schema(type = "string", description = "If specified, all environments with specified label will be set as active"))
        })))
    @PostMapping(value = "/import/system")
    public ResponseEntity<List<ImportSystemResult>> importSystems(@RequestParam("file") MultipartFile file,
                                                                  @RequestParam(required = false)
                                                                  @Parameter(description = "Comma-separated service IDs. Send in the query or multipart form.")
                                                                  List<String> systemIds,
                                                                  @RequestParam(required = false)
                                                                  @Parameter(description = "Activate environments with this label. Send in the query or multipart form.")
                                                                  String deployLabel,
                                                                  @RequestHeader(required = false, value = ImportControllerV3.SR_PACKAGE_NAME_HEADER) @Parameter(description = "Package name samples repository header") String packageName,
                                                                  @RequestHeader(required = false, value = ImportControllerV3.SR_PACKAGE_VERSION_HEADER) @Parameter(description = "Package version samples repository header") String packageVersion,
                                                                  @RequestHeader(required = false, value = ImportControllerV3.SR_PACKAGE_PART_OF_HEADER) @Parameter(description = "Package part of samples repository header") String packagePartOf) {
        List<String> technicalLabels = ImportControllerV3.addSamplesRepoTechnicalLabels(null, packagePartOf, packageName, packageVersion);
        List<ImportSystemResult> result = systemExportImportService.importSystemRequest(file, systemIds, deployLabel, new HashSet<>(technicalLabels));
        if (result.isEmpty()) {
            return ResponseEntity.noContent().build();
        } else {
            HttpStatus responseCode = result.stream().anyMatch(dto -> dto.getStatus().equals(ImportSystemStatus.ERROR))
                    ? HttpStatus.MULTI_STATUS
                    : HttpStatus.OK;
            return ResponseEntity.status(responseCode).body(result);
        }
    }

    @PostMapping(value = "/import/systemPreview")
    @Operation(description = "Get preview on what will be imported from file",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
                mediaType = MediaType.MULTIPART_FORM_DATA_VALUE,
                schema = @Schema(type = "object", requiredProperties = {"file"}),
                schemaProperties = @SchemaProperty(name = "file", schema = @Schema(type = "string", format = "binary", description = "File")))))
    public ResponseEntity<List<ImportSystemResult>> getSystemsImportPreview(@RequestParam("file") MultipartFile file) {
        List<ImportSystemResult> result = systemExportImportService.getSystemsImportPreviewRequest(file);
        return result.isEmpty() ? ResponseEntity.noContent().build() : ResponseEntity.ok().body(result);
    }
}

