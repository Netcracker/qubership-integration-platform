package org.qubership.integration.platform.runtime.catalog.rest.v3.mapper;

import org.mapstruct.Mapper;
import org.qubership.integration.platform.runtime.catalog.model.chain.ChainRuntimeConfigurations;
import org.qubership.integration.platform.runtime.catalog.rest.v3.dto.runtimecfg.ChainRuntimeConfigurationsDTO;

@Mapper(componentModel = "spring", uses = { ChainRuntimeConfigurationMapper.class })
public interface ChainRuntimeConfigurationsMapper {
    ChainRuntimeConfigurationsDTO toDto(ChainRuntimeConfigurations chainRuntimeConfigurations);
}
