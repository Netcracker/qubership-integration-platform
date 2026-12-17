package org.qubership.integration.platform.runtime.catalog.rest.v3.dto.runtimecfg;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "Masked field")
public class MaskedFieldV3DTO {
    @Schema(description = "Field name")
    private String name;
}
