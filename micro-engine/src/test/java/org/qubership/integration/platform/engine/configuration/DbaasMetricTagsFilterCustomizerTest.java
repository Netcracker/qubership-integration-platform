package org.qubership.integration.platform.engine.configuration;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.Tags;
import io.micrometer.prometheus.PrometheusConfig;
import io.micrometer.prometheus.PrometheusMeterRegistry;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.engine.testutils.DisplayNameUtils;

import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

@DisplayNameGeneration(DisplayNameUtils.ReplaceCamelCase.class)
class DbaasMetricTagsFilterCustomizerTest {

    @Test
    void shouldNormalizeDbaasTagsBeforePrometheusRegistersMeters() {
        PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT)
                .throwExceptionOnRegistrationFailure();
        DbaasMetricTagsFilterCustomizer customizer = new DbaasMetricTagsFilterCustomizer();
        customizer.customize(registry);

        Gauge.builder("agroal.max.used.count", new AtomicInteger(1), AtomicInteger::get)
                .tags(tenantDatasourceTags())
                .register(registry);
        Gauge.builder("agroal.max.used.count", new AtomicInteger(2), AtomicInteger::get)
                .tags(configsDatasourceTags())
                .register(registry);

        var meters = registry.getMeters().stream()
                .filter(meter -> meter.getId().getName().equals("agroal.max.used.count"))
                .toList();

        assertEquals(2, meters.size());
        Meter tenantMeter = meters.stream()
                .filter(meter -> "tenant".equals(meter.getId().getTag("name")))
                .findFirst()
                .orElseThrow();
        Meter configsMeter = meters.stream()
                .filter(meter -> "configs".equals(meter.getId().getTag("name")))
                .findFirst()
                .orElseThrow();

        assertEquals("", tenantMeter.getId().getTag("cl_customKeys"));
        assertEquals("logicalDbName=configs", configsMeter.getId().getTag("cl_customKeys"));
        assertEquals(tagKeys(tenantMeter), tagKeys(configsMeter));
    }

    private static Set<String> tagKeys(Meter meter) {
        return meter.getId().getTags().stream()
                .map(Tag::getKey)
                .collect(Collectors.toSet());
    }

    private static Tags tenantDatasourceTags() {
        return datasourceTags("tenant");
    }

    private static Tags datasourceTags(String name) {
        return Tags.of(
                Tag.of("cl_microserviceName", "cip-engine"),
                Tag.of("cl_namespace", "local"),
                Tag.of("cl_scope", "tenant"),
                Tag.of("cl_tenantId", "tenant"),
                Tag.of("name", name),
                Tag.of("role", "primary"),
                Tag.of("schema", "engine")
        );
    }

    private static Tags configsDatasourceTags() {
        return Tags.concat(datasourceTags("configs"), Set.of(Tag.of("cl_customKeys", "logicalDbName=configs")));
    }
}
