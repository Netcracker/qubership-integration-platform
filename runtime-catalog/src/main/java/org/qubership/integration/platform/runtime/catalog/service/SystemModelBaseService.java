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

import jakarta.persistence.EntityNotFoundException;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.qubership.integration.platform.codegen.SystemModelCodeGenerator;
import org.qubership.integration.platform.codegen.TargetProtocol;
import org.qubership.integration.platform.codegen.model.CodegenSystemModel;
import org.qubership.integration.platform.compiler.CompilationError;
import org.qubership.integration.platform.compiler.CompilerService;
import org.qubership.integration.platform.compiler.JarBuilder;
import org.qubership.integration.platform.parsers.impl.GraphqlSpecificationParser;
import org.qubership.integration.platform.runtime.catalog.adapters.SystemModelCodegenAdapter;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.SystemModelLibraryGenerationException;
import org.qubership.integration.platform.runtime.catalog.model.system.OperationProtocol;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.actionlog.ActionLog;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.actionlog.EntityType;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.actionlog.LogOperation;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.*;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.repository.system.SystemModelLabelsRepository;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.repository.system.SystemModelRepository;
import org.qubership.integration.platform.util.XmlSourceEncoding;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.jar.Manifest;
import javax.annotation.Nullable;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

@Slf4j
@Service
public class SystemModelBaseService {

    public static final String SYSTEM_MODEL_WITH_ID_NOT_FOUND_MESSAGE = "Can't find system model with id: ";
    protected static final String EMPTY_STRING = "";

    protected final SystemModelRepository systemModelRepository;
    protected final List<SystemModelCodeGenerator> codeGenerators;
    protected final CompilerService compilerService;
    protected final SystemModelLabelsRepository systemModelLabelsRepository;
    protected final ActionsLogService actionLogger;

    @Autowired
    public SystemModelBaseService(
            SystemModelRepository systemModelRepository,
            List<SystemModelCodeGenerator> codeGenerators,
            CompilerService compilerService,
            SystemModelLabelsRepository systemModelLabelsRepository,
            ActionsLogService actionLogger
    ) {
        this.systemModelRepository = systemModelRepository;
        this.codeGenerators = codeGenerators;
        this.compilerService = compilerService;
        this.systemModelLabelsRepository = systemModelLabelsRepository;
        this.actionLogger = actionLogger;
    }

    public SystemModel getSystemModel(String modelId) {
        return systemModelRepository.findById(modelId)
                .orElseThrow(() -> new EntityNotFoundException(SYSTEM_MODEL_WITH_ID_NOT_FOUND_MESSAGE + modelId));
    }

    @Transactional
    public String getVersionOrNull(String modelId) {
        return systemModelRepository.findVersionById(modelId);
    }

    public String getMainSystemModelSource(String modelId) {
        SystemModel systemModel = getSystemModel(modelId);
        if (systemModel.getSpecificationSources() != null) {
            return systemModel.getSpecificationSources()
                    .stream()
                    .filter(SpecificationSource::isMainSource)
                    .findFirst()
                    .map(SpecificationSource::getSource)
                    .map(XmlSourceEncoding::sourceText)
                    .orElse(EMPTY_STRING);
        }
        return EMPTY_STRING;
    }

    public String getComposedSystemModelSource(String modelId) {
        SystemModel systemModel = getSystemModel(modelId);
        List<SpecificationSource> sources = systemModel.getSpecificationSources();
        if (sources == null || sources.isEmpty()) {
            return EMPTY_STRING;
        }
        if (systemModel.protocol() == OperationProtocol.GRAPHQL && sources.size() > 1) {
            var parserSources = sources.stream()
                    .map(source -> new org.qubership.integration.platform.parsers.SpecificationSource(
                            source.getName(), source.getSource(), source.isMainSource()))
                    .toList();
            return GraphqlSpecificationParser.composeSources(parserSources);
        }
        return sources.stream()
                .filter(SpecificationSource::isMainSource)
                .findFirst()
                .map(SpecificationSource::getSource)
                .map(XmlSourceEncoding::sourceText)
                .orElse(EMPTY_STRING);
    }

