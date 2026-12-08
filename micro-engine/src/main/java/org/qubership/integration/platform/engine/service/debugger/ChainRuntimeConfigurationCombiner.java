package org.qubership.integration.platform.engine.service.debugger;

import jakarta.enterprise.context.ApplicationScoped;
import org.qubership.integration.platform.engine.model.logging.ChainRuntimeConfiguration;

import java.util.Optional;
import java.util.stream.Stream;

import static java.util.Objects.isNull;


@ApplicationScoped
public class ChainRuntimeConfigurationCombiner {
    public ChainRuntimeConfiguration merge(
        ChainRuntimeConfiguration first,
        ChainRuntimeConfiguration second,
        ChainRuntimeConfiguration... rest
    ) {
        return Stream.of(rest).reduce(mergeNullable(first, second), this::mergeNullable);
    }

    public ChainRuntimeConfiguration mergeNullable(
        ChainRuntimeConfiguration first,
        ChainRuntimeConfiguration second
    ) {
        return isNull(first) ? second : isNull(second) ? first : merge2(first, second);
    }

    private ChainRuntimeConfiguration merge2(
        ChainRuntimeConfiguration first,
        ChainRuntimeConfiguration second
    ) {
        return ChainRuntimeConfiguration.builder()
            .sessionsLoggingLevel(Optional.ofNullable(second.getSessionsLoggingLevel()).orElse(first.getSessionsLoggingLevel()))
            .logLoggingLevel(Optional.ofNullable(second.getLogLoggingLevel()).orElse(first.getLogLoggingLevel()))
            .logPayload(Optional.ofNullable(second.getLogPayload()).orElse(first.getLogPayload()))
            .dptEventsEnabled(Optional.ofNullable(second.getDptEventsEnabled()).orElse(first.getDptEventsEnabled()))
            .sessionLogDetails(Optional.ofNullable(second.getSessionLogDetails()).orElse(first.getSessionLogDetails()))
            .maskingEnabled(Optional.ofNullable(second.getMaskingEnabled()).orElse(first.getMaskingEnabled()))
            .maskedFields(Optional.ofNullable(second.getMaskedFields()).orElse(first.getMaskedFields()))
            .build();
    }
}
