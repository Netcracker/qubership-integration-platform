package org.qubership.integration.platform.runtime.catalog.model.mapper.mapping.runtimecfg;

import org.mapstruct.Mapper;
import org.mapstruct.Named;
import org.qubership.integration.platform.chain.model.runtimecfg.ChainRuntimeConfiguration;
import org.qubership.integration.platform.runtime.catalog.model.deployment.properties.DeploymentRuntimeProperties;

import static java.util.Objects.nonNull;

@Mapper(componentModel = "spring")
public interface DeploymentRuntimePropertiesMapper {

    @Named("fromRuntimeConfiguration")
    default DeploymentRuntimeProperties fromRuntimeConfiguration(ChainRuntimeConfiguration chainRuntimeConfiguration) {
        return isLoggingPropertiesSet(chainRuntimeConfiguration) ? mapInternal(chainRuntimeConfiguration) : null;
    }

    default boolean isLoggingPropertiesSet(ChainRuntimeConfiguration chainRuntimeConfiguration) {
        return nonNull(chainRuntimeConfiguration)
            && nonNull(chainRuntimeConfiguration.getSessionsLoggingLevel())
            && nonNull(chainRuntimeConfiguration.getLogLoggingLevel())
            && nonNull(chainRuntimeConfiguration.getLogPayload())
            && nonNull(chainRuntimeConfiguration.getDptEventsEnabled())
            && nonNull(chainRuntimeConfiguration.getMaskingEnabled())
            && nonNull(chainRuntimeConfiguration.getSessionLogDetails());
    }

    DeploymentRuntimeProperties mapInternal(ChainRuntimeConfiguration chainRuntimeConfiguration);
}