    public @Nullable SpecificationSource getMainSystemModelSpecSource(String modelId) {
        SystemModel systemModel = getSystemModel(modelId);
        if (systemModel.getSpecificationSources() != null) {
            return systemModel.getSpecificationSources()
                    .stream()
                    .filter(SpecificationSource::isMainSource)
                    .findFirst()
                    .orElse(null);
        }
        return null;
    }

    public List<SystemModel> getSystemModelsBySpecificationGroupId(String specificationGroupId) {
        return systemModelRepository.findAllBySpecificationGroupId(specificationGroupId);
    }

    public long countBySpecificationGroupIdAndVersion(String specificationGroupId, String version) {
        return systemModelRepository.countBySpecificationGroupIdAndVersion(specificationGroupId, version);
    }

    @Transactional
    public SystemModel save(SystemModel model) {
        systemModelRepository.save(model);
        return model;
    }

    // Callers hand in a detached model, so reload it before unlinking.
    @Transactional
    public void delete(SystemModel model) {
        systemModelRepository.findById(model.getId()).ifPresent(this::unlinkAndDelete);
    }

    // SpecificationGroup cascades ALL: a model left in its collection is re-persisted at flush,
    // which cancels the delete.
    protected void unlinkAndDelete(SystemModel model) {
        SpecificationGroup specificationGroup = model.getSpecificationGroup();
        if (nonNull(specificationGroup)) {
            specificationGroup.removeSystemModel(model);
        }
        systemModelRepository.delete(model);
        logModelAction(model, specificationGroup, LogOperation.DELETE);
    }

    @Transactional
    public SystemModel update(SystemModel model) {
        model = systemModelRepository.save(model);
        return model;
    }

    @Transactional
    public void updateCompiledLibrariesForSystem(String systemId) {
        systemModelRepository
                .findSystemModelsBySpecificationGroupSystemId(systemId)
                .forEach(this::patchModelWithCompiledLibrary);
    }

    @Transactional
    public void patchModelWithCompiledLibrary(SystemModel model) {
        if (isNull(model)) {
            return;
        }
        attachCompiledLibrary(model, generateJar(model));
    }

    public byte[] compileGrpcLibrary(Collection<SpecificationSource> sources) {
        return compileGrpcLibraryForUpload(null, sources);
    }

    public byte[] compileGrpcLibrary(String modelId, Collection<SpecificationSource> sources) {
        IntegrationSystem system = IntegrationSystem.builder().protocol(OperationProtocol.GRPC).build();
        var group = SpecificationGroup.builder().system(system).build();
        SystemModel model = SystemModel.builder()
                .id(modelId)
                .specificationGroup(group)
                .specificationSources(List.copyOf(sources))
                .build();
        return generateJar(model, describeCompilationTarget(model, null, sources));
    }

    public byte[] compileGrpcLibraryForUpload(String specificationGroupId, Collection<SpecificationSource> sources) {
        IntegrationSystem system = IntegrationSystem.builder().protocol(OperationProtocol.GRPC).build();
        var group = SpecificationGroup.builder().id(specificationGroupId).system(system).build();
        SystemModel model = SystemModel.builder()
                .id(null)
                .specificationGroup(group)
                .specificationSources(List.copyOf(sources))
                .build();
        return generateJar(model, describeCompilationTarget(model, specificationGroupId, sources));
    }

    public void attachCompiledLibrary(SystemModel model, byte[] data) {
        CompiledLibrary compiledLibrary = model.getCompiledLibrary();
        if (isNull(compiledLibrary)) {
            compiledLibrary = new CompiledLibrary();
            model.setCompiledLibrary(compiledLibrary);
        }
        compiledLibrary.setName(buildJarFileName(model));
        compiledLibrary.setData(data);
    }

    protected void logModelAction(SystemModel model, SpecificationGroup group, LogOperation operation) {
        actionLogger.logAction(ActionLog.builder()
                .entityType(EntityType.SPECIFICATION)
                .entityId(model.getId())
                .entityName(model.getName())
                .parentType(group == null ? null : EntityType.SPECIFICATION_GROUP)
                .parentId(group == null ? null : group.getId())
                .parentName(group == null ? null : group.getName())
                .operation(operation)
                .build());
    }

