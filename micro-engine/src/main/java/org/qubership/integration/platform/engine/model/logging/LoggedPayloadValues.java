package org.qubership.integration.platform.engine.model.logging;

import lombok.Builder;
import lombok.Getter;

@Getter
@Builder
public class LoggedPayloadValues {
    private Object headers;
    private Object properties;
    private String body;
}
