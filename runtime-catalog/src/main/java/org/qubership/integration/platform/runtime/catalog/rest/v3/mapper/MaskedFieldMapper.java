package org.qubership.integration.platform.runtime.catalog.rest.v3.mapper;

import org.mapstruct.Mapper;
import org.qubership.integration.platform.chain.impl.runtimecfg.MaskedFieldImpl;
import org.qubership.integration.platform.chain.model.runtimecfg.MaskedField;
import org.qubership.integration.platform.runtime.catalog.rest.v3.dto.runtimecfg.MaskedFieldDTO;

@Mapper(componentModel = "spring")
public interface MaskedFieldMapper {
    MaskedFieldDTO toDto(MaskedField entity);

    MaskedFieldImpl toEntity(MaskedFieldDTO dto);
}
