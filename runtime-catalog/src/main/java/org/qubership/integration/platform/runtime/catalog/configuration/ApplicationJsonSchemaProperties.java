package org.qubership.integration.platform.runtime.catalog.configuration;

import lombok.Getter;
import lombok.Setter;
import org.qubership.integration.platform.io.model.exportimport.system.ServiceDocument;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@Getter
@Setter
@ConfigurationProperties(prefix = "cip.json.schemas")
public class ApplicationJsonSchemaProperties {
    private static final String URI_PREFIX =
            "http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/";

    private static final String SPECIFICATION_GROUP_NAME = "specification-group";
    private static final String SPECIFICATION_NAME = "specification";

    // Import also accepts these URIs, which exports wrote before the move to the CIP namespace.
    private static final String LEGACY_URI_PREFIX = "http://qubership.org/schemas/product/qip/";
    private static final String LEGACY_CHAIN = LEGACY_URI_PREFIX + "chain";
    private static final String LEGACY_SERVICE = LEGACY_URI_PREFIX + "service";
    private static final String LEGACY_CONTEXT_SERVICE = LEGACY_URI_PREFIX + "context-service";
    private static final String LEGACY_MCP_SERVICE = LEGACY_URI_PREFIX + "mcp-service";
    private static final String LEGACY_SPECIFICATION_GROUP = LEGACY_URI_PREFIX + SPECIFICATION_GROUP_NAME;
    private static final String LEGACY_SPECIFICATION = LEGACY_URI_PREFIX + SPECIFICATION_NAME;

    private static final String DEFAULT_API = ServiceDocument.schema(ServiceDocument.API);
    private static final String DEFAULT_API_GROUP = ServiceDocument.schema(ServiceDocument.API_GROUP);
    private static final String DEFAULT_EXTERNAL_SERVICE = ServiceDocument.schema("external-service");
    private static final String DEFAULT_INTERNAL_SERVICE = ServiceDocument.schema("internal-service");
    private static final String DEFAULT_IMPLEMENTED_SERVICE = ServiceDocument.schema("implemented-service");

    private String api = DEFAULT_API;
    private String apiGroup = DEFAULT_API_GROUP;
    private String externalService = DEFAULT_EXTERNAL_SERVICE;
    private String internalService = DEFAULT_INTERNAL_SERVICE;
    private String implementedService = DEFAULT_IMPLEMENTED_SERVICE;
    private String chain = URI_PREFIX + "chain";
    private String service = URI_PREFIX + "service";
    private String contextService = URI_PREFIX + "context-service";
    private String mcpService = URI_PREFIX + "mcp-service";
    private String specificationGroup = URI_PREFIX + SPECIFICATION_GROUP_NAME;
    private String specification = URI_PREFIX + SPECIFICATION_NAME;

    public boolean isChain(String schema) {
        return chain.equals(schema) || LEGACY_CHAIN.equals(schema);
    }

    public boolean isService(String schema) {
        return service.equals(schema) || LEGACY_SERVICE.equals(schema) || canonicalTypedServiceSchema(schema) != null;
    }

    public boolean isApi(String schema) {
        return api.equals(schema) || DEFAULT_API.equals(schema);
    }

    public boolean isApiGroup(String schema) {
        return apiGroup.equals(schema) || DEFAULT_API_GROUP.equals(schema);
    }

    public String canonicalSchema(String schema) {
        if (isApi(schema)) {
            return DEFAULT_API;
        }
        if (isApiGroup(schema)) {
            return DEFAULT_API_GROUP;
        }
        if (isSpecification(schema)) {
            return URI_PREFIX + SPECIFICATION_NAME;
        }
        if (isSpecificationGroup(schema)) {
            return URI_PREFIX + SPECIFICATION_GROUP_NAME;
        }
        String typedService = canonicalTypedServiceSchema(schema);
        return typedService != null ? typedService : schema;
    }

    public String canonicalTypedServiceSchema(String schema) {
        if (schema == null) {
            return null;
        }
        String normalized = schema.split("[#?]", 2)[0];
        if (matchesTypedServiceSchema(schema, normalized, externalService, "external-service")) {
            return DEFAULT_EXTERNAL_SERVICE;
        }
        if (matchesTypedServiceSchema(schema, normalized, internalService, "internal-service")) {
            return DEFAULT_INTERNAL_SERVICE;
        }
        if (matchesTypedServiceSchema(schema, normalized, implementedService, "implemented-service")) {
            return DEFAULT_IMPLEMENTED_SERVICE;
        }
        return null;
    }

    private static boolean matchesTypedServiceSchema(
            String rawSchema, String normalizedSchema, String configuredSchema, String kind) {
        return configuredSchema.equals(rawSchema)
                || configuredSchema.equals(normalizedSchema)
                || ServiceDocument.schema(kind).equals(normalizedSchema)
                || (LEGACY_URI_PREFIX + kind + ".schema.yaml").equals(normalizedSchema);
    }

    public boolean isContextService(String schema) {
        return contextService.equals(schema) || LEGACY_CONTEXT_SERVICE.equals(schema);
    }

    public boolean isMcpService(String schema) {
        return mcpService.equals(schema) || LEGACY_MCP_SERVICE.equals(schema);
    }

    public boolean isSpecificationGroup(String schema) {
        return specificationGroup.equals(schema) || LEGACY_SPECIFICATION_GROUP.equals(schema);
    }

    public boolean isSpecification(String schema) {
        return specification.equals(schema) || LEGACY_SPECIFICATION.equals(schema);
    }
}
