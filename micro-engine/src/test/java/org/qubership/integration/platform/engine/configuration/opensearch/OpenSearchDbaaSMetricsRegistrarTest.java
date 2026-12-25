package org.qubership.integration.platform.engine.configuration.opensearch;

import com.netcracker.cloud.dbaas.client.exceptions.MetricsRegistrationException;
import com.netcracker.cloud.dbaas.client.metrics.DatabaseMetricProperties;
import com.netcracker.cloud.dbaas.client.metrics.MetricsProvider;
import com.netcracker.cloud.dbaas.client.opensearch.entity.OpensearchDBType;
import com.netcracker.cloud.dbaas.client.opensearch.entity.OpensearchIndex;
import org.apache.hc.client5.http.impl.async.HttpAsyncClientBuilder;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static com.netcracker.cloud.dbaas.client.opensearch.metrics.OpensearchMetricsProvider.HTTP_CLIENT_BUILDER;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OpenSearchDbaaSMetricsRegistrarTest {

    @Test
    void shouldDisableAutomaticContentDecompressionAndKeepMetricsRegistration() throws MetricsRegistrationException {
        @SuppressWarnings("unchecked")
        MetricsProvider<OpensearchIndex> metricsProvider = mock(MetricsProvider.class);
        when(metricsProvider.getSupportedDatabaseType()).thenReturn(OpensearchIndex.class);
        HttpAsyncClientBuilder httpClientBuilder = mock(HttpAsyncClientBuilder.class);
        DatabaseMetricProperties metricProperties = DatabaseMetricProperties.builder()
                .role("test")
                .classifier(new TreeMap<>())
                .extraParameters(Map.of(HTTP_CLIENT_BUILDER, httpClientBuilder))
                .build();
        OpenSearchDbaaSMetricsRegistrar registrar = new OpenSearchDbaaSMetricsRegistrar(List.of(metricsProvider));

        registrar.registerMetrics(OpensearchDBType.INSTANCE, metricProperties);

        verify(httpClientBuilder).disableContentCompression();
        verify(metricsProvider).registerMetrics(metricProperties);
    }
}
