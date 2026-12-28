package org.qubership.integration.platform.runtime.catalog.service.exportimport;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.qubership.integration.platform.io.readers.system.ApiOwnershipException;
import org.qubership.integration.platform.io.readers.system.IntegrationSystemReader.UnreadableServiceDocumentException;
import org.qubership.integration.platform.runtime.catalog.model.exportimport.instructions.ImportEntityType;
import org.qubership.integration.platform.runtime.catalog.model.exportimport.instructions.ImportInstructionAction;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.instructions.ImportInstruction;
import org.qubership.integration.platform.runtime.catalog.rest.v3.dto.exportimport.ImportMode;
import org.qubership.integration.platform.runtime.catalog.rest.v3.dto.exportimport.system.SystemsCommitRequest;
import org.qubership.integration.platform.runtime.catalog.service.SystemModelService;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.deserializer.ServiceDeserializer;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.instructions.ImportInstructionsService;
import org.qubership.integration.platform.runtime.catalog.util.ExportImportUtils;
import org.springframework.util.CollectionUtils;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.SERVICE_YAML_NAME_POSTFIX;
import static org.qubership.integration.platform.runtime.catalog.util.ExportImportUtils.extractSystemIdFromFileName;
import static org.qubership.integration.platform.runtime.catalog.util.ExportImportUtils.extractSystemsFromImportDirectory;

@Slf4j
@RequiredArgsConstructor
final class ArchiveApiOwnershipValidator {
    private final ServiceDeserializer serviceDeserializer;
    private final SystemModelService systemModelService;
    private final ImportInstructionsService importInstructionsService;

    record Conflict(String serviceId, String message) {}

    void verify(File directory, SystemsCommitRequest request, File instructionsFile) {
        if (request == null || request.getImportMode() == ImportMode.NONE) {
            return;
        }
        List<File> files;
        try {
            files = extractSystemsFromImportDirectory(directory.getAbsolutePath(), SERVICE_YAML_NAME_POSTFIX);
        } catch (IOException e) {
            throw new IllegalArgumentException("Cannot read service files", e);
        }
        if (files.isEmpty()) {
            return;
        }
        List<ImportInstruction> instructions = instructionsFile.exists()
                ? importInstructionsService.getImportInstructionsForPreview(instructionsFile)
                : importInstructionsService.getAllImportInstructions();
        Set<String> ignored = instructions.stream()
                .filter(instruction -> instruction.getEntityType() == ImportEntityType.SERVICE
                        && instruction.getAction() == ImportInstructionAction.IGNORE)
                .map(ImportInstruction::getId).collect(Collectors.toSet());
        Set<String> included = files.stream().map(ExportImportUtils::extractSystemIdFromFileName)
                .filter(id -> !ignored.contains(id)).collect(Collectors.toSet());
        List<String> selected = request.getImportMode() == ImportMode.FULL ? List.of() : request.getSystemIds();
        SystemModelService.ImportDeletions deletions = new SystemModelService.ImportDeletions(
                requestedDeletes(instructions, ImportEntityType.CHAIN),
                requestedDeletes(instructions, ImportEntityType.SPECIFICATION),
                requestedDeletes(instructions, ImportEntityType.SPECIFICATION_GROUP),
                requestedDeletes(instructions, ImportEntityType.SERVICE));
        Conflict error = findConflict(files, included, selected, deletions);
        if (error != null) {
            throw new ApiOwnershipException(error.message());
        }
    }

    private static Set<String> requestedDeletes(List<ImportInstruction> instructions, ImportEntityType entityType) {
        return instructions.stream()
                .filter(instruction -> instruction.getEntityType() == entityType && instruction.getAction() == ImportInstructionAction.DELETE)
                .map(ImportInstruction::getId).collect(Collectors.toSet());
    }

    Conflict findConflict(
            List<File> files, Set<String> included, List<String> selected, SystemModelService.ImportDeletions deletions) {
        Map<String, String> archiveOwners = new LinkedHashMap<>();
        Map<String, String> servicesByApi = new HashMap<>();
        for (File file : files) {
            String serviceId = extractSystemIdFromFileName(file);
            if (!included.contains(serviceId) || !CollectionUtils.isEmpty(selected) && !selected.contains(serviceId)) {
                continue;
            }
            try {
                Map<String, String> owners = serviceDeserializer.readApiOwners(file, serviceId);
                owners.forEach((apiId, groupId) -> {
                    String existing = archiveOwners.putIfAbsent(apiId, groupId);
                    if (existing != null) {
                        throw new ApiOwnershipException("API " + apiId + " appears in groups "
                                + existing + " and " + groupId + " in the archive");
                    }
                    servicesByApi.put(apiId, serviceId);
                });
            } catch (UnreadableServiceDocumentException e) {
                // The individual service import reports its read failure.
                log.debug("Cannot check API ownership in " + file.getName(), e);
            } catch (ApiOwnershipException e) {
                return new Conflict(serviceId, e.getMessage());
            }
        }
        return systemModelService.findArchiveOwnershipConflict(archiveOwners, deletions)
                .map(conflict -> new Conflict(servicesByApi.get(conflict.apiId()), conflict.message())).orElse(null);
    }
}
