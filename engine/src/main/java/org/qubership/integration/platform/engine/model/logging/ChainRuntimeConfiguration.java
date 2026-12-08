package org.qubership.integration.platform.engine.model.logging;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.apache.camel.Exchange;
import org.qubership.integration.platform.engine.model.constants.CamelConstants;

import java.util.Collection;
import java.util.Set;

import static java.util.Objects.nonNull;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder(toBuilder = true)
public class ChainRuntimeConfiguration {
    private SessionsLoggingLevel sessionsLoggingLevel;
    private LogLoggingLevel logLoggingLevel;
    private Set<LogPayload> logPayload;
    private SessionLogDetails sessionLogDetails;
    private Boolean dptEventsEnabled;
    private Boolean maskingEnabled;

    private Collection<MaskedField> maskedFields;

    public SessionsLoggingLevel calculateSessionLevel(Exchange exchange) {
        // At first, we are looking for specific header, that sets the logging level.
        Boolean headerValue = exchange.getMessage().getHeader(
            CamelConstants.Headers.TRACE_ME,
            Boolean.FALSE, Boolean.class);
        // After that we are looking for exchange property with same behavior.
        Boolean propertyValue = exchange.getProperty(
            CamelConstants.Properties.TRACE_ME,
            headerValue, Boolean.class);

        boolean isFullReportingSet = nonNull(propertyValue) && propertyValue;
        if (isFullReportingSet) {
            return SessionsLoggingLevel.DEBUG;
        }

        // If logging level is not override by header or property, set it from properties.
        return sessionsLoggingLevel;
    }

    public boolean isMaskingEnabled() {
        return nonNull(maskingEnabled) && maskingEnabled;
    }

    public boolean isDptEventsEnabled() {
        return nonNull(dptEventsEnabled) && dptEventsEnabled;
    }
}
