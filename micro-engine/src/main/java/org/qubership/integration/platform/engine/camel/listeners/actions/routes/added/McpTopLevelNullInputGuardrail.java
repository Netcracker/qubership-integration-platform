package org.qubership.integration.platform.engine.camel.listeners.actions.routes.added;

import io.quarkiverse.mcp.server.JsonRpcErrorCodes;
import io.quarkiverse.mcp.server.McpException;
import io.quarkiverse.mcp.server.ToolInputGuardrail;
import jakarta.enterprise.context.ApplicationScoped;

@ApplicationScoped
public class McpTopLevelNullInputGuardrail implements ToolInputGuardrail {
    private static final String NULL_ARGUMENT_MESSAGE = "Tool arguments must not contain top-level null values";

    @Override
    public void apply(ToolInputContext context) {
        if (context.getArguments().getMap().values().stream().anyMatch(value -> value == null)) {
            throw new McpException(NULL_ARGUMENT_MESSAGE, JsonRpcErrorCodes.INVALID_PARAMS);
        }
    }
}
