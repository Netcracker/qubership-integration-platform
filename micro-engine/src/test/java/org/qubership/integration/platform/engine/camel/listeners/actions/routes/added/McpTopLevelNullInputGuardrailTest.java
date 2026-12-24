package org.qubership.integration.platform.engine.camel.listeners.actions.routes.added;

import io.quarkiverse.mcp.server.McpException;
import io.quarkiverse.mcp.server.ToolInputGuardrail;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class McpTopLevelNullInputGuardrailTest {
    @Mock
    private ToolInputGuardrail.ToolInputContext context;

    private final McpTopLevelNullInputGuardrail guardrail = new McpTopLevelNullInputGuardrail();

    @Test
    void shouldRejectTopLevelNullArgumentsWithInvalidParams() {
        when(context.getArguments()).thenReturn(new JsonObject().put("name", "valid").put("optional", null));

        McpException exception = assertThrows(McpException.class, () -> guardrail.apply(context));

        assertEquals(-32602, exception.getJsonRpcErrorCode());
    }

    @Test
    void shouldAllowArgumentsThatDoNotMatchInputSchema() {
        when(context.getArguments()).thenReturn(new JsonObject().put("name", 7).put("extra", "allowed"));

        assertDoesNotThrow(() -> guardrail.apply(context));
    }

    @Test
    void shouldAllowNullsNestedInArguments() {
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("nested", null);
        when(context.getArguments()).thenReturn(new JsonObject().put("metadata", metadata));

        assertDoesNotThrow(() -> guardrail.apply(context));
    }
}
