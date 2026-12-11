package org.qubership.integration.platform.runtime.catalog.rest.v3.dto.runtimecfg;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import javax.annotation.Nullable;

@Data
@AllArgsConstructor
@NoArgsConstructor
@Builder(toBuilder = true)
@Schema(description = "Chain runtime configurations")
public class ChainRuntimeConfigurationsDTO {
    @Schema(description = "Default chain runtime configuration")
    private ChainRuntimeConfigurationDTO fallbackDefault;

    @Nullable
    @Schema(description = "Consul default chain runtime configuration")
    private ChainRuntimeConfigurationDTO consulDefault;
    @Nullable
    @Schema(description = "Custom chain runtime configuration")
    private ChainRuntimeConfigurationDTO custom;
}
