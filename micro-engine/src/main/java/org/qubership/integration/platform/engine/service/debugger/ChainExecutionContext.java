package org.qubership.integration.platform.engine.service.debugger;

import lombok.Builder;
import lombok.Getter;
import org.qubership.integration.platform.engine.metadata.DeploymentInfo;
import org.qubership.integration.platform.engine.metadata.ElementInfo;
import org.qubership.integration.platform.engine.model.ChainElementType;
import org.qubership.integration.platform.engine.model.logging.ChainRuntimeConfiguration;

@Getter
@Builder(toBuilder = true)
public class ChainExecutionContext {
    private DeploymentInfo deploymentInfo;
    private ChainRuntimeConfiguration chainRuntimeConfiguration;
    private String stepId;
    private String stepName;
    private ElementInfo elementInfo;

    public ChainElementType getElementType() {
        return ChainElementType.fromString(elementInfo.getType());
    }
}
