package org.qubership.integration.platform.runtime.catalog.rest.v3.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.qubership.integration.platform.chain.model.runtimecfg.ChainRuntimeConfiguration;
import org.qubership.integration.platform.runtime.catalog.model.chain.ChainRuntimeConfigurations;
import org.qubership.integration.platform.runtime.catalog.rest.v3.dto.runtimecfg.ChainRuntimeConfigurationDTO;
import org.qubership.integration.platform.runtime.catalog.rest.v3.dto.runtimecfg.ChainRuntimeConfigurationsDTO;
import org.qubership.integration.platform.runtime.catalog.rest.v3.mapper.ChainRuntimeConfigurationMapper;
import org.qubership.integration.platform.runtime.catalog.rest.v3.mapper.ChainRuntimeConfigurationsMapper;
import org.qubership.integration.platform.runtime.catalog.service.runtimecfg.ChainRuntimeConfigurationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@Slf4j
@RestController
@RequestMapping(value = {"/v3/chains/{chainId}/runtime-configuration", "/api/cip/v3/chains/{chainId}/runtime-configuration"})
@SuppressWarnings("java:S5122")
@CrossOrigin(origins = "*")
@Tag(name = "chain-runtime-configuration-controller", description = "Chain Runtime Configuration Controller")
public class ChainRuntimeConfigurationControllerV3 {
    private final ChainRuntimeConfigurationMapper chainRuntimeConfigurationMapper;
    private final ChainRuntimeConfigurationsMapper chainRuntimeConfigurationsMapper;
    private final ChainRuntimeConfigurationService chainRuntimeConfigurationService;

    @Autowired
    public ChainRuntimeConfigurationControllerV3(
        ChainRuntimeConfigurationMapper chainRuntimeConfigurationMapper,
        ChainRuntimeConfigurationsMapper chainRuntimeConfigurationsMapper,
        ChainRuntimeConfigurationService chainRuntimeConfigurationService
    ) {
        this.chainRuntimeConfigurationMapper = chainRuntimeConfigurationMapper;
        this.chainRuntimeConfigurationsMapper = chainRuntimeConfigurationsMapper;
        this.chainRuntimeConfigurationService = chainRuntimeConfigurationService;
    }

    @GetMapping
    @Operation(description = "Get runtime configuration for a specified chain")
    public ResponseEntity<ChainRuntimeConfigurationsDTO> getRuntimeConfiguration(
        @PathVariable @Parameter(description = "Chain ID") String chainId
    ) {
        ChainRuntimeConfigurations chainRuntimeConfigurations =
            chainRuntimeConfigurationService.getRuntimeConfigurations(chainId);
        return ResponseEntity.ok(chainRuntimeConfigurationsMapper.toDto(chainRuntimeConfigurations));
    }

    @PutMapping
    @Operation(description = "Update the runtime configuration of a specified chain")
    public ResponseEntity<Void> updateRuntimeConfiguration(
        @PathVariable
        @Parameter(description = "Chain ID")
        String chainId,

        @RequestBody
        @Parameter(description = "Chain runtime configuration")
        ChainRuntimeConfigurationDTO chainRuntimeConfigurationDTO
    ) {
        ChainRuntimeConfiguration chainRuntimeConfiguration =
            chainRuntimeConfigurationMapper.toEntity(chainRuntimeConfigurationDTO);
        chainRuntimeConfigurationService.updateRuntimeConfiguration(chainId, chainRuntimeConfiguration);
        return ResponseEntity.ok().build();
    }
}
