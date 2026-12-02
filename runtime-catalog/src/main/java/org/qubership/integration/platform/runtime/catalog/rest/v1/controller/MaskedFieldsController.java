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
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.qubership.integration.platform.chain.model.runtimecfg.MaskedField;
import org.qubership.integration.platform.runtime.catalog.rest.v1.dto.masking.MaskedFieldDTO;
import org.qubership.integration.platform.runtime.catalog.rest.v1.dto.masking.MaskedFieldsResponse;
import org.qubership.integration.platform.runtime.catalog.rest.v1.mapper.MaskedFieldsMapper;
import org.qubership.integration.platform.runtime.catalog.service.MaskedFieldsService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;

import static java.util.Objects.isNull;

@Slf4j
@RestController
@RequestMapping(value = {"/v1/chains/{chainId}/masking", "/api/v1/cip/catalog/chains/{chainId}/masking"})
@CrossOrigin(origins = "*")
@Tag(name = "masked-fields-controller", description = "Masked Fields Controller")
@Deprecated(since = "2027.1")
public class MaskedFieldsController {
    private final MaskedFieldsMapper mapper;
    private final MaskedFieldsService maskedFieldsService;

    @Autowired
    public MaskedFieldsController(
        MaskedFieldsMapper mapper,
        MaskedFieldsService maskedFieldsService
    ) {
        this.mapper = mapper;
        this.maskedFieldsService = maskedFieldsService;
    }

    @GetMapping()
    @Operation(description = "Get masked fields for specified chain")
    public ResponseEntity<MaskedFieldsResponse> findByChainId(
        @PathVariable
        @Parameter(description = "Chain id")
        String chainId
    ) {
        log.debug("Request to find masked fields for chain: {}", chainId);
        Collection<MaskedField> maskedFields = maskedFieldsService.getByChainId(chainId);
        return ResponseEntity.ok(mapper.asResponse(maskedFields));
    }

    @PostMapping()
    @Operation(description = "Create new masked field for specified chain")
    public ResponseEntity<MaskedFieldDTO> createField(
        @PathVariable
        @Parameter(description = "Chain id")
        String chainId,

        @RequestBody
        @Parameter(description = "Masked field data")
        MaskedFieldDTO maskedField
    ) {
        log.info("Request to create masked fields for chain: {}", chainId);
        MaskedField createdField = maskedFieldsService.create(chainId, maskedField.getName());
        return ResponseEntity.ok(mapper.asDto(createdField));
    }

    @PostMapping("/field")
    @Operation(description = "Bulk delete masked fields from a chain")
    public ResponseEntity<Void> deleteFields(@PathVariable @Parameter(description = "Chain id") String chainId, @RequestBody @Parameter(description = "Masked field IDs") List<String> maskedFieldIds) {
        log.info("Request to delete masked fields for chain: {}, field IDs: {}", chainId, maskedFieldIds);
        maskedFieldsService.delete(chainId, maskedFieldIds);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/field/{fieldId}")
    @Operation(description = "Delete specified masked field from a chain")
    public ResponseEntity<Void> deleteField(@PathVariable @Parameter(description = "Chain id") String chainId,
                                            @PathVariable @Parameter(description = "Masked field id") String fieldId) {
        log.info("Request to delete masked field {} for chain: {}", fieldId, chainId);
        maskedFieldsService.delete(chainId, fieldId);
        return ResponseEntity.noContent().build();
    }

    @PutMapping({"/field", "/field/{fieldId}"})
    @Operation(description = "Update specified masked field in a chain")
    public ResponseEntity<MaskedFieldDTO> updateField(
            @PathVariable @Parameter(description = "Chain id") String chainId,
            @PathVariable(required = false) @Parameter(description = "Masked field id") String fieldId,
            @RequestBody @Parameter(description = "Masked field data") MaskedFieldDTO maskedField) {
        String id = isNull(fieldId) ? "" : fieldId;
        log.info("Request to update masked field {} for chain: {}", id, chainId);
        MaskedField updatedMaskedField = maskedFieldsService.update(chainId, id, maskedField.getName());
        return ResponseEntity.ok(mapper.asDto(updatedMaskedField));
    }
}
