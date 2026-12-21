package org.qubership.integration.platform.runtime.catalog.rest.v3.controller;

import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.extern.slf4j.Slf4j;
import org.qubership.integration.platform.runtime.catalog.service.runtimecfg.ChainRuntimeConfigurationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@Slf4j
@RestController
@RequestMapping(value = {"/v3/chains/runtime-configuration/export", "/api/cip/v3/chains/runtime-configuration/export"})
@SuppressWarnings("java:S5122")
@CrossOrigin(origins = "*")
@Tag(name = "chain-runtime-configuration-export-controller", description = "Chain Runtime Configuration Export Controller")
public class ChainRuntimeConfigurationExportControllerV3 {
    private final ChainRuntimeConfigurationService chainRuntimeConfigurationService;

    @Autowired
    public ChainRuntimeConfigurationExportControllerV3(
        ChainRuntimeConfigurationService chainRuntimeConfigurationService
    ) {
        this.chainRuntimeConfigurationService = chainRuntimeConfigurationService;
    }

    @PostMapping("")
    public ResponseEntity<Object> export(
        @RequestParam(required = true)
        @Parameter(description = "Resource name")
        @Size(min = 1, max = 252)
        @Pattern(regexp = "^[a-z0-9](?:[-a-z0-9]*[a-z0-9])?(?:\\.[a-z0-9](?:[-a-z0-9]*[a-z0-9])?)*$")
        String resourceName
    ) {
        String content = chainRuntimeConfigurationService.exportAsCustomResource(resourceName);
        String fileName = resourceName + ".yaml";
        return asResponse(content.getBytes(), fileName);
    }

    private ResponseEntity<Object> asResponse(byte[] content, String fileName) {
        HttpHeaders header = new HttpHeaders();
        header.add(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=" + fileName);
        header.add(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, HttpHeaders.CONTENT_DISPOSITION);
        ByteArrayResource resource = new ByteArrayResource(content);
        return ResponseEntity.ok()
            .headers(header)
            .contentLength(resource.contentLength())
            .body(resource);
    }
}
