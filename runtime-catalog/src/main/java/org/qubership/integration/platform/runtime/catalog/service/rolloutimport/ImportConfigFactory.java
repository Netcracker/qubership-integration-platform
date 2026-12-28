package org.qubership.integration.platform.runtime.catalog.service.rolloutimport;

import org.qubership.integration.platform.io.readers.system.ApiOwnershipException;
import org.qubership.integration.platform.runtime.catalog.configuration.ApplicationJsonSchemaProperties;
import org.qubership.integration.platform.runtime.catalog.model.ImportConfig;
import org.qubership.integration.platform.runtime.catalog.rest.v3.dto.rolloutimport.RolloutImportConfigurationItem;
import org.qubership.integration.platform.runtime.catalog.rest.v3.dto.rolloutimport.RolloutImportPackageContent;
import org.qubership.integration.platform.runtime.catalog.rest.v3.dto.rolloutimport.RolloutImportResourceItem;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Component
public class ImportConfigFactory {

    private final ApplicationJsonSchemaProperties schemas;

    public ImportConfigFactory(ApplicationJsonSchemaProperties schemas) {
        this.schemas = schemas;
    }

    public ImportConfig fromPackageContent(RolloutImportPackageContent packageContent) {
        if (packageContent == null) {
            return empty();
        }
        return fromConfigurationsAndResources(
                packageContent.getConfigurations(),
                packageContent.getResources()
        );
    }

    public ImportConfig fromConfigurationsAndResources(
            List<RolloutImportConfigurationItem> configurations,
            List<RolloutImportResourceItem> resourceItems
    ) {
        Map<String, RolloutImportConfigurationItem> chains = new HashMap<>();
        Map<String, RolloutImportConfigurationItem> services = new HashMap<>();
        Map<String, RolloutImportConfigurationItem> specificationGroups = new HashMap<>();
        Map<String, RolloutImportConfigurationItem> specifications = new HashMap<>();
        Map<String, RolloutImportConfigurationItem> commonVariables = new HashMap<>();
        Map<String, RolloutImportConfigurationItem> contextServices = new HashMap<>();
        Map<String, byte[]> resources = new HashMap<>();

        if (configurations != null) {
            for (RolloutImportConfigurationItem configuration : configurations) {
                String schema = configuration.getSchema();
                String id = configuration.getId();
                if (schemas.isChain(schema)) {
                    chains.put(id, configuration);
                } else if (schemas.isService(schema)) {
                    services.put(id, configuration);
                } else if (schemas.isSpecificationGroup(schema) || schemas.isApiGroup(schema)) {
                    if (specificationGroups.putIfAbsent(id, configuration) != null) {
                        throw new ApiOwnershipException("API group " + id + " has multiple files");
                    }
                } else if (schemas.isSpecification(schema) || schemas.isApi(schema)) {
                    if (specifications.putIfAbsent(id, configuration) != null) {
                        throw new ApiOwnershipException("API " + id + " has multiple files");
                    }
                } else if (schemas.isContextService(schema)) {
                    contextServices.put(id, configuration);
                }
            }
        }

        if (resourceItems != null) {
            for (RolloutImportResourceItem resource : resourceItems) {
                String name = resource.getName();
                byte[] content = decodeResourceContent(resource);
                if (resources.containsKey(name) && !Arrays.equals(resources.get(name), content)) {
                    throw new ApiOwnershipException("Package resources named \"" + name + "\" have different contents. "
                            + "Use distinct resource paths for each service.");
                }
                resources.put(name, content);
            }
        }

        return new ImportConfig(
                chains,
                services,
                specificationGroups,
                specifications,
                commonVariables,
                contextServices,
                resources
        );
    }

    public ImportConfig empty() {
        return new ImportConfig(
                Collections.emptyMap(),
                Collections.emptyMap(),
                Collections.emptyMap(),
                Collections.emptyMap(),
                Collections.emptyMap(),
                Collections.emptyMap(),
                Collections.emptyMap()
        );
    }

    private byte[] decodeResourceContent(RolloutImportResourceItem resource) {
        String content = resource.getResourceContent();
        if (Boolean.TRUE.equals(resource.getEncoded())) {
            return Base64.getDecoder().decode(content);
        }
        return content == null ? null : content.getBytes(StandardCharsets.UTF_8);
    }
}
