package org.qubership.integration.platform.chain.model.runtimecfg;

import com.fasterxml.jackson.annotation.JsonIgnore;

import java.util.Collection;
import java.util.Set;

import static java.util.Objects.isNull;

public interface ChainRuntimeConfiguration {
    SessionsLoggingLevel getSessionsLoggingLevel();

    LogLoggingLevel getLogLoggingLevel();

    Set<LogPayload> getLogPayload();

    SessionLogDetails getSessionLogDetails();

    Boolean getDptEventsEnabled();

    Boolean getMaskingEnabled();

    Collection<MaskedField> getMaskedFields();

    ChainRuntimeConfigurationBuilder toBuilder();

    interface ChainRuntimeConfigurationBuilder {
        ChainRuntimeConfigurationBuilder sessionsLoggingLevel(SessionsLoggingLevel sessionsLoggingLevel);

        ChainRuntimeConfigurationBuilder logLoggingLevel(LogLoggingLevel logLoggingLevel);

        ChainRuntimeConfigurationBuilder logPayload(Set<LogPayload> logPayload);

        ChainRuntimeConfigurationBuilder sessionLogDetails(SessionLogDetails sessionLogDetails);

        ChainRuntimeConfigurationBuilder dptEventsEnabled(Boolean dptEventsEnabled);

        ChainRuntimeConfigurationBuilder maskingEnabled(Boolean maskingEnabled);

        ChainRuntimeConfigurationBuilder maskedFields(Collection<MaskedField> maskedFields);

        ChainRuntimeConfiguration build();
    }

    @JsonIgnore
    default boolean isEmpty() {
        return isNull(getSessionsLoggingLevel())
            &&  isNull(getLogLoggingLevel())
            &&  isNull(getLogPayload())
            &&  isNull(getSessionLogDetails())
            &&  isNull(getDptEventsEnabled())
            &&  isNull(getMaskingEnabled())
            &&  isNull(getMaskedFields());
    }
}
