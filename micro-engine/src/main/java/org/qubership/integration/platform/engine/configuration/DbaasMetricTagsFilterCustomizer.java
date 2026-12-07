package org.qubership.integration.platform.engine.configuration;

import com.netcracker.cloud.dbaas.client.metrics.DbaasMetricTagsFilter;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.config.MeterFilter;
import io.quarkus.micrometer.runtime.MeterRegistryCustomizer;
import jakarta.enterprise.context.ApplicationScoped;

@ApplicationScoped
public class DbaasMetricTagsFilterCustomizer implements MeterRegistryCustomizer {
    private static final String AGROAL_METRIC_PREFIX = "agroal.";
    private static final String CUSTOM_KEYS_TAG = "cl_customKeys";

    @Override
    public void customize(MeterRegistry registry) {
        registry.config().meterFilter(new MeterFilter() {
            @Override
            public Meter.Id map(Meter.Id id) {
                if (id.getName().startsWith(AGROAL_METRIC_PREFIX) && id.getTag(CUSTOM_KEYS_TAG) == null) {
                    return id.withTag(Tag.of(CUSTOM_KEYS_TAG, ""));
                }
                return id;
            }
        });
        DbaasMetricTagsFilter.applyTo(registry);
    }
}
