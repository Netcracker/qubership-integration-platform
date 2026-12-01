package org.qubership.integration.platform.chain.model.runtimecfg;

import java.util.Collection;
import java.util.Set;

public interface ChainRuntimeConfiguration {
    SessionsLoggingLevel getSessionsLoggingLevel();

    LogLoggingLevel getLogLoggingLevel();

    Set<LogPayload> getLogPayload();

    SessionLogDetails getSessionLogDetails();

    Boolean getDptEventsEnabled();

    Boolean getMaskingEnabled();

    Collection<MaskedField> getMaskedFields();
}
