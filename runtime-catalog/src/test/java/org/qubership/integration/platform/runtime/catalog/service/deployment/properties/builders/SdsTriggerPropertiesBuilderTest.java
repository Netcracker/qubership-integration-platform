package org.qubership.integration.platform.runtime.catalog.service.deployment.properties.builders;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.chain.model.Element;
import org.qubership.integration.platform.library.constants.CamelNames;
import org.qubership.integration.platform.library.constants.CamelOptions;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SdsTriggerPropertiesBuilderTest {

    private final SdsTriggerPropertiesBuilder builder = new SdsTriggerPropertiesBuilder();

    @Mock
    private Element element;

    @Test
    void shouldExposeSchedulingPropertiesOfSdsTrigger() {
        when(element.getType()).thenReturn(CamelNames.SDS_TRIGGER_COMPONENT);
        when(element.getProperties()).thenReturn(Map.of(
                CamelOptions.SDS_JOB_ID, "nightly-sync",
                CamelOptions.SDS_CRON_EXPRESSION, "0 0/5 * * * ? *",
                CamelOptions.SDS_FEATURE_PROHIBIT_PARALLEL_RUN, true,
                CamelOptions.SDS_PARALLEL_RUN_TIMEOUT, 1200000,
                "unrelated", "skipped"));

        assertThat(builder.applicableTo(element)).isTrue();
        assertThat(builder.build(element)).containsOnly(
                Map.entry(CamelOptions.SDS_JOB_ID, "nightly-sync"),
                Map.entry(CamelOptions.SDS_CRON_EXPRESSION, "0 0/5 * * * ? *"),
                Map.entry(CamelOptions.SDS_FEATURE_PROHIBIT_PARALLEL_RUN, "true"),
                Map.entry(CamelOptions.SDS_PARALLEL_RUN_TIMEOUT, "1200000"));
    }

    @Test
    void shouldExposeOnlyJobIdWhenSchedulingPropertiesAreNotSet() {
        when(element.getProperties()).thenReturn(Map.of(CamelOptions.SDS_JOB_ID, "nightly-sync"));

        assertThat(builder.build(element)).containsOnly(Map.entry(CamelOptions.SDS_JOB_ID, "nightly-sync"));
    }

    @Test
    void shouldNotBeApplicableToElementOfAnotherType() {
        when(element.getType()).thenReturn("script");

        assertThat(builder.applicableTo(element)).isFalse();
    }
}
