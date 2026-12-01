package org.qubership.integration.platform.runtime.catalog.service.runtimecfg;

import org.qubership.integration.platform.chain.impl.runtimecfg.ChainRuntimeConfigurationImpl;
import org.qubership.integration.platform.chain.model.runtimecfg.ChainRuntimeConfiguration;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.stream.Stream;

import static java.util.Objects.isNull;

@Component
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
        return ChainRuntimeConfigurationImpl.builder()
            .sessionLogDetails(Optional.ofNullable(first.getSessionLogDetails()).orElse(second.getSessionLogDetails()))
            .logLoggingLevel(Optional.ofNullable(first.getLogLoggingLevel()).orElse(second.getLogLoggingLevel()))
            .logPayload(Optional.ofNullable(first.getLogPayload()).orElse(second.getLogPayload()))
            .dptEventsEnabled(Optional.ofNullable(first.getDptEventsEnabled()).orElse(second.getDptEventsEnabled()))
            .sessionLogDetails(Optional.ofNullable(first.getSessionLogDetails()).orElse(second.getSessionLogDetails()))
            .maskingEnabled(Optional.ofNullable(first.getMaskingEnabled()).orElse(second.getMaskingEnabled()))
            .maskedFields(Optional.ofNullable(first.getMaskedFields()).orElse(second.getMaskedFields()))
            .build();
    }
}
