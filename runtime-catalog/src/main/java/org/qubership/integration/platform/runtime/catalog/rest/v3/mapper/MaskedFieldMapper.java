package org.qubership.integration.platform.runtime.catalog.rest.v3.mapper;

import org.mapstruct.Mapper;
import org.qubership.integration.platform.chain.impl.runtimecfg.MaskedFieldImpl;
import org.qubership.integration.platform.chain.model.runtimecfg.MaskedField;
import org.qubership.integration.platform.runtime.catalog.rest.v3.dto.runtimecfg.MaskedFieldV3DTO;

@Mapper(componentModel = "spring")
public interface MaskedFieldMapper {
    MaskedFieldV3DTO toDto(MaskedField entity);

    MaskedFieldImpl toEntity(MaskedFieldV3DTO dto);
}
