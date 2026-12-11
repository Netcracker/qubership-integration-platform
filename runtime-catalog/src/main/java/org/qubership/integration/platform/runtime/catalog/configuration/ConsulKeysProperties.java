package org.qubership.integration.platform.runtime.catalog.configuration;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Data
@ConfigurationProperties(prefix = "consul.keys")
public class ConsulKeysProperties {
    private String prefix;
    private String engineConfigRoot;
    private String deploymentsUpdate;
    private String enginesState;
    private String librariesUpdate;
    private String runtimeConfigurations;
    private String chains;

    /**
     * @deprecated Use {@link #commonVariablesV2} instead.
     */
    @Deprecated(since = "24.1")
    public String keyCommonVariablesV1;

    // No multitenancy
    private String commonVariablesV2;
}
