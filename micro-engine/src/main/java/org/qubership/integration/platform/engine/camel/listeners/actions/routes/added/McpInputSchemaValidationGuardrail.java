package org.qubership.integration.platform.engine.camel.listeners.actions.routes.added;

import io.quarkiverse.mcp.server.McpException;
import io.quarkiverse.mcp.server.ToolInputGuardrail;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.qubership.integration.platform.engine.camel.JsonMessageValidator;
import org.qubership.integration.platform.engine.errorhandling.ValidationException;

@ApplicationScoped
public class McpInputSchemaValidationGuardrail implements ToolInputGuardrail {
    private static final int INVALID_PARAMS = -32602;
    private static final String INPUT_SCHEMA = "inputSchema";

    private final JsonMessageValidator jsonMessageValidator;

    @Inject
    public McpInputSchemaValidationGuardrail(JsonMessageValidator jsonMessageValidator) {
        this.jsonMessageValidator = jsonMessageValidator;
    }

    @Override
    public void apply(ToolInputContext context) {
        Object inputSchema = context.getTool().asJson().getValue(INPUT_SCHEMA);
        if (inputSchema == null) {
            return;
        }

        try {
            jsonMessageValidator.validate(context.getArguments().encode(), inputSchema.toString());
        } catch (ValidationException exception) {
            throw new McpException(exception.getMessage(), exception, INVALID_PARAMS);
        }
    }
}
