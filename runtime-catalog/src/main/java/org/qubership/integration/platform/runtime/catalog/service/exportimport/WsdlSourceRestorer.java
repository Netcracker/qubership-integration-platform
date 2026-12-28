package org.qubership.integration.platform.runtime.catalog.service.exportimport;

import lombok.RequiredArgsConstructor;
import org.qubership.integration.platform.io.readers.system.ApiOwnershipException;
import org.qubership.integration.platform.parsers.impl.WsdlSpecificationParser;
import org.qubership.integration.platform.parsers.model.ParsedOperation;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.Operation;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationSource;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SystemModel;
import org.qubership.integration.platform.runtime.catalog.service.extractor.OperationSchemaExtractor;
import org.springframework.data.auditing.AuditingHandler;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

@RequiredArgsConstructor
final class WsdlSourceRestorer {
    private final OperationSchemaExtractor schemaExtractor;
    private final AuditingHandler auditingHandler;

    boolean restore(SystemModel existing, SystemModel incoming) {
        List<SpecificationSource> originals = existing.getSpecificationSources();
        List<SpecificationSource> supplied = incoming.getSpecificationSources();
        if (!existing.isApi() || !incoming.isApi() || originals.size() != supplied.size()
                || originals.stream().noneMatch(source -> source.getSource() == null)
                || supplied.stream().anyMatch(source -> source.getSource() == null)) {
            return false;
        }
        Map<String, SpecificationSource> byId = new HashMap<>();
        for (SpecificationSource source : supplied) {
            if (byId.putIfAbsent(source.getId(), source) != null) {
                return false;
            }
        }
        if (originals.stream().anyMatch(original -> !canRestoreSource(original, byId.get(original.getId())))) {
            return false;
        }
        Map<String, Operation> saved = existing.getOperations().stream()
                .collect(Collectors.toMap(Operation::getId, Function.identity()));
        for (Operation candidate : incoming.getOperations()) {
            Operation operation = saved.remove(candidate.getId());
            if (operation == null) {
                operation = saved.remove(ImportedOperationIds.replacementId(existing.getId(), candidate.getId()));
            }
            if (operation == null || !Objects.equals(operation.getName(), candidate.getName())
                    || !Objects.equals(operation.getMethod(), candidate.getMethod())
                    || !Objects.equals(operation.getPath(), candidate.getPath())
                    || !Objects.equals(operation.getSpecification(), candidate.getSpecification())) {
                return false;
            }
        }
        if (!saved.isEmpty()) {
            return false;
        }
        verifyRestoredWsdlSources(existing, supplied);
        for (SpecificationSource original : originals) {
            if (original.getSource() == null) {
                original.setSource(byId.get(original.getId()).getSource());
                auditingHandler.markModified(original);
            }
        }
        auditingHandler.markModified(existing);
        return true;
    }

    private void verifyRestoredWsdlSources(SystemModel existing, List<SpecificationSource> supplied) {
        Map<String, List<ParsedOperation>> locators = schemaExtractor.readWsdlOperationLocators(supplied);
        for (Operation operation : existing.getOperations()) {
            if (WsdlSpecificationParser.findUniqueBinding(
                    locators.getOrDefault(operation.getName(), List.of()), operation.getSpecification()) == null) {
                throw new ApiOwnershipException("Cannot restore WSDL sources for API '" + existing.getId()
                        + "'. Check the saved WSDL locator for operation '" + operation.getId() + "' and retry.");
            }
        }
    }

    private static boolean canRestoreSource(SpecificationSource original, SpecificationSource replacement) {
        return replacement != null && Objects.equals(original.getName(), replacement.getName())
                && Objects.equals(original.getArchiveFilePath(), replacement.getArchiveFilePath())
                && original.isMainSource() == replacement.isMainSource()
                && (original.getSource() == null || original.getSource().equals(replacement.getSource()));
    }
}
