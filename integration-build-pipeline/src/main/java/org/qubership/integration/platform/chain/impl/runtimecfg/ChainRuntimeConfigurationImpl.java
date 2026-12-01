package org.qubership.integration.platform.chain.impl.runtimecfg;

import lombok.Builder;
import lombok.Data;
import org.qubership.integration.platform.chain.model.runtimecfg.*;

import java.util.Collection;
import java.util.Set;

@Data
@Builder(toBuilder = true)
public class ChainRuntimeConfigurationImpl implements ChainRuntimeConfiguration {
    private SessionsLoggingLevel sessionsLoggingLevel;
    private LogLoggingLevel logLoggingLevel;
    private Set<LogPayload> logPayload;
    private SessionLogDetails sessionLogDetails;
    private Boolean dptEventsEnabled;
    private Boolean maskingEnabled;
    private Collection<MaskedField> maskedFields;
}
