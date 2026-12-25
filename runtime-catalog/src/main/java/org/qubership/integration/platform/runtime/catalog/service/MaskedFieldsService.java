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

import jakarta.persistence.EntityExistsException;
import jakarta.persistence.EntityNotFoundException;
import lombok.extern.slf4j.Slf4j;
import org.qubership.integration.platform.chain.impl.runtimecfg.MaskedFieldImpl;
import org.qubership.integration.platform.chain.model.runtimecfg.ChainRuntimeConfiguration;
import org.qubership.integration.platform.chain.model.runtimecfg.MaskedField;
import org.qubership.integration.platform.runtime.catalog.service.runtimecfg.ChainRuntimeConfigurationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.*;

@Slf4j
@Service
@Deprecated(since = "2027.1")
public class MaskedFieldsService {
    private static final String MASKED_FIELD_EXISTS_MESSAGE = "Masked field already exists: ";
    private static final String MASKED_FIELD_NOT_FOUND_MESSAGE = "Can't find masked field: ";

    private final ChainRuntimeConfigurationService chainRuntimeConfigurationService;

    @Autowired
    public MaskedFieldsService(ChainRuntimeConfigurationService chainRuntimeConfigurationService) {
        this.chainRuntimeConfigurationService = chainRuntimeConfigurationService;
    }

    public Collection<MaskedField> getByChainId(String chainId) {
        return chainRuntimeConfigurationService.getRuntimeConfiguration(chainId)
            .map(ChainRuntimeConfiguration::getMaskedFields)
            .orElse(Collections.emptyList());
    }

    public MaskedField create(String chainId, String name) {
        MaskedField newMaskedField = MaskedFieldImpl.builder().name(name).build();
        chainRuntimeConfigurationService.checkAndSet(chainId, chainRuntimeConfiguration -> {
            if (maskedFieldExists(chainRuntimeConfiguration, name)) {
                throw new EntityExistsException(MASKED_FIELD_EXISTS_MESSAGE + name);
            }
            ArrayList<MaskedField> updatedMaskedFields =
                new ArrayList<>(getMaskedFields(chainRuntimeConfiguration));
            updatedMaskedFields.add(newMaskedField);
            return chainRuntimeConfiguration.toBuilder()
                .maskedFields(updatedMaskedFields)
                .build();
        });
        return newMaskedField;
    }

    public void delete(String chainId, String name) {
        chainRuntimeConfigurationService.checkAndSet(chainId, chainRuntimeConfiguration ->
            chainRuntimeConfiguration.toBuilder()
                .maskedFields(Optional.ofNullable(chainRuntimeConfiguration.getMaskedFields())
                    .orElse(Collections.emptyList())
                    .stream()
                    .filter(maskedField -> !Objects.equals(name, maskedField.getName()))
                    .toList())
                .build());
    }

    public void delete(String chainId, Collection<String> names) {
        chainRuntimeConfigurationService.checkAndSet(chainId, chainRuntimeConfiguration ->
            chainRuntimeConfiguration.toBuilder()
                .maskedFields(Optional.ofNullable(chainRuntimeConfiguration.getMaskedFields())
                    .orElse(Collections.emptyList())
                    .stream()
                    .filter(maskedField -> !names.contains(maskedField.getName())).toList())
                .build());
    }

    public MaskedField update(String chainId, String oldName, String newName) {
        MaskedField updatedMaskedField = MaskedFieldImpl.builder().name(newName).build();
        chainRuntimeConfigurationService.checkAndSet(chainId, chainRuntimeConfiguration -> {
            if (!maskedFieldExists(chainRuntimeConfiguration, oldName)) {
                throw new EntityNotFoundException(MASKED_FIELD_NOT_FOUND_MESSAGE + oldName);
            }
            if (!Objects.equals(oldName, newName) && maskedFieldExists(chainRuntimeConfiguration, newName)) {
                throw new EntityExistsException(MASKED_FIELD_EXISTS_MESSAGE + newName);
            }
            return chainRuntimeConfiguration.toBuilder()
                .maskedFields(Optional.ofNullable(chainRuntimeConfiguration.getMaskedFields())
                    .orElse(Collections.emptyList())
                    .stream()
                    .map(maskedField -> Objects.equals(oldName, maskedField.getName())
                            ? updatedMaskedField : maskedField)
                    .toList())
                .build();
        });
        return updatedMaskedField;
    }

    private boolean maskedFieldExists(ChainRuntimeConfiguration runtimeConfiguration, String name) {
        return getMaskedFields(runtimeConfiguration)
            .stream()
            .anyMatch(m -> Objects.equals(name, m.getName()));
    }

    private Collection<MaskedField> getMaskedFields(ChainRuntimeConfiguration runtimeConfiguration) {
        return Optional.ofNullable(runtimeConfiguration.getMaskedFields()).orElse(Collections.emptyList());
    }
}
