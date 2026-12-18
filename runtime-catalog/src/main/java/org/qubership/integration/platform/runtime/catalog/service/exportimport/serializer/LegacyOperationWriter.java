package org.qubership.integration.platform.runtime.catalog.service.exportimport.serializer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import org.qubership.integration.platform.io.readers.migrations.system.ServiceFormatException;
import org.qubership.integration.platform.parsers.impl.SwaggerSpecificationParser;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.SpecificationImportException;
import org.qubership.integration.platform.runtime.catalog.model.system.OperationProtocol;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SystemModel;
import org.qubership.integration.platform.runtime.catalog.service.extractor.OperationSchemaExtractor;

import java.util.Map;

import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.CONTENT;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.ID;
import static org.qubership.integration.platform.runtime.catalog.service.exportimport.serializer.ServiceExportErrors.formatFailure;

final class LegacyOperationWriter {
    private static final String OPERATIONS = "operations";
    private static final String SPECIFICATION = "specification";
    private static final String REQUEST_SCHEMA = "requestSchema";
    private static final String RESPONSE_SCHEMAS = "responseSchemas";

    private final YAMLMapper yamlMapper;
    private final OperationSchemaExtractor schemaExtractor;

    LegacyOperationWriter(YAMLMapper yamlMapper, OperationSchemaExtractor schemaExtractor) {
        this.yamlMapper = yamlMapper;
        this.schemaExtractor = schemaExtractor;
    }

    void write(ObjectNode document, SystemModel model) {
        JsonNode operations = document.path(CONTENT).path(OPERATIONS);
        if (operations.isEmpty()) {
            return;
        }
        Map<String, OperationSchemaExtractor.Schemas> schemas;
        try {
            schemas = schemaExtractor.resolveAll(model);
        } catch (OperationSchemaExtractor.OperationNotMatchedException e) {
            throw formatFailure(
                    model,
                    "Operation " + e.getOperationId() + " does not match an operation in " + e.getSourceNames(),
                    "Correct the operation in the API version or in " + e.getSourceNames() + ", then retry the export.",
                    e);
        } catch (SpecificationImportException e) {
            throw legacySchemaFailure(model, e.getMessage(), e);
        }
        boolean openApi = model.isApi() && model.protocol() == OperationProtocol.HTTP;
        for (JsonNode operation : operations) {
            String operationId = operation.path(ID).asText();
            OperationSchemaExtractor.Schemas extracted = schemas.get(operationId);
            if (extracted == null) {
                throw legacySchemaFailure(model, "Cannot derive schemas for operation " + operationId, null);
            }
            ObjectNode operationObject = (ObjectNode) operation;
            setDerivedSchema(operationObject, REQUEST_SCHEMA, extracted.requestSchema());
            setDerivedSchema(operationObject, RESPONSE_SCHEMAS, extracted.responseSchemas());
            if (extracted.specification() != null
                    && (!operation.hasNonNull(SPECIFICATION)
                    || schemaExtractor.isMetadataStub(model, operation.get(SPECIFICATION)))) {
                operationObject.set(SPECIFICATION, extracted.specification());
            } else if (openApi && extracted.specification() != null) {
                SwaggerSpecificationParser.alignComponentReferences(operationObject.path(SPECIFICATION), extracted.specification());
            }
        }
    }

    private static ServiceFormatException legacySchemaFailure(SystemModel model, String reason, Throwable cause) {
        return formatFailure(model, reason, "Restore the API sources and retry.", cause);
    }

    private void setDerivedSchema(ObjectNode operation, String field, Map<String, JsonNode> schema) {
        if (schema != null && !operation.hasNonNull(field)) {
            operation.set(field, yamlMapper.valueToTree(schema));
        }
    }
}
