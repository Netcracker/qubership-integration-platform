package org.qubership.integration.platform.runtime.catalog.service.rolloutimport.converter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.qubership.integration.platform.io.readers.migrations.common.MigrationUtil;
import org.qubership.integration.platform.io.readers.migrations.system.ServiceImportFileMigration;
import org.qubership.integration.platform.io.readers.system.ApiOwnershipException;
import org.qubership.integration.platform.io.readers.system.ServiceDocumentValidator;
import org.qubership.integration.platform.runtime.catalog.configuration.ApplicationJsonSchemaProperties;
import org.qubership.integration.platform.runtime.catalog.rest.v3.dto.rolloutimport.RolloutImportConfigurationItem;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.stream.StreamSupport;

import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.RESOURCES_FOLDER_PREFIX;
import static org.qubership.integration.platform.io.model.exportimport.system.ServiceDocument.SCHEMA;
import static org.qubership.integration.platform.io.model.exportimport.system.ServiceDocument.SPECIFICATIONS;
import static org.qubership.integration.platform.io.readers.migrations.ImportFileMigration.IMPORT_MIGRATIONS_FIELD;
import static org.qubership.integration.platform.io.readers.system.ServiceFileUtil.archiveNameForId;
import static org.qubership.integration.platform.io.readers.system.ServiceFileUtil.generateApiFileExportName;
import static org.qubership.integration.platform.io.readers.system.ServiceFileUtil.generateApiGroupFileExportName;
import static org.qubership.integration.platform.io.readers.system.ServiceFileUtil.generateMainSystemFileExportName;
import static org.qubership.integration.platform.io.readers.system.ServiceFileUtil.generateSpecificationFileExportName;
import static org.qubership.integration.platform.io.readers.system.ServiceFileUtil.generateSpecificationGroupFileExportName;
import static org.qubership.integration.platform.runtime.catalog.util.ExportImportUtils.generateMainContextServiceFileExportName;
import static org.qubership.integration.platform.runtime.catalog.util.ExportImportUtils.resolveServiceArchivePath;

@Slf4j
@Component
public class ServiceConfigurationsToFilesConverter {

    private static final String SPECIFICATION_FILE_NAME_FIELD_KEY = "fileName";

    private final ObjectMapper objectMapper;
    private final ApplicationJsonSchemaProperties schemas;
    private final List<ServiceImportFileMigration> serviceImportFileMigrations;

    public ServiceConfigurationsToFilesConverter(
            @Qualifier("primaryObjectMapper") ObjectMapper objectMapper,
            List<ServiceImportFileMigration> serviceImportFileMigrations,
            ApplicationJsonSchemaProperties schemas
    ) {
        this.objectMapper = objectMapper;
        this.schemas = schemas;
        this.serviceImportFileMigrations = serviceImportFileMigrations;
    }

    public Map<Path, byte[]> convert(
            Map<String, RolloutImportConfigurationItem> serviceConfigs,
            Map<String, RolloutImportConfigurationItem> specificationConfigs,
            Map<String, RolloutImportConfigurationItem> specGroupConfigs,
            Map<String, RolloutImportConfigurationItem> contextServiceConfigs,
            Map<String, byte[]> resources
    ) throws JsonProcessingException {
        Map<Path, byte[]> files = new HashMap<>();
        convertServices(files, serviceConfigs, id -> generateMainSystemFileExportName(id, false));
        convertServices(files, contextServiceConfigs, id -> generateMainContextServiceFileExportName(id, false));
        convertSpecGroups(files, serviceConfigs, specGroupConfigs);
        convertSpecifications(files, serviceConfigs, specGroupConfigs, specificationConfigs, resources);
        return files;
    }

    private void convertServices(
            Map<Path, byte[]> files,
            Map<String, RolloutImportConfigurationItem> serviceConfigs,
            UnaryOperator<String> fileNameBuilder
    ) throws JsonProcessingException {
        for (Map.Entry<String, RolloutImportConfigurationItem> serviceConfig : serviceConfigs.entrySet()) {
            JsonNode contentNode = serviceConfig.getValue().getContent();
            if (contentNode instanceof ObjectNode serviceContent) {
                serviceContent.putIfAbsent(
                        IMPORT_MIGRATIONS_FIELD,
                        TextNode.valueOf(MigrationUtil.formatVersions(serviceImportFileMigrations))
                );
            }

            String serviceId = serviceConfig.getKey();
            Path serviceDirectory = Path.of(archiveNameForId(serviceId));
            String serviceFileName = fileNameBuilder.apply(serviceId);
            RolloutImportConfigurationItem item = serviceConfig.getValue();
            Path serviceFile = serviceDirectory.resolve(serviceFileName);
            String canonicalSchema = schemas.canonicalTypedServiceSchema(item.getSchema());
            if (canonicalSchema == null || canonicalSchema.equals(item.getSchema())) {
                putYaml(files, serviceFile, item);
            } else {
                ObjectNode document = objectMapper.valueToTree(item);
                document.put(SCHEMA, canonicalSchema);
                files.put(serviceFile, objectMapper.writeValueAsBytes(document));
            }
        }
    }

