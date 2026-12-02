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

package org.qubership.integration.platform.runtime.catalog.rest.v1.mapper;

import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.qubership.integration.platform.chain.model.runtimecfg.MaskedField;
import org.qubership.integration.platform.runtime.catalog.rest.v1.dto.masking.MaskedFieldDTO;
import org.qubership.integration.platform.runtime.catalog.rest.v1.dto.masking.MaskedFieldsResponse;

import java.util.Collection;
import java.util.stream.Collectors;

@Mapper(componentModel = "spring")
public interface MaskedFieldsMapper {
    default MaskedFieldsResponse asResponse(Collection<MaskedField> entities) {
        return new MaskedFieldsResponse(entities.stream()
            .map(this::asDto).collect(Collectors.toSet()));
    }

    @Mapping(source = "name", target = "name")
    @Mapping(source = "name", target = "id")
    @Mapping(target = "createdBy", ignore = true)
    @Mapping(target = "createdWhen", ignore = true)
    @Mapping(target = "modifiedBy", ignore = true)
    @Mapping(target = "modifiedWhen", ignore = true)
    MaskedFieldDTO asDto(MaskedField entity);

}
