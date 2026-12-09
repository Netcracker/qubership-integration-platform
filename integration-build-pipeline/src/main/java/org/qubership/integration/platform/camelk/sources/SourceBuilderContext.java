package org.qubership.integration.platform.camelk.sources;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;

import java.time.Instant;
import java.util.Map;

@Getter
@AllArgsConstructor
@Builder
public class SourceBuilderContext {
    private String domainName;
    private String buildName;
    private Instant buildTimestamp;
    private String createdBy;
    private IntegrationServiceCatalog integrationServiceCatalog;
    @Builder.Default
    private Map<String, String> deployedServiceGatewayPrefixes = Map.of();

    public SourceBuilderContext(
            String domainName,
            String buildName,
            Instant buildTimestamp,
            String createdBy,
            IntegrationServiceCatalog integrationServiceCatalog
    ) {
        this(domainName, buildName, buildTimestamp, createdBy, integrationServiceCatalog, Map.of());
    }
}
