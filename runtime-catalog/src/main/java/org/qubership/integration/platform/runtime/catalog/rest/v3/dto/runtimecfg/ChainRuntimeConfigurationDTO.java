package org.qubership.integration.platform.runtime.catalog.rest.v3.dto.runtimecfg;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;
import org.qubership.integration.platform.chain.model.runtimecfg.*;

import java.util.Collection;
import java.util.Set;
import javax.annotation.Nullable;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder(toBuilder = true)
@Schema(description = "Chain runtime configuration")
public class ChainRuntimeConfigurationDTO {
    @Nullable
    @Schema(description = "Session level")
    private SessionsLoggingLevel sessionsLoggingLevel;

    @Nullable
    @Schema(description = "Log level")
    private LogLoggingLevel logLoggingLevel;

    @Nullable
    @Schema(description = "Log payload")
    private Set<LogPayload> logPayload;

    @Nullable
    @Schema(description = "Session log details")
    private SessionLogDetails sessionLogDetails;

    @Nullable
    @Schema(description = "Produce DPT Events")
    private Boolean dptEventsEnabled;

    @Nullable
    @Schema(description = "Enable logging masking")
    private Boolean maskingEnabled;

    @Nullable
    @Schema(description = "Masked fields")
    private Collection<MaskedFieldV3DTO> maskedFields;
}
