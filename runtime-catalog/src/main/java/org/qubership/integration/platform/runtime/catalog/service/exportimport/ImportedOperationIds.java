package org.qubership.integration.platform.runtime.catalog.service.exportimport;

import lombok.RequiredArgsConstructor;
import org.qubership.integration.platform.io.model.exportimport.chain.ChainElementExternalEntity;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.Operation;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SystemModel;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.repository.operations.OperationRepository;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.repository.operations.OperationRepository.OperationOwner;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.mapping;
import static java.util.stream.Collectors.toList;
import static org.qubership.integration.platform.library.constants.CamelOptions.MODEL_ID;
import static org.qubership.integration.platform.library.constants.CamelOptions.OPERATION_ID;

@Service
@RequiredArgsConstructor
public class ImportedOperationIds {

    private final OperationRepository operationRepository;

    public void allocate(Collection<SystemModel> models) {
        List<Operation> operations = models.stream().flatMap(model -> model.getOperations().stream()).toList();
        if (operations.isEmpty()) {
            return;
        }

        Set<String> preferredIds = models.stream().flatMap(model -> model.getOperations().stream())
                .map(Operation::getId).collect(Collectors.toSet());
        Set<String> idsToLock = new HashSet<>(preferredIds);
        operations.forEach(operation -> idsToLock.add(replacementId(operation.getSystemModel().getId(), operation.getId())));
        operationRepository.lockImportIds(idsToLock.toArray(String[]::new));

        Set<String> occupied = new HashSet<>(operationRepository.findExistingIds(idsToLock));
        Set<OperationKey> incoming = new HashSet<>();
        for (Operation operation : operations) {
            String modelId = operation.getSystemModel().getId();
            String originalId = operation.getId();
            if (!incoming.add(new OperationKey(modelId, originalId))) {
                throw new IllegalArgumentException("API " + modelId + " contains operation " + originalId + " more than once");
            }
            if (!occupied.add(originalId)) {
                String replacement = replacementId(modelId, originalId);
                if (preferredIds.contains(replacement) || !occupied.add(replacement)) {
                    throw new IllegalArgumentException("Cannot allocate ID for operation " + originalId + " in API " + modelId);
                }
                operation.setId(replacement);
            }
        }
    }

    @Transactional(readOnly = true)
    public Set<String> restoreChainLinks(List<ChainElementExternalEntity> elements) {
        List<ElementOperation> links = new ArrayList<>();
        collectLinks(elements, links);
        if (links.isEmpty()) {
            return Set.of();
        }

        Set<String> possibleIds = new HashSet<>();
        links.forEach(link -> {
            possibleIds.add(link.operationId());
            possibleIds.add(replacementId(link.modelId(), link.operationId()));
        });
        Map<String, String> owners = operationRepository.findOwnersByIds(possibleIds).stream()
                .collect(Collectors.toMap(OperationOwner::getId, OperationOwner::getModelId));
        Set<String> restored = new TreeSet<>();
        List<ElementOperation> unresolved = new ArrayList<>();
        for (ElementOperation link : links) {
            if (link.modelId().equals(owners.get(link.operationId()))) {
                continue;
            }
            String replacement = replacementId(link.modelId(), link.operationId());
            if (link.modelId().equals(owners.get(replacement))) {
                link.properties().put(OPERATION_ID, replacement);
                restored.add(replacement);
            } else {
                unresolved.add(link);
            }
        }
        if (!unresolved.isEmpty()) {
            restoreOriginalIds(unresolved, restored);
        }
        return restored;
    }

    private void restoreOriginalIds(List<ElementOperation> links, Set<String> restored) {
        Set<String> modelIds = links.stream().map(ElementOperation::modelId).collect(Collectors.toSet());
        Map<OperationKey, List<String>> originalIds = operationRepository.findOwnersByModelIds(modelIds).stream()
                .collect(groupingBy(operation -> new OperationKey(operation.getModelId(),
                                replacementId(operation.getModelId(), operation.getId())),
                        mapping(OperationOwner::getId, toList())));
        for (ElementOperation link : links) {
            List<String> originals = originalIds.getOrDefault(new OperationKey(link.modelId(), link.operationId()), List.of());
            if (originals.size() == 1) {
                String original = originals.getFirst();
                link.properties().put(OPERATION_ID, original);
                restored.add(original);
            }
        }
    }

    private static void collectLinks(List<ChainElementExternalEntity> elements, List<ElementOperation> links) {
        for (ChainElementExternalEntity element : elements) {
            Map<String, Object> properties = element.getProperties();
            if (properties != null && properties.get(MODEL_ID) instanceof String modelId
                    && properties.get(OPERATION_ID) instanceof String operationId) {
                links.add(new ElementOperation(modelId, operationId, properties));
            }
            if (element.getChildren() != null) {
                collectLinks(element.getChildren(), links);
            }
        }
    }

    private static String replacementId(String modelId, String operationId) {
        String key = "archive-operation:" + modelId.length() + ":" + modelId + operationId;
        return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString();
    }

    private record OperationKey(String modelId, String operationId) {
    }

    private record ElementOperation(String modelId, String operationId, Map<String, Object> properties) {
    }
}
