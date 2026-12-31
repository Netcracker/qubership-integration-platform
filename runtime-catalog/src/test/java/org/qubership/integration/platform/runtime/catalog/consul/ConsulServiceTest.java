package org.qubership.integration.platform.runtime.catalog.consul;

import org.apache.commons.lang3.tuple.Pair;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.runtime.catalog.consul.exception.KVNotFoundException;
import org.qubership.integration.platform.runtime.catalog.model.consul.KeyResponse;
import org.springframework.web.client.ResourceAccessException;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ConsulServiceTest {
    private final ConsulClient client = mock(ConsulClient.class);
    private final ConsulService consul = new ConsulService(new ObjectMapper(), client);

    @Test
    void reportsAnEmptyStateOnceWhenTheLastEngineDisappears() {
        when(client.waitForKVChanges(anyString(), eq(true), anyLong(), anyString()))
                .thenAnswer(call -> {
                    var row = KeyResponse.builder()
                            .key(call.getArgument(0, String.class) + "engine-1")
                            .value(Base64.getEncoder().encodeToString("{}".getBytes(StandardCharsets.UTF_8)))
                            .build();
                    return Pair.of(42L, List.of(row));
                })
                .thenThrow(new KVNotFoundException());

        assertThat(consul.waitForEnginesStateUpdate().getRight()).hasSize(1);
        assertThat(consul.waitForEnginesStateUpdate()).isEqualTo(Pair.of(true, List.of()));
        assertThat(consul.waitForEnginesStateUpdate().getLeft()).isFalse();
    }

    @Test
    void propagatesConnectionFailuresInsteadOfReportingAnEmptyState() {
        when(client.waitForKVChanges(anyString(), eq(true), anyLong(), anyString()))
                .thenThrow(new ResourceAccessException("Connection refused"));

        assertThatThrownBy(consul::waitForEnginesStateUpdate).isInstanceOf(ResourceAccessException.class);
    }
}
