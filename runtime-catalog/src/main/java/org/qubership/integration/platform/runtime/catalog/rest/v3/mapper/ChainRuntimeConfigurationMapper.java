package org.qubership.integration.platform.runtime.catalog.rest.v3.mapper;

import org.mapstruct.Mapper;
import org.qubership.integration.platform.chain.impl.runtimecfg.ChainRuntimeConfigurationImpl;
import org.qubership.integration.platform.chain.model.runtimecfg.ChainRuntimeConfiguration;
import org.qubership.integration.platform.runtime.catalog.rest.v3.dto.runtimecfg.ChainRuntimeConfigurationDTO;

@Mapper(componentModel = "spring", uses = { MaskedFieldMapper.class })
public interface ChainRuntimeConfigurationMapper {
    ChainRuntimeConfigurationDTO toDto(ChainRuntimeConfiguration entity);

    ChainRuntimeConfigurationImpl toEntity(ChainRuntimeConfigurationDTO dto);
}
