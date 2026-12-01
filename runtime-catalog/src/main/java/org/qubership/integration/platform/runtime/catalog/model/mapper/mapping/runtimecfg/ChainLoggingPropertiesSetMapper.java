package org.qubership.integration.platform.runtime.catalog.model.mapper.mapping.runtimecfg;

import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.qubership.integration.platform.runtime.catalog.model.chain.ChainRuntimeConfigurations;
import org.qubership.integration.platform.runtime.catalog.rest.v1.dto.chain.logging.properties.ChainLoggingPropertiesSet;

@Mapper(componentModel = "spring", uses = {DeploymentRuntimePropertiesMapper.class})
public interface ChainLoggingPropertiesSetMapper {
    @Mapping(target = "fallbackDefault", source = "fallbackDefault", qualifiedByName = "fromRuntimeConfiguration")
    @Mapping(target = "consulDefault", source = "consulDefault", qualifiedByName = "fromRuntimeConfiguration")
    @Mapping(target = "custom", source = "custom", qualifiedByName = "fromRuntimeConfiguration")
    ChainLoggingPropertiesSet fromChainRuntimeConfigurations(ChainRuntimeConfigurations chainRuntimeConfigurations);
}
