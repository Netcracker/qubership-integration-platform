package org.qubership.integration.platform.chain.impl.runtimecfg;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.qubership.integration.platform.chain.model.runtimecfg.*;

import java.util.Collection;
import java.util.Set;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder(toBuilder = true)
public class ChainRuntimeConfigurationImpl implements ChainRuntimeConfiguration {
    private SessionsLoggingLevel sessionsLoggingLevel;
    private LogLoggingLevel logLoggingLevel;
    private Set<LogPayload> logPayload;
    private SessionLogDetails sessionLogDetails;
    private Boolean dptEventsEnabled;
    private Boolean maskingEnabled;

    @JsonDeserialize(contentAs = MaskedFieldImpl.class)
    private Collection<MaskedField> maskedFields;

    public static class ChainRuntimeConfigurationImplBuilder implements ChainRuntimeConfigurationBuilder {}
}
