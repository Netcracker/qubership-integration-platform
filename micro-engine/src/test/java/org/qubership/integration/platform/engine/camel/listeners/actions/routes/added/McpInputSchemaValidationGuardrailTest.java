package org.qubership.integration.platform.engine.camel.listeners.actions.routes.added;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkiverse.mcp.server.McpException;
import io.quarkiverse.mcp.server.ToolInputGuardrail;
import io.quarkiverse.mcp.server.ToolManager;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.engine.camel.JsonMessageValidator;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class McpInputSchemaValidationGuardrailTest {
    private static final String INPUT_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "name": {
                  "type": "string"
                }
              }
            }
            """;

    @Mock
    private ToolInputGuardrail.ToolInputContext context;

    @Mock
    private ToolManager.ToolInfo toolInfo;

    private McpInputSchemaValidationGuardrail guardrail;

    @BeforeEach
    void setUp() throws JsonProcessingException {
        guardrail = new McpInputSchemaValidationGuardrail(new JsonMessageValidator(new ObjectMapper()));
        when(context.getTool()).thenReturn(toolInfo);
        when(toolInfo.asJson()).thenReturn(new JsonObject()
                .put("inputSchema", new ObjectMapper().readTree(INPUT_SCHEMA)));
    }

    @Test
    void shouldRejectArgumentsOutsideInputSchemaWithInvalidParams() {
        when(context.getArguments()).thenReturn(new JsonObject(Collections.singletonMap("name", null)));

        McpException exception = assertThrows(McpException.class, () -> guardrail.apply(context));

        assertEquals(-32602, exception.getJsonRpcErrorCode());
    }

    @Test
    void shouldAllowArgumentsThatMatchInputSchema() {
        when(context.getArguments()).thenReturn(new JsonObject().put("name", "valid"));

        assertDoesNotThrow(() -> guardrail.apply(context));
    }
}