    private void convertSpecGroups(
            Map<Path, byte[]> files,
            Map<String, RolloutImportConfigurationItem> serviceConfigs,
            Map<String, RolloutImportConfigurationItem> specGroupConfigs
    ) throws JsonProcessingException {
        for (Map.Entry<String, RolloutImportConfigurationItem> specGroupConfig : specGroupConfigs.entrySet()) {
            String specGroupId = specGroupConfig.getKey();
            String serviceId = getParentId(specGroupConfig.getValue().getContent());

            if (serviceId == null) {
                log.error("SpecGroup {} is missing /content/parentId", specGroupId);
                continue;
            }
            if (!serviceConfigs.containsKey(serviceId)) {
                log.error("SpecGroup {} refers to non-existing service {}", specGroupId, serviceId);
                continue;
            }

            Path serviceDirectory = Path.of(archiveNameForId(serviceId));
            String specGroupFileName = schemas.isApiGroup(specGroupConfig.getValue().getSchema())
                    ? generateApiGroupFileExportName(specGroupId)
                    : generateSpecificationGroupFileExportName(specGroupId, false);
            putYaml(files, serviceDirectory.resolve(specGroupFileName), specGroupConfig.getValue());
        }
    }

    private void convertSpecifications(
            Map<Path, byte[]> files,
            Map<String, RolloutImportConfigurationItem> serviceConfigs,
            Map<String, RolloutImportConfigurationItem> specGroupConfigs,
            Map<String, RolloutImportConfigurationItem> specificationConfigs,
            Map<String, byte[]> resources
    ) throws JsonProcessingException {
        Map<String, String> apiOwners = readApiOwners(specGroupConfigs);
        for (Map.Entry<String, RolloutImportConfigurationItem> specificationConfig : specificationConfigs.entrySet()) {
            String specificationId = specificationConfig.getKey();
            RolloutImportConfigurationItem item = specificationConfig.getValue();
            boolean isApi = schemas.isApi(item.getSchema());
            String specGroupId = isApi ? apiOwners.get(specificationId) : getParentId(item.getContent());

            if (specGroupId == null) {
                if (isApi) {
                    throw new ApiOwnershipException("API " + specificationId + " has no group in the package");
                }
                log.error("Specification {} is missing /content/parentId", specificationId);
                continue;
            }

            RolloutImportConfigurationItem specGroupNode = specGroupConfigs.get(specGroupId);
            if (specGroupNode == null) {
                log.error("Specification {} refers to non-existing specGroup {}", specificationId, specGroupId);
                continue;
            }

            String serviceId = getParentId(specGroupNode.getContent());
            if (serviceId == null) {
                log.error("SpecGroup {} (from specification {}) is missing /content/parentId", specGroupId, specificationId);
                continue;
            }

            if (!serviceConfigs.containsKey(serviceId)) {
                log.error("Specification {} refers to non-existing service {}", specificationId, serviceId);
                continue;
            }

            Path serviceDirectory = Path.of(archiveNameForId(serviceId));
            String specificationFileName = isApi ? generateApiFileExportName(specificationId)
                    : generateSpecificationFileExportName(specificationId, false);
            putYaml(files, serviceDirectory.resolve(specificationFileName), item);

            List<String> specPaths = isApi
                    ? StreamSupport.stream(item.getContent().path(SPECIFICATIONS).spliterator(), false)
                            .map(resource -> resource.path("filePath").asText()).toList()
                    : item.getContent().findValuesAsText(SPECIFICATION_FILE_NAME_FIELD_KEY);
            for (String specPath : specPaths) {
                Path target = isApi
                        ? resolveServiceArchivePath(serviceDirectory.resolve("resources"),
                                StringUtils.removeStart(specPath, RESOURCES_FOLDER_PREFIX))
                        : resolveServiceArchivePath(serviceDirectory, specPath);
                String specFileName = target.getFileName().toString();
                byte[] resource = resources.get(specPath);
                if (resource == null && isApi) {
                    resource = resources.get(StringUtils.removeStart(specPath, RESOURCES_FOLDER_PREFIX));
                    if (resource == null) {
                        throw new ApiOwnershipException("Missing package resource '" + specPath + "' for API '" + specificationId + "'.");
                    }
                } else if (resource == null) {
                    resource = resources.get(specFileName);
                }
                if (resource != null) {
                    files.put(target, resource);
                } else {
                    log.error("Specification file name {} does not exist in package resources", specFileName);
                }
            }
        }
    }

    private static Map<String, String> readApiOwners(Map<String, RolloutImportConfigurationItem> groups) {
        Map<String, String> owners = new HashMap<>();
        groups.forEach((groupId, group) ->
                ServiceDocumentValidator.collectGroupApiOwners(owners, groupId, group.getContent()));
        return owners;
    }

    private static String getParentId(JsonNode node) {
        JsonNode parentIdNode = node.at("/parentId");
        return (parentIdNode.isMissingNode() || parentIdNode.isNull()) ? null : parentIdNode.asText();
    }

    private void putYaml(Map<Path, byte[]> files, Path path, RolloutImportConfigurationItem configurationItem) throws JsonProcessingException {
        files.put(path, objectMapper.writeValueAsBytes(configurationItem));
    }
}
