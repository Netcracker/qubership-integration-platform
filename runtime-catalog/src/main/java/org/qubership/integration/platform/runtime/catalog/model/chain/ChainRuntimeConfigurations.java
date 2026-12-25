package org.qubership.integration.platform.runtime.catalog.model.chain;

import lombok.*;
import org.qubership.integration.platform.chain.model.runtimecfg.ChainRuntimeConfiguration;

@Data
@AllArgsConstructor
@NoArgsConstructor
@Builder(toBuilder = true)
public class ChainRuntimeConfigurations {
    private ChainRuntimeConfiguration fallbackDefault;
    private ChainRuntimeConfiguration consulDefault;
    private ChainRuntimeConfiguration custom;
}