    private String buildJarFileName(SystemModel model) {
        IntegrationSystem system = model.getSpecificationGroup().getSystem();
        return String.format("%s-%s-%s.jar", system.getProtocol().name().toLowerCase(),
                sanitizeString(system.getName()).toLowerCase(), sanitizeString(model.getName()).toLowerCase());
    }

    private static String sanitizeString(String s) {
        return StringUtils.strip(s.replaceAll("[^\\d\\w_\\-.]+", "_"), "_");
    }


    private byte[] generateJar(SystemModel model) {
        String groupId = model == null || model.getSpecificationGroup() == null
                ? null : model.getSpecificationGroup().getId();
        return generateJar(model, describeCompilationTarget(model, groupId,
                model == null ? null : model.getSpecificationSources()));
    }

    private byte[] generateJar(SystemModel model, String targetLabel) {
        try {
            SystemModelCodeGenerator codeGenerator = getCodeGenerator(model);
            if (isNull(codeGenerator)) {
                return null;
            }
            log.debug("Generating library source code for {}", targetLabel);
            CodegenSystemModel codegenModel = new SystemModelCodegenAdapter(model);
            Map<String, String> code = codeGenerator.generateCode(codegenModel);
            if (code.isEmpty()) {
                log.debug("No DTO classes generated for {}", targetLabel);
            }
            Manifest manifest = codeGenerator.generateManifest(codegenModel);
            log.debug("Compiling library for {}", targetLabel);
            Map<String, byte[]> compiledCode = code.isEmpty() ? Collections.emptyMap() : compilerService.compile(code);
            JarBuilder jarBuilder = new JarBuilder();
            try (ByteArrayOutputStream outputStream = new ByteArrayOutputStream()) {
                jarBuilder.writeJar(outputStream, compiledCode, manifest);
                outputStream.close();
                return outputStream.toByteArray();
            } catch (IOException exception) {
                throw new SystemModelLibraryGenerationException("Failed to build jar.", exception);
            }
        } catch (CompilationError exception) {
            throw new SystemModelLibraryGenerationException("Failed to compile code.", exception);
        } catch (Exception exception) {
            throw new SystemModelLibraryGenerationException("Failed to generate source code.", exception);
        }
    }

    private static String describeCompilationTarget(
            SystemModel model, String specificationGroupId, Collection<SpecificationSource> sources
    ) {
        if (model != null && StringUtils.isNotBlank(model.getId())) {
            return "system model with id " + model.getId();
        }
        String sourceName = sources == null ? null : sources.stream()
                .filter(SpecificationSource::isMainSource)
                .map(SpecificationSource::getName)
                .filter(StringUtils::isNotBlank)
                .findFirst()
                .orElseGet(() -> sources.stream()
                        .map(SpecificationSource::getName)
                        .filter(StringUtils::isNotBlank)
                        .findFirst()
                        .orElse(null));
        if (StringUtils.isNotBlank(specificationGroupId) && sourceName != null) {
            return "API group '" + specificationGroupId + "' from '" + sourceName + "'";
        }
        if (StringUtils.isNotBlank(specificationGroupId)) {
            return "API group '" + specificationGroupId + "'";
        }
        if (sourceName != null) {
            return "source '" + sourceName + "'";
        }
        return "uploaded specification";
    }

    private SystemModelCodeGenerator getCodeGenerator(SystemModel model) {
        OperationProtocol protocol = Optional.ofNullable(model)
                .map(SystemModel::getSpecificationGroup)
                .map(SpecificationGroup::getSystem)
                .map(IntegrationSystem::getProtocol)
                .orElse(null);
        if (isNull(protocol)) {
            return null;
        }
        return codeGenerators.stream().filter(generator ->
                Optional.ofNullable(generator.getClass().getAnnotation(TargetProtocol.class))
                        .map(TargetProtocol::protocol)
                        .map(target -> target.name().equals(protocol.name())).orElse(false)
        ).findFirst().orElse(null);
    }
}
