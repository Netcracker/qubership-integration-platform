package org.qubership.integration.platform.runtime.catalog.adapters;

import org.qubership.integration.platform.chain.model.SpecificationSource;

import java.util.Collection;
import java.util.List;

public class SpecificationSourceAdapter implements SpecificationSource {
    private final org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationSource specificationSource;

    public SpecificationSourceAdapter(
        org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationSource specificationSource
    ) {
        this.specificationSource = specificationSource;
    }

    @Override
    public String getName() {
        return specificationSource.getName();
    }

    @Override
    public boolean isMainSource() {
        return specificationSource.isMainSource();
    }

    @Override
    public String getText() {
        return specificationSource.getSource();
    }

    public static List<org.qubership.integration.platform.parsers.SpecificationSource> toParserSources(
            Collection<org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationSource> sources) {
        return sources.stream()
                .map(source -> new org.qubership.integration.platform.parsers.SpecificationSource(
                        source.getName(), source.getSource(), source.isMainSource()))
                .toList();
    }
}
