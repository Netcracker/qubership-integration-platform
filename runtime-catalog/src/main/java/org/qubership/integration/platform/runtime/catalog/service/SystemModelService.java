/*
 * Copyright 2024-2025 NetCracker Technology Corporation
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.qubership.integration.platform.runtime.catalog.service;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.qubership.integration.platform.codegen.SystemModelCodeGenerator;
import org.qubership.integration.platform.compiler.CompilerService;
import org.qubership.integration.platform.io.readers.system.ApiOwnershipException;
import org.qubership.integration.platform.library.constants.CamelOptions;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.SpecificationDeleteException;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.AbstractLabel;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.actionlog.LogOperation;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.Chain;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.element.ChainElement;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.*;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.repository.system.SystemModelLabelsRepository;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.repository.system.SystemModelRepository;
import org.qubership.integration.platform.runtime.catalog.service.helpers.ElementHelperService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.util.Pair;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.stream.Collectors;

import static java.util.Objects.isNull;
import static org.qubership.integration.platform.runtime.catalog.model.system.SystemModelSource.DISCOVERED;

@Slf4j
@Service
public class SystemModelService extends SystemModelBaseService {

    private final ElementHelperService elementHelperService;

    @Autowired
    public SystemModelService(
            SystemModelRepository systemModelRepository,
            List<SystemModelCodeGenerator> codeGenerators,
            CompilerService compilerService,
            SystemModelLabelsRepository systemModelLabelsRepository,
            ElementHelperService elementHelperService,
            ActionsLogService actionLogger
    ) {
        super(systemModelRepository, codeGenerators, compilerService, systemModelLabelsRepository, actionLogger);
        this.elementHelperService = elementHelperService;
    }

    public void checkSystemModelUniqueness(IntegrationSystem system) {
        for (SpecificationGroup specGroup : CollectionUtils.emptyIfNull(system.getSpecificationGroups())) {
            Set<String> modelIds = CollectionUtils.emptyIfNull(specGroup.getSystemModels()).stream()
                    .map(SystemModel::getId)
                    .collect(Collectors.toSet());
            SystemModel modelDuplicate = systemModelRepository.findFirstByIdInAndSpecificationGroupIdNot(modelIds,
                    specGroup.getId());

            if (modelDuplicate != null) {
                throw new DuplicateKeyException(
                        String.format("Specification %s belongs to group %s and cannot be imported into group %s",
                                modelDuplicate.getId(), modelDuplicate.getSpecificationGroup().getId(), specGroup.getId()));
            }
        }
    }

    public void checkApiOwnership(Collection<String> apiIds, String groupId) {
        SystemModel existing = systemModelRepository.findFirstByIdInAndSpecificationGroupIdNot(apiIds, groupId);
        if (existing != null) {
            throw ownershipConflict(existing, groupId);
        }
    }

    public record ImportDeletions(Set<String> chains, Set<String> versions, Set<String> groups, Set<String> services) {
        public boolean affectsOwners() {
            return !versions.isEmpty() || !groups.isEmpty() || !services.isEmpty();
        }
    }

    public void checkApiOwnershipAfterDeletes(Collection<String> apiIds, String groupId, ImportDeletions deletions) {
        checkApiOwnershipAfterDeletes(apiIds, groupId, deletions, new HashMap<>());
    }

    public void checkApiOwnershipAfterDeletes(
            Collection<String> apiIds, String groupId, ImportDeletions deletions, Map<String, Boolean> removableServices) {
        Map<String, Boolean> removableGroups = new HashMap<>();
        for (SystemModel model : systemModelRepository.findAllById(apiIds)) {
            if (!isOwnershipCleared(model, groupId, deletions, removableServices, removableGroups)) {
                throw ownershipConflict(model, groupId);
            }
        }
    }

    public record ArchiveOwnershipConflict(String apiId, String message) {}

    public Optional<ArchiveOwnershipConflict> findArchiveOwnershipConflict(
            Map<String, String> archiveOwners, ImportDeletions deletions) {
        List<String> ids = new ArrayList<>(archiveOwners.keySet());
        Map<String, Boolean> removableServices = new HashMap<>();
        Map<String, Boolean> removableGroups = new HashMap<>();
        int batchSize = 1000;
        for (int offset = 0; offset < ids.size(); offset += batchSize) {
            var batch = ids.subList(offset, Math.min(offset + batchSize, ids.size()));
            for (SystemModel model : systemModelRepository.findAllWithOwnersByIdIn(batch)) {
                String groupId = archiveOwners.get(model.getId());
                if (groupId.equals(model.getSpecificationGroup().getId())) {
                    continue;
                }
                if (deletions == null || !deletions.affectsOwners()
                        || !isOwnershipCleared(model, groupId, deletions, removableServices, removableGroups)) {
                    return Optional.of(new ArchiveOwnershipConflict(model.getId(), ownershipConflict(model, groupId).getMessage()));
                }
            }
        }
        return Optional.empty();
    }

    private boolean isOwnershipCleared(
            SystemModel model, String groupId, ImportDeletions deletions,
            Map<String, Boolean> removableServices, Map<String, Boolean> removableGroups) {
        SpecificationGroup owner = model.getSpecificationGroup();
        if (owner.getId().equals(groupId)) {
            return true;
        }
        String serviceId = owner.getSystem().getId();
        if (deletions.services().contains(serviceId)
                && Boolean.TRUE.equals(removableServices.computeIfAbsent(serviceId,
                        id -> !elementHelperService.isSystemUsedByElement(id, deletions.chains())))) {
            return true;
        }
        if (canDeleteVersion(model, deletions)) {
            return true;
        }
        if (deletions.groups().contains(owner.getId())) {
            return removableGroups.computeIfAbsent(owner.getId(), id -> {
                List<SystemModel> surviving = owner.getSystemModels().stream()
                        .filter(version -> !canDeleteVersion(version, deletions)).toList();
                return !elementHelperService.isSpecificationUsedByElement(id, surviving, deletions.chains());
            });
        }
        return false;
    }

    private boolean canDeleteVersion(SystemModel version, ImportDeletions deletions) {
        return deletions.versions().contains(version.getId())
                && !elementHelperService.isSpecificationUsedByElement(null, List.of(version), deletions.chains());
    }

    private static ApiOwnershipException ownershipConflict(SystemModel model, String groupId) {
        return new ApiOwnershipException("API " + model.getId() + " belongs to group "
                + model.getSpecificationGroup().getId() + " and cannot be imported into group " + groupId);
    }

    public SystemModel getSystemModelOrElseNull(String modelId) {
        return systemModelRepository.findById(modelId).orElse(null);
    }

    public SystemModel getLatestSystemModel(String systemId) {
        return systemModelRepository.findFirstBySpecificationGroupSystemIdOrderByCreatedWhenDesc(systemId);
    }

    public SystemModel getLastDiscoveredSystemModelInGroup(String specificationGroupId) {
        return systemModelRepository.findFirstBySpecificationGroupIdAndSourceEqualsOrderByCreatedWhenDesc(
                specificationGroupId, DISCOVERED);
    }

    public List<SystemModel> getSystemModelsBySystemId(String systemId) {
        return systemModelRepository.findSystemModelsBySpecificationGroupSystemId(systemId).stream()
                .peek(this::enrichSystemModelWithChains)
                .collect(Collectors.toList());
    }

    @Override
    public List<SystemModel> getSystemModelsBySpecificationGroupId(String specificationGroupId) {
        return super.getSystemModelsBySpecificationGroupId(specificationGroupId).stream()
                .peek(this::enrichSystemModelWithChains)
                .collect(Collectors.toList());
    }

    public SystemModel getSystemModelByVersionAndSpecificationGroupId(String specificationGroupId, String version) {
        return systemModelRepository.findFirstBySpecificationGroupIdAndVersion(specificationGroupId,
                version);
    }

    @Transactional
    public Pair<byte[], String> getCompiledLibrary(String modelId) {
        SystemModel model = getSystemModel(modelId);
        CompiledLibrary compiledLibrary = model.getCompiledLibrary();
        if (isNull(compiledLibrary)) {
            return null;
        }
        String name = compiledLibrary.getName();
        byte[] data = compiledLibrary.getData();
        return isNull(data) ? null : Pair.of(data, name);
    }

    @Transactional(noRollbackFor = SpecificationDeleteException.class)
    public Optional<SystemModel> deleteSystemModelByIdIfExists(String modelId) {
        Optional<SystemModel> specification = systemModelRepository.findById(modelId);
        specification.ifPresent(this::deleteUnusedModel);
        return specification;
    }

    /**
     * Modify specification after import
     *
     * @return updated specification
     */
    @Transactional
    public SystemModel partiallyUpdate(SystemModel newModel) {
        SystemModel persistedModel = getSystemModel(newModel.getId());
        if (newModel.getName() != null) {
            persistedModel.setName(newModel.getName());
        }
        if (newModel.getVersion() != null) {
            persistedModel.setVersion(newModel.getVersion());
        }
        replaceLabels(persistedModel, newModel.getLabels());
        SystemModel model = systemModelRepository.save(persistedModel);
        logModelAction(model, model.getSpecificationGroup(), LogOperation.UPDATE);
        return model;
    }

    private void replaceLabels(SystemModel specification, Set<SystemModelLabel> newLabels) {
        if (newLabels == null) {
            return;
        }
        Set<SystemModelLabel> finalNewLabels = newLabels;
        final SystemModel finalSpecification = specification;

        finalNewLabels.forEach(label -> label.setSpecification(finalSpecification));

        // Remove absent labels from db
        specification.getLabels().removeIf(l -> !l.isTechnical() && !finalNewLabels.stream().map(AbstractLabel::getName).collect(Collectors.toSet()).contains(l.getName()));
        // Add to database only missing labels
        finalNewLabels.removeIf(l -> l.isTechnical() || finalSpecification.getLabels().stream().filter(lab -> !lab.isTechnical()).map(AbstractLabel::getName).collect(Collectors.toSet()).contains(l.getName()));

        newLabels = new HashSet<>(systemModelLabelsRepository.saveAll(finalNewLabels));
        specification.addLabels(newLabels);
    }

    @Transactional
    public void deleteSystemModel(String modelId) {
        SystemModel model = getSystemModel(modelId);
        if (!model.isDeprecated()) {
            throw new SpecificationDeleteException("Specification must be deprecated");
        }
        deleteUnusedModel(model);
    }

    private void deleteUnusedModel(SystemModel model) {
        if (elementHelperService.isSpecificationUsedByElement(null, List.of(model))) {
            throw new SpecificationDeleteException("Specification used by one or more chains");
        }
        unlinkAndDelete(model);
    }

    private void enrichSystemModelWithChains(SystemModel model) {
        List<Chain> chains = elementHelperService.findBySystemAndModelId(null, model.getId());
        model.setChains(chains);

        for (Operation operation : model.getOperations()) {
            List<Chain> operationChains = chains.stream()
                    .flatMap(operationChain -> operationChain.getElements().stream())
                    .filter(chainElement -> StringUtils.equals(operation.getId(), chainElement.getPropertyAsString(CamelOptions.OPERATION_ID)))
                    .map(ChainElement::getChain)
                    .filter(Objects::nonNull)
                    .distinct()
                    .collect(Collectors.toList());
            operation.setChains(operationChains);
        }
    }
}
