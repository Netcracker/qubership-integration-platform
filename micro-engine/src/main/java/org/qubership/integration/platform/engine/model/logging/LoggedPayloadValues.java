package org.qubership.integration.platform.engine.model.logging;

import lombok.Builder;
import lombok.Getter;
import org.qubership.integration.platform.engine.model.SessionElementProperty;

import java.util.Map;

@Getter
@Builder
public class LoggedPayloadValues {
    private Map<String, String> headers;
    private Map<String, SessionElementProperty> properties;
    private String body;
}
