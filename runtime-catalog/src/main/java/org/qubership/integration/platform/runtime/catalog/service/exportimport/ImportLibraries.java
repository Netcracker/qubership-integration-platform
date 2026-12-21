package org.qubership.integration.platform.runtime.catalog.service.exportimport;

import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.qubership.integration.platform.runtime.catalog.model.system.OperationProtocol;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.IntegrationSystem;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationGroup;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SystemModel;
import org.qubership.integration.platform.runtime.catalog.service.SystemModelService;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@RequiredArgsConstructor
final class ImportLibraries {
    private static final String LIB_COMPILATION_ERROR = "Failed to compile libraries for service specifications: ";
    private final String serviceId;
    private final SystemModelService systemModelService;
    private final Map<String, byte[]> compiled = new HashMap<>();
    private final Map<String, String> errors = new HashMap<>();

    static List<SystemModel> newGrpcModels(IntegrationSystem system, IntegrationSystem previous) {
        if (previous == null) {
            return system.getSpecificationGroups().stream().flatMap(group -> group.getSystemModels().stream()).toList();
        }
        Set<String> modelIds = new HashSet<>();
        Map<String, Set<String>> versionsByGroup = new HashMap<>();
        for (SpecificationGroup group : previous.getSpecificationGroups()) {
            Set<String> versions = versionsByGroup.computeIfAbsent(group.getId(), ignored -> new HashSet<>());
            for (SystemModel model : group.getSystemModels()) {
                modelIds.add(model.getId());
                versions.add(model.effectiveVersion());
            }
        }
        return system.getSpecificationGroups().stream().flatMap(group -> {
            Set<String> existingVersions = versionsByGroup.getOrDefault(group.getId(), Set.of());
            return group.getSystemModels().stream().filter(model -> !modelIds.contains(model.getId())
                    && !existingVersions.contains(model.effectiveVersion()));
        }).toList();
    }

    void compileGrpc(Collection<SystemModel> models) {
        for (SystemModel model : models) {
            try {
                compiled.put(model.getId(),
                        systemModelService.compileGrpcLibrary(model.getId(), model.getSpecificationSources()));
            } catch (Exception exception) {
                errors.put(model.getId(), formatGrpcCompilationError(serviceId, model.getId(), exception));
            }
        }
    }

    void requirePrepared(Collection<SystemModel> models) {
        List<SystemModel> missing = models.stream().filter(model -> model.protocol() == OperationProtocol.GRPC
                && !compiled.containsKey(model.getId()) && !errors.containsKey(model.getId())).toList();
        if (!missing.isEmpty()) {
            throw new GrpcCompilationRequired(missing);
        }
    }

    static final class GrpcCompilationRequired extends RuntimeException {
        final List<SystemModel> models;

        private GrpcCompilationRequired(List<SystemModel> models) {
            this.models = models;
        }
    }

    void attach(Collection<SystemModel> models) {
        requirePrepared(models);
        StringBuilder failures = new StringBuilder();
        for (SystemModel model : models) {
            String id = model.getId();
            if (errors.containsKey(id)) {
                failures.append(errors.get(id)).append(" ");
                continue;
            }
            try {
                if (compiled.containsKey(id)) {
                    systemModelService.attachCompiledLibrary(model, compiled.get(id));
                } else {
                    systemModelService.patchModelWithCompiledLibrary(model);
                }
            } catch (Exception exception) {
                failures.append(model.protocol() == OperationProtocol.GRPC
                        ? formatGrpcCompilationError(serviceId, id, exception)
                        : exception.getMessage()).append(" ");
            }
        }
        if (!failures.isEmpty()) {
            throw new RuntimeException(LIB_COMPILATION_ERROR + failures);
        }
    }

    private static String formatGrpcCompilationError(String serviceId, String modelId, Exception exception) {
        String message = "Cannot compile the gRPC library for service " + serviceId
                + ", API version " + modelId
                + ". Check the Protobuf compiler output for the failing source, then retry the import.";
        Throwable detail = exception;
        while (detail.getCause() != null && detail.getCause() != detail) {
            detail = detail.getCause();
        }
        String diagnostic = StringUtils.defaultIfBlank(detail.getMessage(), exception.getMessage());
        return StringUtils.isBlank(diagnostic) ? message : message + " " + diagnostic;
    }
}
