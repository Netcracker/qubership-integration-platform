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
@Schema(description = "For each property, the engine checks custom, consulDefault, and fallbackDefault in that order "
    + "and uses the first non-null value. If maskedFields is missing or null, the engine inherits the next available list. "
    + "An empty list overrides inherited masks.")
public class ChainRuntimeConfigurationsDTO {
    @Schema(description = "Built-in defaults for properties that neither Consul configuration sets.")
    private ChainRuntimeConfigurationDTO fallbackDefault;

    @Nullable
    @Schema(description = "Defaults stored in Consul that apply to all chains unless a chain overrides them.")
    private ChainRuntimeConfigurationDTO consulDefault;

    @Nullable
    @Schema(description = "Overrides stored in Consul for this chain.")
    private ChainRuntimeConfigurationDTO custom;
}
