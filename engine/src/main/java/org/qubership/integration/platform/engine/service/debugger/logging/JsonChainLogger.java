package org.qubership.integration.platform.engine.service.debugger.logging;

import net.logstash.logback.marker.LogstashMarker;
import org.apache.camel.http.base.HttpOperationFailedException;
import org.qubership.integration.platform.engine.errorhandling.errorcode.ErrorCode;
import org.qubership.integration.platform.engine.model.SessionElementProperty;
import org.qubership.integration.platform.engine.service.debugger.tracing.TracingService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.Optional;

import static net.logstash.logback.marker.Markers.append;

@Component
@ConditionalOnProperty(name = "cip.logging.format", havingValue = "json", matchIfMissing = true)
public class JsonChainLogger extends AbstractChainLogger {

    private final LogExchangeMarkers logExchangeMarkers;
    private final ObjectMapper objectMapper;

    public JsonChainLogger(
            @Lazy TracingService tracingService,
            Optional<OriginatingBusinessIdProvider> originatingBusinessIdProvider,
            LogExchangeMarkers logExchangeMarkers,
            @Qualifier("jsonMapper") ObjectMapper objectMapper) {
        super(tracingService, originatingBusinessIdProvider);
        this.logExchangeMarkers = logExchangeMarkers;
        this.objectMapper = objectMapper;
    }

    @Override
    public void logExchange(String message, String bodyForLogging, Map<String, String> headersForLogging,
            Map<String, SessionElementProperty> exchangePropertiesForLogging) {
        LogstashMarker markers = buildExchangeMarkers(bodyForLogging, headersForLogging, exchangePropertiesForLogging);
        chainLogger.info(markers, message);
    }

    @Override
    public void logError(String message, Exception exception, String bodyForLogging, Map<String, String> headersForLogging,
            Map<String, SessionElementProperty> exchangePropertiesForLogging) {
        LogstashMarker markers = buildExchangeMarkers(bodyForLogging, headersForLogging,
                exchangePropertiesForLogging);
        enrichWithErrorCode(markers, exception);
        chainLogger.error(markers, "{} {}", message, exception != null ? exception.getMessage() : "");
    }

    @Override
    public void logErrorWithHttpParams(String message, ErrorCode errorCode, HttpLogParameters params,
            String bodyForLogging, Map<String, String> headersForLogging, Map<String, SessionElementProperty> exchangePropertiesForLogging) {
        LogstashMarker markers = buildExchangeMarkers(bodyForLogging, headersForLogging,
                exchangePropertiesForLogging);
        enrichWithHttpMarkers(markers, params);
        enrichWithErrorCode(markers, errorCode);

        chainLogger.error(markers, message);
    }

    @Override
    public void logHttpParams(String message, HttpLogParameters params, String bodyForLogging,
            Map<String, String> headersForLogging, Map<String, SessionElementProperty> exchangePropertiesForLogging) {
        LogstashMarker markers = buildExchangeMarkers(bodyForLogging, headersForLogging,
                exchangePropertiesForLogging);
        enrichWithHttpMarkers(markers, params);

        chainLogger.info(markers, message);
    }

    @Override
    public void logFailedHttpOperation(String bodyForLogging, Map<String, String> headersForLogging,
            Map<String, SessionElementProperty> exchangePropertiesForLogging, HttpOperationFailedException httpException, long duration) {
        LogstashMarker markers = buildExchangeMarkers(bodyForLogging, headersForLogging,
                exchangePropertiesForLogging);
        enrichWithHttpMarkers(markers, HttpLogParameters.createErrorResponse(httpException, duration));
        enrichWithErrorCode(markers, httpException);

        chainLogger.error(markers, "HTTP request failed.");
    }

    @Override
    public void logFailedOperation(String bodyForLogging, Map<String, String> headersForLogging, Map<String, SessionElementProperty> exchangePropertiesForLogging,
            Exception exception, long duration) {
        LogstashMarker markers = buildExchangeMarkers(bodyForLogging, headersForLogging,
                exchangePropertiesForLogging);
        enrichWithHttpMarkers(markers, HttpLogParameters.createResponse(duration));
        enrichWithErrorCode(markers, exception);

        chainLogger.error(markers, "HTTP request failed.");
    }

    @Override
    public void logExternalServiceParams(String message, HttpLogParameters params, String bodyForLogging,
            Map<String, String> headersForLogging,
            Map<String, SessionElementProperty> exchangePropertiesForLogging,
            String externalServiceEnvName,
            String externalServiceAddress) {
        LogstashMarker markers = buildExchangeMarkers(bodyForLogging, headersForLogging,
                exchangePropertiesForLogging);
        enrichWithExternalServiceMarkers(markers, externalServiceEnvName, externalServiceAddress);
        if (params != null) {
            enrichWithHttpMarkers(markers, params);
        }
        chainLogger.info(markers, message);
    }

    private void enrichWithHttpMarkers(LogstashMarker markers, HttpLogParameters params) {
        markers.and(append("url", params.getTargetUrl()))
                .and(append("response_code", params.getResponseCode()))
                .and(append("response_time", params.getResponseTime()))
                .and(append("direction", params.getDirection()));
    }

    private void enrichWithErrorCode(LogstashMarker markers, Exception exception) {
        getErrorCode(exception).ifPresent(code -> enrichWithErrorCode(markers, code));
    }

    private void enrichWithErrorCode(LogstashMarker markers, ErrorCode errorCode) {
        if (errorCode != null) {
            markers.and(append("error_code", errorCode.getFormattedCode()));
        }
    }

    private void enrichWithExternalServiceMarkers(LogstashMarker markers, String externalServiceEnvName,
            String externalServiceAddress) {
        markers.and(append("external_service_env_name", externalServiceEnvName))
                .and(append("external_service_address", externalServiceAddress));
    }

    private LogstashMarker buildExchangeMarkers(String bodyForLogging, Map<String, String> headersForLogging,
            Map<String, SessionElementProperty> exchangePropertiesForLogging) {
        return logExchangeMarkers.buildExchangeMarkers(bodyForLogging,
                formatHeaders(headersForLogging), formatProperties(exchangePropertiesForLogging));
    }

    @Override
    protected String formatMap(Map<?, ?> value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException e) {
            return value.toString();
        }
    }

    private Optional<ErrorCode> getErrorCode(Exception exception) {
        return exception == null ? Optional.empty() : Optional.of(ErrorCode.match(exception));
    }
}
