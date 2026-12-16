package org.qubership.integration.platform.runtime.catalog.service.helpers;

import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import org.qubership.integration.platform.library.constants.CamelOptions;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.Chain;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.element.ChainElement;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.Operation;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SystemModel;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.repository.chain.ElementRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

@Service
public class ElementHelperService {

    private static final String CHAIN_ELEMENT_WITH_ID_NOT_FOUND_MESSAGE = "Can't find chain element with id: ";
    private static final String CHAIN_ATTRIBUTE = "chain";
    private static final String PROPERTIES_ATTRIBUTE = "properties";
    private static final String JSON_EXTRACT_FUNCTION = "jsonb_extract_path_text";

    private final ElementRepository elementRepository;

    @Autowired
    public ElementHelperService(ElementRepository elementRepository) {
        this.elementRepository = elementRepository;
    }

    public ChainElement findById(String id) {
        return elementRepository.findById(id)
                .orElseThrow(() -> new EntityNotFoundException(CHAIN_ELEMENT_WITH_ID_NOT_FOUND_MESSAGE + id));
    }

    public <T extends ChainElement> T findById(String id, Class<T> elementClass) {
        ChainElement element = findById(id);
        if (elementClass.isAssignableFrom(element.getClass())) {
            return elementClass.cast(element);
        }
        return null;
    }

    public boolean isSystemUsedByElement(String systemId) {
        return isSystemUsedByElement(systemId, Set.of());
    }

    public boolean isSystemUsedByElement(String systemId, Set<String> removedChains) {
        return elementRepository.exists((root, query, builder) -> builder.and(
                survivingChain(root, builder, removedChains),
                builder.equal(builder.function(JSON_EXTRACT_FUNCTION, String.class, root.get(PROPERTIES_ATTRIBUTE),
                        builder.literal(CamelOptions.SYSTEM_ID)), systemId)
        ));
    }

    public boolean isSpecificationGroupUsedByElement(String specificationGroupId) {
        return elementRepository.exists((root, query, builder) -> builder.and(
                builder.isNotNull(root.get(CHAIN_ATTRIBUTE)),
                builder.equal(builder
                                .function(
                                        JSON_EXTRACT_FUNCTION,
                                        String.class,
                                        root.<String>get(PROPERTIES_ATTRIBUTE),
                                        builder.literal(CamelOptions.SPECIFICATION_GROUP_ID)
                                ),
                        specificationGroupId)
        ));
    }

    public boolean isSystemModelUsedByElement(String modelId) {
        return elementRepository.exists((root, query, builder) -> builder.and(
                builder.isNotNull(root.get(CHAIN_ATTRIBUTE)),
                builder.equal(builder
                                .function(
                                        JSON_EXTRACT_FUNCTION,
                                        String.class,
                                        root.<String>get(PROPERTIES_ATTRIBUTE),
                                        builder.literal(CamelOptions.MODEL_ID)
                                ),
                        modelId)
        ));
    }

    public boolean isSpecificationUsedByElement(String groupId, List<SystemModel> models) {
        return isSpecificationUsedByElement(groupId, models, Set.of());
    }

    public boolean isSpecificationUsedByElement(String groupId, List<SystemModel> models, Set<String> removedChains) {
        List<String> modelIds = models.stream().map(SystemModel::getId).toList();
        List<String> operationIds = models.stream()
                .flatMap(model -> model.getOperations().stream())
                .map(Operation::getId)
                .toList();
        return elementRepository.exists((root, query, builder) -> {
            List<Predicate> references = new ArrayList<>();
            if (groupId != null) {
                references.add(builder.equal(builder.function(JSON_EXTRACT_FUNCTION, String.class,
                        root.get(PROPERTIES_ATTRIBUTE), builder.literal(CamelOptions.SPECIFICATION_GROUP_ID)), groupId));
            }
            if (!modelIds.isEmpty()) {
                references.add(builder.function(JSON_EXTRACT_FUNCTION, String.class,
                        root.get(PROPERTIES_ATTRIBUTE), builder.literal(CamelOptions.MODEL_ID)).in(modelIds));
            }
            if (!operationIds.isEmpty()) {
                references.add(builder.function(JSON_EXTRACT_FUNCTION, String.class,
                        root.get(PROPERTIES_ATTRIBUTE), builder.literal(CamelOptions.OPERATION_ID)).in(operationIds));
            }
            return builder.and(survivingChain(root, builder, removedChains), builder.or(references.toArray(Predicate[]::new)));
        });
    }

    private static Predicate survivingChain(Root<ChainElement> root, CriteriaBuilder builder, Set<String> removedChains) {
        Path<Object> chain = root.get(CHAIN_ATTRIBUTE);
        return removedChains.isEmpty() ? builder.isNotNull(chain)
                : builder.and(builder.isNotNull(chain), chain.get("id").in(removedChains).not());
    }

    public List<ChainElement> findBySystemIdAndOperationId(String systemId, String operationId) {
        return elementRepository.findAll((root, query, builder) -> builder.and(
                builder.isNotNull(root.get(CHAIN_ATTRIBUTE)),
                builder.equal(builder.function(JSON_EXTRACT_FUNCTION, String.class,
                                root.<String>get(PROPERTIES_ATTRIBUTE), builder.literal(CamelOptions.OPERATION_ID)),
                        operationId
                )
        ));
    }

    public List<ChainElement> findBySystemIdAndSpecificationGroupId(String systemId, String specificationGroupId) {
        return elementRepository.findAll((root, query, builder) -> builder.and(
                builder.isNotNull(root.get(CHAIN_ATTRIBUTE)),
                builder.equal(builder.function(JSON_EXTRACT_FUNCTION, String.class,
                                root.<String>get(PROPERTIES_ATTRIBUTE), builder.literal(CamelOptions.SPECIFICATION_GROUP_ID)),
                        specificationGroupId
                )
        ));
    }

    public List<ChainElement> findBySystemId(String systemId) {
        return elementRepository.findAll((root, query, builder) -> builder.and(
                builder.isNotNull(root.get(CHAIN_ATTRIBUTE)),
                builder.equal(builder.function(JSON_EXTRACT_FUNCTION, String.class,
                                root.<String>get(PROPERTIES_ATTRIBUTE), builder.literal(CamelOptions.SYSTEM_ID)),
                        systemId
                )
        ));
    }

    public List<ChainElement> findByContextServiceId(String contextServiceId) {
        return elementRepository.findAll((root, query, builder) -> builder.and(
                builder.isNotNull(root.get(CHAIN_ATTRIBUTE)),
                builder.equal(builder.function(JSON_EXTRACT_FUNCTION, String.class,
                                root.<String>get(PROPERTIES_ATTRIBUTE), builder.literal(CamelOptions.CONTEXT_SYSTEM_ID)),
                        contextServiceId
                )
        ));
    }

    public List<Chain> findBySystemAndModelId(String systemId, String modelId) {
        List<ChainElement> elements = elementRepository.findAll((root, query, builder) -> builder.and(
                builder.isNotNull(root.get(CHAIN_ATTRIBUTE)),
                builder.equal(builder.function(JSON_EXTRACT_FUNCTION, String.class,
                                root.<String>get(PROPERTIES_ATTRIBUTE), builder.literal(CamelOptions.MODEL_ID)),
                        modelId
                )
        ));
        return getElementsChains(elements);
    }

    public List<Chain> findBySystemAndOperationId(String systemId, String operationId) {
        List<ChainElement> elements = findBySystemIdAndOperationId(systemId, operationId);
        return getElementsChains(elements);
    }

    public List<Chain> findBySystemAndGroupId(String systemId, String specificationGroupId) {
        List<ChainElement> elements = findBySystemIdAndSpecificationGroupId(
                systemId, specificationGroupId);
        return getElementsChains(elements);
    }

    public List<Chain> findChainBySystemId(String systemId) {
        List<ChainElement> elements = findBySystemId(systemId);
        return getElementsChains(elements);
    }

    public List<Chain> findChainByContextServiceId(String contextServiceId) {
        List<ChainElement> elements = findByContextServiceId(contextServiceId);
        return getElementsChains(elements);
    }

    /**
     * Chains grouped by the service they use, for every service at once.
     * One query, so a service list does not turn into a query per row.
     */
    public Map<String, List<Chain>> findChainsGroupedBySystemId() {
        List<ChainElement> elements = elementRepository.findAll((root, query, builder) -> builder.and(
                builder.isNotNull(root.get(CHAIN_ATTRIBUTE)),
                builder.isNotNull(builder.function(JSON_EXTRACT_FUNCTION, String.class,
                        root.<String>get(PROPERTIES_ATTRIBUTE), builder.literal(CamelOptions.SYSTEM_ID)))
        ));
        Map<String, List<ChainElement>> systemChainElements = new HashMap<>();
        for (ChainElement element : elements) {
            String systemId = (String) element.getProperty(CamelOptions.SYSTEM_ID);
            if (systemId == null) {
                continue;
            }
            systemChainElements.computeIfAbsent(systemId, s -> new ArrayList<>()).add(element);
        }
        Map<String, List<Chain>> systemChains = new HashMap<>();
        systemChainElements.forEach((key, chainElements) -> systemChains.put(key, getElementsChains(chainElements)));

        return systemChains;
    }

    public Map<String, List<Chain>> findBySystemIdGroupBySpecificationGroup(String systemId) {
        List<ChainElement> elements = findBySystemId(systemId);
        Map<String, List<ChainElement>> specGroupChainElement = new HashMap<>();
        for (ChainElement element : elements) {
            String specificationGroupKey = (String) element.getProperty(CamelOptions.SPECIFICATION_GROUP_ID);
            if (specificationGroupKey == null) {
                continue;
            }
            specGroupChainElement.computeIfAbsent(specificationGroupKey, s -> new ArrayList<>()).add(element);
        }
        Map<String, List<Chain>> specGroupChains = new HashMap<>();
        specGroupChainElement.forEach((key, chainElements) -> specGroupChains.put(key, getElementsChains(chainElements)));

        return specGroupChains;
    }

    private List<Chain> getElementsChains(List<ChainElement> elements) {
        return elements.stream()
                .map(ChainElement::getChain)
                .filter(Objects::nonNull)
                .distinct()
                .collect(Collectors.toList());
    }
}
